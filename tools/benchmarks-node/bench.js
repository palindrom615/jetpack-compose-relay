'use strict';

/**
 * Node relay-runtime comparison benchmarks (parity item 27).
 *
 * Mirrors the JVM suite in ../../benchmarks (same fixture payloads, ids,
 * field values, selection shapes, warmup/sample/inner-repetition counts)
 * against the official relay-runtime pinned at 21.0.1, so the two sides
 * measure the same logical work. See docs/benchmarks.md for the
 * cross-platform caveats: different runtimes (JIT/GC/object models),
 * production NODE_ENV here vs always-on checks in the Kotlin runtime,
 * heap-delta allocation estimate here vs ThreadMXBean on the JVM, and
 * API-shape differences noted per benchmark. No parity claim is made
 * beyond the recorded numbers.
 *
 * Usage:
 *   node --expose-gc tools/benchmarks-node/bench.js [--quick]
 *        [--filter=<regex>] [--json=<path>] [--markdown=<path>] [--list]
 *
 * relay-runtime resolution: ./node_modules first (npm ci in this
 * directory), falling back to ../golden-traces/node_modules, which pins
 * the same 21.0.1 version for the golden-trace harness.
 */

// Production mode disables relay-runtime's dev invariants/warnings, which
// is how it ships in apps; must be set before requiring the package.
process.env.NODE_ENV = process.env.NODE_ENV || 'production';

const fs = require('fs');
const path = require('path');

function loadRelayRuntime() {
  const candidates = [
    path.join(__dirname, 'node_modules', 'relay-runtime'),
    path.join(__dirname, '..', 'golden-traces', 'node_modules', 'relay-runtime'),
  ];
  for (const candidate of candidates) {
    if (fs.existsSync(candidate)) return require(candidate);
  }
  throw new Error(
    'relay-runtime not found; run `npm ci` in tools/benchmarks-node ' +
      'or tools/golden-traces first',
  );
}

const RR = loadRelayRuntime();
const {
  Environment,
  Network,
  RecordSource,
  Store,
  createOperationDescriptor,
  getRequest,
  getSingularSelector,
  ConnectionHandler,
  commitLocalUpdate,
} = RR;

// ---------------------------------------------------------------------------
// Harness (mirrors benchmarks/.../BenchHarness.kt)
// ---------------------------------------------------------------------------

let blackholeSink = 0;
let blackholeRetained = null;

function runBench(spec, quick) {
  const warmup = quick ? Math.min(2, spec.warmupSamples) : spec.warmupSamples;
  const samples = quick ? Math.min(5, spec.samples) : spec.samples;
  const inner = quick ? Math.max(1, Math.floor(spec.innerReps / 10)) : spec.innerReps;

  for (let w = 0; w < warmup; w++) {
    const op = spec.setup();
    blackholeRetained = op;
    let sum = 0;
    for (let i = 0; i < inner; i++) sum += op();
    blackholeSink = (blackholeSink * 31 + sum) % 1000000007;
  }
  if (global.gc) global.gc();

  const perOpNs = [];
  let allocTotal = 0;
  let checksum = 0;
  for (let s = 0; s < samples; s++) {
    const op = spec.setup();
    blackholeRetained = op;
    const heapBefore = process.memoryUsage().heapUsed;
    const start = performance.now();
    let sum = 0;
    for (let i = 0; i < inner; i++) sum += op();
    const elapsedMs = performance.now() - start;
    const heapAfter = process.memoryUsage().heapUsed;
    checksum += sum;
    perOpNs.push((elapsedMs * 1e6) / inner);
    allocTotal += heapAfter - heapBefore;
  }
  blackholeSink = (blackholeSink * 31 + checksum) % 1000000007;

  const sorted = [...perOpNs].sort((a, b) => a - b);
  const percentile = p =>
    sorted[Math.min(sorted.length, Math.max(1, Math.ceil(p * sorted.length))) - 1];
  return {
    name: spec.name,
    records: spec.records,
    fields: spec.fields,
    samples,
    innerReps: inner,
    medianNs: percentile(0.5),
    p95Ns: percentile(0.95),
    minNs: sorted[0],
    meanNs: perOpNs.reduce((a, b) => a + b, 0) / perOpNs.length,
    // Crude heap-delta estimate (retained + not-yet-collected garbage);
    // not comparable to the JVM ThreadMXBean allocation total.
    allocBytesPerOp: allocTotal / (samples * inner),
    gcCount: -1,
    gcTimeMs: -1,
    checksum,
  };
}

function formatDuration(ns) {
  if (ns < 1000) return `${ns.toFixed(0)} ns`;
  if (ns < 1e6) return `${(ns / 1000).toFixed(2)} us`;
  return `${(ns / 1e6).toFixed(3)} ms`;
}

function formatBytes(bytes) {
  if (bytes < 0) return 'n/a (heap shrank)';
  if (bytes < 1024) return `${bytes.toFixed(0)} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KiB`;
  return `${(bytes / (1024 * 1024)).toFixed(2)} MiB`;
}

function resultsToMarkdown(results) {
  const lines = [
    '| Benchmark | Records | Fields | Samples x inner | Median/op | p95/op | Min/op | ' +
      'Median ns/record | Median ns/field | Alloc/op (heap delta est.) |',
    '|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|',
  ];
  for (const r of results) {
    lines.push(
      `| \`${r.name}\` | ${r.records} | ${r.fields} | ${r.samples}x${r.innerReps} | ` +
        `${formatDuration(r.medianNs)} | ${formatDuration(r.p95Ns)} | ` +
        `${formatDuration(r.minNs)} | ` +
        `${r.records > 0 ? (r.medianNs / r.records).toFixed(1) : '-'} | ` +
        `${r.fields > 0 ? (r.medianNs / r.fields).toFixed(1) : '-'} | ` +
        `${formatBytes(r.allocBytesPerOp)} |`,
    );
  }
  return lines.join('\n') + '\n';
}

// ---------------------------------------------------------------------------
// Fixtures (mirror benchmarks/.../Fixtures.kt)
// ---------------------------------------------------------------------------

const scalar = name => ({
  kind: 'ScalarField', alias: null, name, args: null, storageKey: name,
});
const linked = (name, plural, concreteType, selections) => ({
  kind: 'LinkedField', alias: null, name, storageKey: name, args: null,
  concreteType, plural, selections,
});

function request(name, opSelections, fragSelections, argDefs = []) {
  return {
    kind: 'Request',
    fragment: {
      kind: 'Fragment', name, type: 'Query', metadata: null,
      argumentDefinitions: argDefs, selections: fragSelections,
    },
    operation: {
      kind: 'Operation', name, argumentDefinitions: argDefs, selections: opSelections,
    },
    params: {
      id: null, cacheID: `${name}-cache-id`, metadata: {}, name,
      operationKind: 'query', text: null,
    },
  };
}

function newEnvironment() {
  // gcReleaseBufferSize 0 + no-op scheduler matches the Kotlin store's
  // benchmark configuration (manual GC, no release buffer); relay-runtime
  // defaults (buffer 10, immediate-async scheduler) would add scheduling
  // work the Kotlin side does not do in these fixtures.
  const store = new Store(new RecordSource(), {
    gcReleaseBufferSize: 0,
    gcScheduler: () => {},
  });
  const environment = new Environment({
    network: Network.create(() => Promise.reject(new Error('no network in benchmarks'))),
    store,
  });
  return {store, environment};
}

const postScalarNames = ['id', 'title', 'body', 'likeCount', 'score', 'published', 'tags'];
const postSelections = () => postScalarNames.map(scalar);

function postPayload(i) {
  return {
    __typename: 'Post',
    id: `post:${i}`,
    title: `Post title number ${i}`,
    body: `Body text for post ${i} with some realistic length to it.`,
    likeCount: i,
    score: i * 0.5,
    published: i % 2 === 0,
    tags: ['kotlin', 'relay', `tag-${i}`],
  };
}

function flatPayload(count) {
  return {posts: Array.from({length: count}, (_, i) => postPayload(i))};
}

function flatRequest() {
  const selections = () => [linked('posts', true, 'Post', postSelections())];
  return request('BenchFlatQuery', selections(), selections());
}

function postFragment() {
  return {
    kind: 'Fragment', name: 'BenchPostCard_post', type: 'Post', metadata: null,
    argumentDefinitions: [],
    selections: ['id', 'title', 'likeCount'].map(scalar),
  };
}

function singularSelector(fragment, dataID, ownerRequest, variables = {}) {
  return getSingularSelector(fragment, {
    __id: dataID,
    __fragments: {[fragment.name]: variables},
    __fragmentOwner: ownerRequest,
  });
}

function probeCounts(req, payload, variables = {}) {
  const {store, environment} = newEnvironment();
  const op = createOperationDescriptor(req, variables);
  environment.commitPayload(op, payload);
  const records = store.getSource().toJSON();
  const ids = Object.keys(records).filter(id => records[id] != null);
  // Exclude __id so field counts align with the Kotlin Record.fields map.
  const fields = ids.reduce(
    (sum, id) => sum + Object.keys(records[id]).length - 1, 0,
  );
  return [ids.length, fields];
}

function environmentWithPayload(req, payload, variables = {}) {
  const {store, environment} = newEnvironment();
  const op = createOperationDescriptor(req, variables);
  environment.commitPayload(op, payload);
  return {store, environment, op};
}

function nestedFeedPayload(edges, commentsPerPost) {
  const author = index => ({
    __typename: 'User',
    id: `user:${index % 20}`,
    name: `User ${index % 20}`,
    avatarUrl: `https://example.invalid/avatar/${index % 20}.png`,
  });
  return {
    feed: {
      __typename: 'PostConnection',
      edges: Array.from({length: edges}, (_, i) => ({
        __typename: 'PostEdge',
        cursor: `c${i}`,
        node: {
          __typename: 'Post',
          id: `post:${i}`,
          title: `Post title number ${i}`,
          likeCount: i,
          author: author(i),
          comments: Array.from({length: commentsPerPost}, (_, c) => ({
            __typename: 'Comment',
            id: `comment:${i}:${c}`,
            body: `Comment ${c} on post ${i}`,
            author: (() => {
              const a = author(i + c);
              return {__typename: a.__typename, id: a.id, name: a.name};
            })(),
          })),
        },
      })),
      pageInfo: {__typename: 'PageInfo', hasNextPage: true, endCursor: `c${edges - 1}`},
    },
  };
}

function nestedFeedRequest() {
  const authorSelections = () => [
    scalar('id'),
    scalar('name'),
    {
      kind: 'ScalarField', alias: null, name: 'avatarUrl',
      args: [{kind: 'Literal', name: 'size', value: 64}],
      storageKey: 'avatarUrl(size:64)',
    },
  ];
  const selections = () => [
    linked('feed', false, 'PostConnection', [
      linked('edges', true, 'PostEdge', [
        scalar('cursor'),
        linked('node', false, 'Post', [
          scalar('id'),
          scalar('title'),
          scalar('likeCount'),
          linked('author', false, 'User', authorSelections()),
          linked('comments', true, 'Comment', [
            scalar('id'),
            scalar('body'),
            linked('author', false, 'User', [scalar('id'), scalar('name')]),
          ]),
        ]),
      ]),
      linked('pageInfo', false, 'PageInfo', [scalar('hasNextPage'), scalar('endCursor')]),
    ]),
  ];
  return request('BenchFeedQuery', selections(), selections());
}

const ARG_ITEMS = 50;
const ARG_METRICS_PER_ITEM = 10;
const argVariables = {window: 7};

function argumentHeavyPayload() {
  return {
    items: Array.from({length: ARG_ITEMS}, (_, i) => {
      const item = {__typename: 'MetricItem', id: `item:${i}`};
      for (let m = 0; m < ARG_METRICS_PER_ITEM; m++) item[`metric${m}`] = i * 100 + m;
      return item;
    }),
  };
}

function argumentHeavyRequest() {
  const selections = () => [
    linked('items', true, 'MetricItem', [
      scalar('id'),
      ...Array.from({length: ARG_METRICS_PER_ITEM}, (_, m) => ({
        kind: 'ScalarField',
        alias: `metric${m}`,
        name: 'metric',
        args: [
          {kind: 'Literal', name: 'name', value: `m${m}`},
          {kind: 'Variable', name: 'window', variableName: 'window'},
          {kind: 'Literal', name: 'threshold', value: m * 0.5},
        ],
        storageKey: null,
      })),
    ]),
  ];
  const argDefs = [{kind: 'LocalArgument', name: 'window', defaultValue: 7}];
  return request('BenchArgumentQuery', selections(), selections(), argDefs);
}

function flatJsonText(count) {
  // Same text the Kotlin fixture builds.
  let text = '{"data":{"posts":[';
  for (let i = 0; i < count; i++) {
    if (i > 0) text += ',';
    text += `{"__typename":"Post","id":"post:${i}","title":"Post title number ${i}",` +
      `"body":"Body text for post ${i} with some realistic length to it.",` +
      `"likeCount":${i},"score":${i * 0.5},"published":${i % 2 === 0},` +
      `"tags":["kotlin","relay","tag-${i}"]}`;
  }
  return text + ']}}';
}

function connectionRecords(existing, page) {
  const records = {};
  const edge = (id, nodeID, cursor) => ({
    __id: id, __typename: 'PostEdge', cursor, node: {__ref: nodeID},
  });
  const pageInfo = (id, startCursor, endCursor) => ({
    __id: id, __typename: 'PageInfo', hasNextPage: true,
    hasPreviousPage: false, endCursor, startCursor,
  });
  const post = i => ({
    __id: `post:${i}`, __typename: 'Post', id: `post:${i}`,
    title: `Post title number ${i}`, likeCount: i,
  });
  records['client:root'] = {
    __id: 'client:root', __typename: '__Root', feed: {__ref: 'server:conn'},
  };
  if (existing > 0) {
    records['client:root']['__Feed_feed_connection'] = {__ref: 'client:conn'};
    const prevEdgeIDs = Array.from({length: existing}, (_, i) => `client:conn:edges:${i}`);
    records['client:conn'] = {
      __id: 'client:conn', __typename: 'PostConnection',
      edges: {__refs: prevEdgeIDs},
      pageInfo: {__ref: 'client:conn:pageInfo'},
      __connection_next_edge_index: existing,
    };
    records['client:conn:pageInfo'] =
      pageInfo('client:conn:pageInfo', 'c0', `c${existing - 1}`);
    for (let i = 0; i < existing; i++) {
      records[prevEdgeIDs[i]] = edge(prevEdgeIDs[i], `post:${i}`, `c${i}`);
      records[`post:${i}`] = post(i);
    }
  }
  const serverEdgeIDs = Array.from(
    {length: page}, (_, j) => `server:edge${existing + j}`,
  );
  records['server:conn'] = {
    __id: 'server:conn', __typename: 'PostConnection',
    edges: {__refs: serverEdgeIDs}, pageInfo: {__ref: 'server:pageInfo'},
  };
  for (let j = 0; j < page; j++) {
    const index = existing + j;
    records[serverEdgeIDs[j]] = edge(serverEdgeIDs[j], `post:${index}`, `c${index}`);
    records[`post:${index}`] = post(index);
  }
  records['server:pageInfo'] = pageInfo(
    'server:pageInfo',
    page > 0 ? `c${existing}` : 'c0',
    page > 0 ? `c${existing + page - 1}` : 'c0',
  );
  return records;
}

function toggleSource(ids, value) {
  const records = {};
  for (const id of ids) {
    records[id] = {__id: id, __typename: 'Post', likeCount: value};
  }
  return new RecordSource(records);
}

// ---------------------------------------------------------------------------
// Benchmark specs
// ---------------------------------------------------------------------------

function normalizePublishSpec(name, req, payload, variables, innerReps) {
  const [records, fields] = probeCounts(req, payload, variables);
  const op = createOperationDescriptor(req, variables);
  return {
    name, records, fields, warmupSamples: 10, samples: 25, innerReps,
    setup: () => () => {
      const {environment} = newEnvironment();
      environment.commitPayload(op, payload);
      blackholeRetained = environment;
      return records;
    },
  };
}

function connectionSpec(existing, page) {
  const records = connectionRecords(existing, page);
  const recordCount = Object.keys(records).length;
  const fieldCount = Object.values(records)
    .reduce((sum, r) => sum + Object.keys(r).length - 1, 0);
  const args = {first: page};
  if (existing > 0) args.after = `c${existing - 1}`;
  const merge = environment => {
    commitLocalUpdate(environment, storeProxy => {
      ConnectionHandler.update(storeProxy, {
        dataID: 'client:root',
        fieldKey: 'feed',
        handleKey: '__Feed_feed_connection',
        handle: 'connection',
        args,
        filters: null,
      });
    });
  };
  // Correctness check once, outside the timed region (mirrors JVM suite).
  {
    const {store, environment} = newEnvironment();
    store.publish(new RecordSource(structuredClone(records)));
    merge(environment);
    const root = store.getSource().toJSON()['client:root'];
    const connectionID = root['__Feed_feed_connection'].__ref;
    const edges = store.getSource().toJSON()[connectionID].edges.__refs.length;
    if (edges !== existing + page) {
      throw new Error(
        `connection merge produced ${edges} edges, expected ${existing + page}`,
      );
    }
  }
  return {
    name: `connection-merge-existing${existing}-page${page}`,
    records: recordCount, fields: fieldCount,
    warmupSamples: 8, samples: 21, innerReps: 1,
    setup: () => {
      const {store, environment} = newEnvironment();
      store.publish(new RecordSource(structuredClone(records)));
      return () => {
        merge(environment);
        return existing + page;
      };
    },
  };
}

function benchmarkSpecs() {
  const specs = [];

  for (const [count, inner] of [[10, 500], [100, 100], [1000, 20], [10000, 3]]) {
    specs.push(normalizePublishSpec(
      `normalize-publish-flat-${count}`, flatRequest(), flatPayload(count), {}, inner,
    ));
  }
  specs.push(normalizePublishSpec(
    'normalize-publish-nested-feed-100',
    nestedFeedRequest(), nestedFeedPayload(100, 5), {}, 20,
  ));
  specs.push(normalizePublishSpec(
    'normalize-publish-argument-heavy',
    argumentHeavyRequest(), argumentHeavyPayload(), argVariables, 50,
  ));

  // Official relay-compiler artifact (FixturesFeedQuery, @connection)
  // committed as a payload: Node-only provenance benchmark, no Kotlin
  // counterpart with the identical artifact (the Kotlin connection
  // fixtures hand-build the equivalent records).
  {
    const artifactPath = path.join(
      __dirname, '..', 'relay-compiler-fixtures', '__generated__',
      'FixturesFeedQuery.graphql.js',
    );
    if (fs.existsSync(artifactPath)) {
      const feedOp = createOperationDescriptor(
        getRequest(require(artifactPath)), {count: 100, cursor: null},
      );
      const payload = {
        feed: {
          __typename: 'PostConnection',
          edges: Array.from({length: 100}, (_, i) => ({
            __typename: 'PostEdge',
            cursor: `c${i}`,
            node: {
              __typename: 'Post',
              id: `post:${i}`,
              title: `Post title number ${i}`,
              status: 'PUBLISHED',
              createdAt: '2026-01-01T00:00:00Z',
              tags: ['kotlin', 'relay'],
              author: {__typename: 'User', id: `user:${i % 20}`, name: `User ${i % 20}`},
            },
          })),
          pageInfo: {__typename: 'PageInfo', hasNextPage: true, endCursor: 'c99'},
        },
      };
      const [records, fields] = (() => {
        const {store, environment} = newEnvironment();
        environment.commitPayload(feedOp, payload);
        const json = store.getSource().toJSON();
        const ids = Object.keys(json).filter(id => json[id] != null);
        return [ids.length, ids.reduce((s, id) => s + Object.keys(json[id]).length - 1, 0)];
      })();
      specs.push({
        name: 'normalize-publish-official-feed-100',
        records, fields, warmupSamples: 10, samples: 25, innerReps: 20,
        setup: () => () => {
          const {environment} = newEnvironment();
          environment.commitPayload(feedOp, payload);
          blackholeRetained = environment;
          return records;
        },
      });
    }
  }

  // JSON decode + normalize + publish.
  {
    const jsonText = flatJsonText(1000);
    const req = flatRequest();
    const op = createOperationDescriptor(req, {});
    const [records, fields] = probeCounts(req, flatPayload(1000));
    specs.push({
      name: 'json-decode-normalize-publish-1000',
      records, fields, warmupSamples: 10, samples: 25, innerReps: 10,
      setup: () => () => {
        const data = JSON.parse(jsonText).data;
        const {environment} = newEnvironment();
        environment.commitPayload(op, data);
        blackholeRetained = environment;
        return records;
      },
    });
  }

  // Fragment reads.
  {
    const authorSelections = () => [
      scalar('id'), scalar('title'), scalar('likeCount'),
      linked('author', false, 'User', [scalar('id'), scalar('name')]),
    ];
    const req = request(
      'BenchPostQuery',
      [linked('post', false, 'Post', authorSelections())],
      [linked('post', false, 'Post', authorSelections())],
    );
    const payload = {
      post: {
        __typename: 'Post', id: 'post:0', title: 'Post title number 0', likeCount: 0,
        author: {__typename: 'User', id: 'user:0', name: 'User 0'},
      },
    };
    const {environment, op} = environmentWithPayload(req, payload);
    const fragment = {
      kind: 'Fragment', name: 'BenchPost_post', type: 'Post', metadata: null,
      argumentDefinitions: [], selections: authorSelections(),
    };
    const selector = singularSelector(fragment, 'post:0', op.request);
    specs.push({
      name: 'fragment-read-small', records: 2, fields: 6,
      warmupSamples: 10, samples: 25, innerReps: 2000,
      setup: () => () => {
        const snapshot = environment.lookup(selector);
        return (snapshot.data ? snapshot.data.likeCount : -1) + 1;
      },
    });
  }
  {
    const req = flatRequest();
    const {environment, op} = environmentWithPayload(req, flatPayload(1000));
    const [records, fields] = probeCounts(req, flatPayload(1000));
    specs.push({
      name: 'fragment-read-large-1000', records, fields,
      warmupSamples: 10, samples: 25, innerReps: 50,
      setup: () => () => {
        const snapshot = environment.lookup(op.fragment);
        return snapshot.data.posts.length;
      },
    });
  }
  {
    const req = argumentHeavyRequest();
    const {environment, op} =
      environmentWithPayload(req, argumentHeavyPayload(), argVariables);
    const [records, fields] =
      probeCounts(req, argumentHeavyPayload(), argVariables);
    specs.push({
      name: 'fragment-read-argument-heavy', records, fields,
      warmupSamples: 10, samples: 25, innerReps: 100,
      setup: () => () => {
        const snapshot = environment.lookup(op.fragment);
        return snapshot.data.items.length;
      },
    });
  }

  // Publish: no-change / one-field / single-record.
  {
    const req = flatRequest();
    const payload = flatPayload(1000);
    const {store} = environmentWithPayload(req, payload);
    const identicalRecords = structuredClone(store.getSource().toJSON());
    const [records, fields] = probeCounts(req, payload);
    // Prebuilt sources are republished as-is, mirroring the JVM suite
    // (fixture construction/cloning is not part of the measured publish).
    const identicalSource = new RecordSource(identicalRecords);
    specs.push({
      name: 'publish-nochange-1000', records, fields,
      warmupSamples: 10, samples: 25, innerReps: 20,
      setup: () => () => {
        store.publish(identicalSource);
        return records;
      },
    });
    const variantARecords = structuredClone(identicalRecords);
    const variantBRecords = structuredClone(identicalRecords);
    variantBRecords['post:0'].likeCount = 999999;
    const variantA = new RecordSource(variantARecords);
    const variantB = new RecordSource(variantBRecords);
    let toggle = false;
    specs.push({
      name: 'publish-onefield-in-1000', records, fields,
      warmupSamples: 10, samples: 25, innerReps: 20,
      setup: () => () => {
        toggle = !toggle;
        store.publish(toggle ? variantB : variantA);
        return 1;
      },
    });
    const singleA = toggleSource(['post:0'], 1);
    const singleB = toggleSource(['post:0'], 2);
    let singleToggle = false;
    specs.push({
      name: 'publish-single-record', records: 1, fields: 1,
      warmupSamples: 10, samples: 25, innerReps: 500,
      setup: () => () => {
        singleToggle = !singleToggle;
        store.publish(singleToggle ? singleA : singleB);
        return 1;
      },
    });
  }

  // Subscriber notification.
  for (const [changed, inner] of [[1, 200], [100, 50]]) {
    const req = flatRequest();
    const {store, environment, op} = environmentWithPayload(req, flatPayload(1000));
    let notifications = 0;
    const fragment = postFragment();
    for (let i = 0; i < 1000; i++) {
      const selector = singularSelector(fragment, `post:${i}`, op.request);
      environment.subscribe(environment.lookup(selector), () => { notifications++; });
    }
    const changedIDs = Array.from({length: changed}, (_, i) => `post:${i}`);
    const sourceA = toggleSource(changedIDs, 100000);
    const sourceB = toggleSource(changedIDs, 200000);
    let toggle = false;
    specs.push({
      name: `notify-${changed}-of-1000-subscribers`,
      records: changed, fields: changed,
      warmupSamples: 10, samples: 25, innerReps: inner,
      setup: () => () => {
        toggle = !toggle;
        const before = notifications;
        store.publish(toggle ? sourceA : sourceB);
        return notifications - before;
      },
    });
  }

  // Optimistic lookup / apply+dispose.
  {
    const req = flatRequest();
    const {environment, op} = environmentWithPayload(req, flatPayload(1000));
    const selector = singularSelector(postFragment(), 'post:0', op.request);
    const update = {
      storeUpdater: storeProxy => {
        storeProxy.get('post:0').setValue(999999, 'likeCount');
      },
    };
    environment.applyUpdate(update);
    specs.push({
      name: 'optimistic-lookup', records: 1, fields: 3,
      warmupSamples: 10, samples: 25, innerReps: 2000,
      setup: () => () => environment.lookup(selector).data.likeCount,
    });
  }
  {
    const req = flatRequest();
    const {environment} = environmentWithPayload(req, flatPayload(1000));
    const update = {
      storeUpdater: storeProxy => {
        storeProxy.get('post:0').setValue(999999, 'likeCount');
      },
    };
    specs.push({
      name: 'optimistic-apply-dispose', records: 1, fields: 1,
      warmupSamples: 10, samples: 25, innerReps: 500,
      setup: () => () => {
        const disposable = environment.applyUpdate(update);
        disposable.dispose();
        return 1;
      },
    });
  }

  // Connection merge.
  for (const existing of [0, 100, 1000, 10000]) {
    for (const page of [20, 100]) {
      specs.push(connectionSpec(existing, page));
    }
  }

  // GC retained / unretained. __gc is relay-runtime's internal
  // synchronous GC entry point (the public API only schedules GC);
  // the Kotlin side calls the public RelayStore.gc().
  {
    const req = flatRequest();
    const payload = flatPayload(10000);
    const {store, environment, op} = environmentWithPayload(req, payload);
    environment.retain(op);
    const [records, fields] = probeCounts(req, payload);
    const selector = singularSelector(postFragment(), 'post:0', op.request);
    specs.push({
      name: 'gc-retained-10000', records, fields,
      warmupSamples: 8, samples: 21, innerReps: 5,
      setup: () => () => {
        store.__gc();
        return environment.lookup(selector).data == null ? -1 : 1;
      },
    });
    specs.push({
      name: 'gc-unretained-10000', records, fields,
      warmupSamples: 8, samples: 21, innerReps: 1,
      setup: () => {
        const fresh = environmentWithPayload(req, payload);
        const freshSelector =
          singularSelector(postFragment(), 'post:0', fresh.op.request);
        return () => {
          fresh.store.__gc();
          return fresh.environment.lookup(freshSelector).data == null ? 1 : -1;
        };
      },
    });
  }

  // NOTE: no incremental-chunk benchmark on this side. relay-runtime has
  // no public API equivalent to the Kotlin environment's incremental
  // payload application (it is internal to OperationExecutor), so there
  // is nothing honest to time against
  // `incremental-chunk-on-10000-store`.

  return specs;
}

// ---------------------------------------------------------------------------

function main() {
  const args = process.argv.slice(2);
  const quick = args.includes('--quick');
  const filterArg = args.find(a => a.startsWith('--filter='));
  const filter = filterArg ? new RegExp(filterArg.slice('--filter='.length)) : null;
  const jsonArg = args.find(a => a.startsWith('--json='));
  const markdownArg = args.find(a => a.startsWith('--markdown='));

  const specs = benchmarkSpecs().filter(s => !filter || filter.test(s.name));
  if (args.includes('--list')) {
    specs.forEach(s => console.log(s.name));
    return;
  }
  if (specs.length === 0) throw new Error('no benchmarks matched filter');

  const runtime =
    `Node ${process.version} (V8 ${process.versions.v8}), ` +
    `relay-runtime 21.0.1, NODE_ENV=${process.env.NODE_ENV}, ` +
    `${require('os').cpus().length} processors`;
  console.log(`Runtime: ${runtime}`);
  console.log(`Mode: ${quick ? 'quick (smoke only, not recorded results)' : 'full'}`);
  console.log('');

  const results = specs.map(spec => {
    const result = runBench(spec, quick);
    console.log(
      `${spec.name}: median ${formatDuration(result.medianNs)}/op ` +
        `(p95 ${formatDuration(result.p95Ns)}, ` +
        `alloc est. ${formatBytes(result.allocBytesPerOp)}/op)`,
    );
    return result;
  });

  console.log('');
  console.log(resultsToMarkdown(results));
  console.log(`Blackhole sink: ${blackholeSink}`);

  if (jsonArg) {
    const jsonPath = jsonArg.slice('--json='.length);
    fs.writeFileSync(
      jsonPath,
      JSON.stringify({runtime, results}, null, 2) + '\n',
    );
    console.log(`Wrote ${jsonPath}`);
  }
  if (markdownArg) {
    const markdownPath = markdownArg.slice('--markdown='.length);
    fs.writeFileSync(markdownPath, resultsToMarkdown(results));
    console.log(`Wrote ${markdownPath}`);
  }
}

main();
