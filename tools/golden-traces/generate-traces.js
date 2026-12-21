'use strict';

/**
 * Cross-language golden-trace generator.
 *
 * Executes the scripted scenarios in scenarios.json against the official
 * relay-runtime (pinned 21.0.1 in package.json) using the real
 * relay-compiler artifacts from ../relay-compiler-fixtures/__generated__,
 * and records canonicalized semantic outputs per step into traces/*.json:
 * normalized store dump, reader/fragment snapshots, subscriber notification
 * set, availability, surfaced GraphQL error messages, and operation result
 * snapshot. The Kotlin runtime replays the same inputs and diffs the same
 * outputs (GoldenTraceReplayTest).
 *
 * Canonicalization (mirrored in Kotlin): object keys sorted recursively;
 * `__fragmentOwner` dropped; `__fragments` reduced to sorted fragment names;
 * deleted (null) records dropped from the store dump; availability reduced
 * to its status (fetchTime is a clock); error delivery mechanism (response
 * errors vs thrown exception) reduced to surfaced messages. React rendering,
 * Suspense timing, and object identity are explicitly out of scope.
 *
 * Determinism: fixed payloads/IDs, gcReleaseBufferSize 0, GC held except
 * during explicit `gc` steps.
 */

const fs = require('fs');
const path = require('path');
// Client-edge artifacts (loop6 L6-1) require('relay-runtime/experimental')
// at load time, resolved relative to the fixtures directory, which has
// no node_modules of its own. Point NODE_PATH at this harness's pinned
// relay-runtime so those requires resolve to the same copy.
process.env.NODE_PATH = [
  path.join(__dirname, 'node_modules'),
  process.env.NODE_PATH,
].filter(Boolean).join(path.delimiter);
require('module').Module._initPaths();
const RR = require('relay-runtime');
const {
  Environment,
  Network,
  RecordSource,
  Store,
  createOperationDescriptor,
  getRequest,
  getSingularSelector,
  commitMutation,
  commitLocalUpdate,
  requestSubscription,
  fetchQuery,
  ConnectionHandler,
} = RR;

const ARTIFACT_DIR = path.join(__dirname, '..', 'relay-compiler-fixtures', '__generated__');
const artifactCache = new Map();
function artifact(name) {
  if (!artifactCache.has(name)) {
    artifactCache.set(name, require(path.join(ARTIFACT_DIR, `${name}.graphql.js`)));
  }
  return artifactCache.get(name);
}
function fragmentNode(name) {
  const node = artifact(name);
  return node.kind === 'Request' ? node.fragment : node;
}

function canonicalize(value) {
  if (Array.isArray(value)) return value.map(canonicalize);
  if (value !== null && typeof value === 'object') {
    const out = {};
    for (const key of Object.keys(value).sort()) {
      if (key === '__fragmentOwner') continue;
      // Client-edge traversal metadata on fragment refs (loop6 L6-1):
      // reader implementation detail, like __fragmentOwner.
      if (key === '__clientEdgeTraversalPath') continue;
      if (key === '__fragments') {
        out[key] = Object.keys(value[key] ?? {}).sort();
      } else {
        out[key] = canonicalize(value[key]);
      }
    }
    return out;
  }
  return value;
}

const LOCAL_ID = /^client:local:(\d+)(?::|$)/;

/**
 * Renumbers `client:local:<n>` root IDs (mutation/subscription roots; the
 * counter is process-global in both runtimes) to client:local:0,1,2... in
 * numeric order within one step's outputs, preserving distinctness and
 * creation order while removing process-history dependence.
 */
function renumberLocalIDs(outputs) {
  const suffixes = new Set();
  const collect = value => {
    if (typeof value === 'string') {
      const m = value.match(LOCAL_ID);
      if (m) suffixes.add(Number(m[1]));
    } else if (Array.isArray(value)) {
      value.forEach(collect);
    } else if (value !== null && typeof value === 'object') {
      for (const [k, v] of Object.entries(value)) {
        collect(k);
        collect(v);
      }
    }
  };
  collect(outputs);
  const mapping = new Map(
    [...suffixes].sort((a, b) => a - b).map((n, i) => [n, i]),
  );
  const rewrite = value => {
    if (typeof value === 'string') {
      return value.replace(/^client:local:(\d+)/, (_, n) => `client:local:${mapping.get(Number(n))}`);
    }
    if (Array.isArray(value)) return value.map(rewrite);
    if (value !== null && typeof value === 'object') {
      const out = {};
      for (const [k, v] of Object.entries(value)) out[rewrite(k)] = rewrite(v);
      return out;
    }
    return value;
  };
  return rewrite(outputs);
}

function canonicalStore(store) {
  const raw = store.getSource().toJSON();
  const out = {};
  for (const id of Object.keys(raw).sort()) {
    if (raw[id] === null) continue; // deleted tombstone
    // Relay Resolver memoization records (__RELAY_RESOLVER__ + $r:<field>
    // refs) are an implementation detail of the JS live-resolver cache;
    // the Kotlin runtime computes resolver values at read time without
    // memo records. The semantic output (the resolver field value in
    // snapshots) is still compared.
    if (raw[id].__typename === '__RELAY_RESOLVER__') continue;
    const record = {...raw[id]};
    for (const key of Object.keys(record)) {
      if (key.startsWith('$r:')) delete record[key];
      // Invalidation epoch counter: clock-like implementation detail
      // (JS keeps the epoch on the record after republish; Kotlin
      // clears the mark). The semantic output is check() availability,
      // which is compared per step.
      if (key === '__invalidated_at') delete record[key];
    }
    out[id] = canonicalize(record);
  }
  return out;
}

const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));

async function runScenario(scenario) {
  // Network is driven by the current step: execute/subscription payloads are
  // queued by the step handlers below.
  let fetchHandler = () => Promise.reject(new Error('unexpected fetch'));
  let subscribeHandler = () =>
    RR.Observable.create(sink => sink.error(new Error('unexpected subscription')));
  const network = Network.create(
    (params, variables) => fetchHandler(params, variables),
    (params, variables) => subscribeHandler(params, variables),
  );
  const store = new Store(new RecordSource(), {
    gcReleaseBufferSize: scenario.storeOptions?.gcReleaseBufferSize ?? 0,
  });
  const env = new Environment({network, store});
  let gcHold = store.holdGC();

  const snapshots = new Map(); // id -> selector
  const subscriptions = new Map(); // id -> disposable (pilot: unsubscribe)
  const notifications = new Set();
  const retained = new Map();
  const pendingMutations = new Map();
  const pendingSubscriptions = new Map(); // batch3: live subscription lifecycle
  const pendingQueries = new Map(); // batch3: live query / dedup lifecycle
  const inFlightFetches = new Map(); // batch3: dedupKey -> {resolve, reject, settled}
  let networkFetchCount = 0;
  const gcHolds = new Map(); // batch2: explicit holdGC steps
  // Dummy owner for fragment selectors (variables come from __fragments).
  const owner = createOperationDescriptor(
    getRequest(artifact('FixturesFeedQuery')),
    {count: 2, cursor: null},
  ).request;

  function snapshotOutputs() {
    const out = {};
    for (const [id, selector] of [...snapshots.entries()].sort()) {
      try {
        const snap = env.lookup(selector);
        out[id] = {
          data: snap.data === undefined ? null : canonicalize(snap.data),
          isMissingData: snap.isMissingData,
        };
      } catch (e) {
        // Pilot: @required(action: THROW) lookup failures are semantic
        // output; message text is implementation-specific, presence is not.
        out[id] = {data: null, isMissingData: true, lookupError: true};
      }
    }
    return out;
  }

  function operationSnapshot(name, variables) {
    const op = createOperationDescriptor(getRequest(artifact(name)), variables);
    try {
      const snap = env.lookup(op.fragment);
      return {
        data: snap.data === undefined ? null : canonicalize(snap.data),
        isMissingData: snap.isMissingData,
      };
    } catch (e) {
      return {data: null, isMissingData: true, lookupError: true};
    }
  }

  const steps = [];
  for (const action of scenario.steps) {
    notifications.clear();
    let availability = null;
    let error = null;
    let result = null;
    let subscriptionEvents = null;

    switch (action.type) {
      case 'check': {
        const op = createOperationDescriptor(
          getRequest(artifact(action.artifact)),
          action.variables,
        );
        availability = env.check(op).status;
        break;
      }
      case 'execute': {
        const node = artifact(action.artifact);
        fetchHandler = action.networkError
          ? () => Promise.reject(new Error(action.networkError))
          : () => Promise.resolve(structuredClone(action.payload));
        if (node.params.operationKind === 'mutation') {
          await new Promise(resolve => {
            commitMutation(env, {
              mutation: node,
              variables: action.variables,
              ...(action.optimisticResponse
                ? {optimisticResponse: structuredClone(action.optimisticResponse)}
                : {}),
              ...(action.optimisticUpdaterOps
                ? {
                    optimisticUpdater: storeProxy => {
                      for (const op of action.optimisticUpdaterOps) applyLocalOp(storeProxy, op);
                    },
                  }
                : {}),
              ...(action.updaterOps
                ? {
                    updater: storeProxy => {
                      for (const op of action.updaterOps) applyLocalOp(storeProxy, op);
                    },
                  }
                : {}),
              onCompleted: (response, errors) => {
                if (errors?.length) error = {messages: errors.map(e => e.message)};
                result = {
                  data: response === undefined ? null : canonicalize(response),
                  isMissingData: false,
                };
                resolve();
              },
              onError: e => {
                error = {messages: [e.message]};
                resolve();
              },
            });
          });
        } else {
          const op = createOperationDescriptor(getRequest(node), action.variables);
          let networkFailed = false;
          await new Promise(resolve => {
            env.execute({operation: op}).subscribe({
              next: response => {
                if (response.errors?.length) {
                  error = {messages: response.errors.map(e => e.message)};
                }
              },
              error: e => {
                networkFailed = true;
                error = {messages: [e.message]};
                resolve();
              },
              complete: resolve,
            });
          });
          if (!networkFailed) {
            result = operationSnapshot(action.artifact, action.variables);
          }
        }
        break;
      }
      case 'beginMutation': {
        let resolveNetwork;
        let rejectNetwork;
        fetchHandler = () =>
          new Promise((resolve, reject) => {
            resolveNetwork = resolve;
            rejectNetwork = reject;
          });
        let disposable;
        const done = new Promise(resolve => {
          disposable = commitMutation(env, {
            mutation: artifact(action.artifact),
            variables: action.variables,
            ...(action.optimisticResponse
              ? {optimisticResponse: structuredClone(action.optimisticResponse)}
              : {}),
            ...(action.optimisticUpdaterOps
              ? {
                  optimisticUpdater: storeProxy => {
                    for (const op of action.optimisticUpdaterOps) applyLocalOp(storeProxy, op);
                  },
                }
              : {}),
            ...(action.updaterOps
              ? {
                  updater: storeProxy => {
                    for (const op of action.updaterOps) applyLocalOp(storeProxy, op);
                  },
                }
              : {}),
            onCompleted: (response, errors) => {
              resolve({
                error: errors?.length ? {messages: errors.map(e => e.message)} : null,
                result: {
                  data: response === undefined ? null : canonicalize(response),
                  isMissingData: false,
                },
              });
            },
            onError: e => resolve({error: {messages: [e.message]}, result: null}),
          });
        });
        pendingMutations.set(action.id, {resolveNetwork, rejectNetwork, done, disposable});
        break;
      }
      case 'resolveMutation': {
        const pending = pendingMutations.get(action.id);
        if (action.networkError) {
          pending.rejectNetwork(new Error(action.networkError));
        } else {
          pending.resolveNetwork(structuredClone(action.payload));
        }
        ({error, result} = await pending.done);
        pendingMutations.delete(action.id);
        break;
      }
      case 'subscribe': {
        const fragment = fragmentNode(action.artifact);
        const selector = getSingularSelector(fragment, {
          __id: action.recordId,
          __fragments: {[fragment.name]: action.variables},
          __fragmentOwner: owner,
        });
        snapshots.set(action.id, selector);
        subscriptions.set(
          action.id,
          env.subscribe(env.lookup(selector), () => notifications.add(action.id)),
        );
        break;
      }
      case 'unsubscribe': {
        subscriptions.get(action.id)?.dispose();
        subscriptions.delete(action.id);
        break;
      }
      case 'localUpdate': {
        commitLocalUpdate(env, storeProxy => {
          for (const op of action.ops) applyLocalOp(storeProxy, op);
        });
        break;
      }
      case 'connectionOps': {
        commitLocalUpdate(env, storeProxy => {
          for (const op of action.ops) {
            const parent = storeProxy.get(op.parentId);
            const connection = ConnectionHandler.getConnection(parent, op.connectionKey);
            if (op.op === 'insertEdgeAfter' || op.op === 'insertEdgeBefore') {
              const node = storeProxy.get(op.nodeId);
              const edge = ConnectionHandler.createEdge(storeProxy, connection, node, op.edgeType);
              if (op.op === 'insertEdgeAfter') {
                ConnectionHandler.insertEdgeAfter(connection, edge, op.cursor ?? null);
              } else {
                ConnectionHandler.insertEdgeBefore(connection, edge, op.cursor ?? null);
              }
            } else if (op.op === 'deleteNode') {
              ConnectionHandler.deleteNode(connection, op.nodeId);
            } else {
              throw new Error(`unknown connection op ${op.op}`);
            }
          }
        });
        break;
      }
      case 'subscription': {
        subscriptionEvents = 0;
        subscribeHandler = () =>
          RR.Observable.create(sink => {
            for (const payload of action.payloads) sink.next(structuredClone(payload));
            if (action.networkError) {
              sink.error(new Error(action.networkError));
            } else {
              sink.complete();
            }
          });
        await new Promise(resolve => {
          requestSubscription(env, {
            subscription: artifact(action.artifact),
            variables: action.variables,
            ...(action.updaterOps
              ? {
                  updater: storeProxy => {
                    for (const op of action.updaterOps) applyLocalOp(storeProxy, op);
                  },
                }
              : {}),
            onNext: response => {
              subscriptionEvents++;
              result = {
                data: response === undefined ? null : canonicalize(response),
                isMissingData: false,
              };
            },
            onCompleted: resolve,
            onError: e => {
              error = {messages: [e.message]};
              resolve();
            },
          });
        });
        break;
      }
      case 'beginSubscription': {
        let sinkRef = null;
        subscribeHandler = () =>
          RR.Observable.create(sink => {
            sinkRef = sink;
          });
        const op = createOperationDescriptor(
          getRequest(artifact(action.artifact)),
          action.variables,
        );
        const state = {
          sink: null,
          disposable: null,
          events: 0,
          lastError: null,
          completed: false,
          disposed: false,
          artifact: action.artifact,
          variables: action.variables,
        };
        state.disposable = env
          .executeSubscription({
            operation: op,
            ...(action.updaterOps
              ? {
                  updater: storeProxy => {
                    for (const opItem of action.updaterOps) applyLocalOp(storeProxy, opItem);
                  },
                }
              : {}),
          })
          .subscribe({
            next: response => {
              state.events++;
              if (response?.errors?.length) {
                state.lastError = {messages: response.errors.map(e => e.message)};
              }
            },
            error: e => {
              state.lastError = {messages: [e.message]};
            },
            complete: () => {
              state.completed = true;
            },
          });
        state.sink = sinkRef;
        pendingSubscriptions.set(action.id, state);
        break;
      }
      case 'nextSubscription': {
        const sub = pendingSubscriptions.get(action.id);
        const prevEvents = sub.events;
        sub.lastError = null;
        sub.sink.next(structuredClone(action.payload));
        await sleep(5);
        subscriptionEvents = sub.events - prevEvents;
        error = sub.lastError;
        break;
      }
      case 'completeSubscription': {
        const sub = pendingSubscriptions.get(action.id);
        sub.sink.complete();
        await sleep(5);
        pendingSubscriptions.delete(action.id);
        break;
      }
      case 'errorSubscription': {
        const sub = pendingSubscriptions.get(action.id);
        sub.lastError = null;
        sub.sink.error(new Error(action.networkError));
        await sleep(5);
        error = sub.lastError;
        pendingSubscriptions.delete(action.id);
        break;
      }
      case 'disposeSubscription': {
        const sub = pendingSubscriptions.get(action.id);
        sub.disposed = true;
        sub.disposable.unsubscribe();
        await sleep(5);
        break;
      }
      case 'beginQuery': {
        const node = artifact(action.artifact);
        const dedupKey = `${action.artifact}:${JSON.stringify(action.variables)}`;
        fetchHandler = () => {
          networkFetchCount++;
          let resolveFetch;
          let rejectFetch;
          const p = new Promise((resolve, reject) => {
            resolveFetch = resolve;
            rejectFetch = reject;
          });
          inFlightFetches.set(dedupKey, {resolve: resolveFetch, reject: rejectFetch, settled: false});
          return p;
        };
        const qState = {
          artifact: action.artifact,
          variables: action.variables,
          dedupKey,
          disposable: null,
          done: null,
          cancelled: false,
        };
        qState.done = new Promise(resolve => {
          let lastError = null;
          qState.disposable = fetchQuery(env, node, action.variables, {
            fetchPolicy: 'network-only',
          }).subscribe({
            next: () => {},
            error: e => {
              lastError = {messages: [e.message]};
              resolve({error: lastError, failed: true});
            },
            complete: () => {
              resolve({error: lastError, failed: false});
            },
          });
        });
        pendingQueries.set(action.id, qState);
        result = {networkFetches: networkFetchCount};
        break;
      }
      case 'resolveQuery': {
        const qState = pendingQueries.get(action.id);
        const fetchEntry = inFlightFetches.get(qState.dedupKey);
        if (fetchEntry && !fetchEntry.settled) {
          fetchEntry.settled = true;
          if (action.networkError) {
            fetchEntry.reject(new Error(action.networkError));
          } else {
            fetchEntry.resolve(structuredClone(action.payload));
          }
        }
        const outcome = await qState.done;
        error = outcome.error;
        if (!outcome.failed) {
          result = operationSnapshot(qState.artifact, qState.variables);
        }
        pendingQueries.delete(action.id);
        const stillPending = [...pendingQueries.values()].some(
          q => q.dedupKey === qState.dedupKey && !q.cancelled,
        );
        if (!stillPending) inFlightFetches.delete(qState.dedupKey);
        break;
      }
      case 'cancelQuery': {
        const qState = pendingQueries.get(action.id);
        if (qState) {
          qState.cancelled = true;
          qState.disposable?.unsubscribe();
          pendingQueries.delete(action.id);
        }
        await sleep(5);
        break;
      }
      case 'checkOperationTracker': {
        const op = createOperationDescriptor(
          getRequest(artifact(action.artifact)),
          action.variables,
        );
        const pendingOp = env
          .getOperationTracker()
          .getPendingOperationsAffectingOwner(op.request);
        result = {isPending: pendingOp != null};
        break;
      }
      case 'retain': {
        const op = createOperationDescriptor(
          getRequest(artifact(action.artifact)),
          action.variables,
        );
        retained.set(action.id, env.retain(op));
        break;
      }
      case 'release': {
        retained.get(action.id)?.dispose();
        retained.delete(action.id);
        break;
      }
      case 'gc': {
        gcHold.dispose();
        store.scheduleGC();
        await sleep(30);
        gcHold = store.holdGC();
        break;
      }
      case 'disposeMutation': {
        // Batch2: unsubscribing a pending mutation reverts its
        // optimistic layer; onCompleted/onError never fire.
        const pending = pendingMutations.get(action.id);
        pending?.disposable?.dispose();
        pendingMutations.delete(action.id);
        await sleep(10);
        break;
      }
      case 'holdGC': {
        gcHolds.set(action.id, store.holdGC());
        break;
      }
      case 'releaseGCHold': {
        gcHolds.get(action.id)?.dispose();
        gcHolds.delete(action.id);
        break;
      }
      default:
        throw new Error(`unknown action type ${action.type}`);
    }

    steps.push({
      action,
      outputs: renumberLocalIDs({
        store: canonicalStore(store),
        snapshots: snapshotOutputs(),
        notifications: [...notifications].sort(),
        availability,
        error,
        result,
        subscriptionEvents,
      }),
    });
  }
  gcHold.dispose();
  return {
    scenario: scenario.name,
    description: scenario.description,
    ...(scenario.upstream ? {upstream: scenario.upstream} : {}),
    ...(scenario.knownDivergence
      ? {knownDivergence: scenario.knownDivergence}
      : {}),
    ...(scenario.storeOptions ? {storeOptions: scenario.storeOptions} : {}),
    relayRuntimeVersion: require('relay-runtime/package.json').version,
    artifacts: 'tools/relay-compiler-fixtures/__generated__ (relay-compiler 21.0.1)',
    steps,
  };
}

function applyLocalOp(storeProxy, op) {
  switch (op.op) {
    case 'setValue':
      storeProxy.get(op.recordId)?.setValue(op.value, op.field);
      break;
    case 'createRecord': {
      const record = storeProxy.create(op.recordId, op.recordType);
      for (const [field, value] of Object.entries(op.fields ?? {})) {
        record.setValue(value, field);
      }
      break;
    }
    case 'setLinkedRecord': {
      const target = op.targetId == null ? null : storeProxy.get(op.targetId);
      storeProxy.get(op.recordId)?.setLinkedRecord(target, op.field);
      break;
    }
    case 'deleteRecord':
      storeProxy.delete(op.recordId);
      break;
    case 'invalidateRecord':
      storeProxy.get(op.recordId)?.invalidateRecord();
      break;
    case 'invalidateStore':
      storeProxy.invalidateStore();
      break;
    default:
      throw new Error(`unknown local op ${op.op}`);
  }
}

async function main() {
  const {scenarios} = JSON.parse(fs.readFileSync(path.join(__dirname, 'scenarios.json'), 'utf8'));
  const tracesDir = path.join(__dirname, 'traces');
  fs.mkdirSync(tracesDir, {recursive: true});
  for (const scenario of scenarios) {
    const trace = await runScenario(scenario);
    const file = path.join(tracesDir, `${scenario.name}.json`);
    fs.writeFileSync(file, JSON.stringify(trace, null, 2) + '\n');
    console.log(`wrote traces/${scenario.name}.json (${trace.steps.length} steps)`);
  }
}

main().catch(e => {
  console.error(e);
  process.exit(1);
});
