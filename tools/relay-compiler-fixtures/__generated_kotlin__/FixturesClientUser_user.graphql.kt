/**
 * @generated SignedSource<<15ec1f76fff0b370e196e4ecfedd2281>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayFragment
import io.github.palindrom615.relay.runtime.store.RelayResolverRegistry


public typealias FixturesClientUser_user_FragmentType = FixturesClientUser_user_Key

public data class FixturesClientUser_user_Data(
    public val draftNote: String?,
    public val greeting: String?,
    public val id: String,
    public val isSelected: Boolean?,
    public val name: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesClientUser_user_Data_parse(raw: Map<String, Any?>): FixturesClientUser_user_Data = FixturesClientUser_user_Data(
    draftNote = raw["draftNote"] as? String,
    greeting = raw["greeting"] as? String,
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    isSelected = raw["isSelected"] as? Boolean,
    name = (raw["name"] as? String) ?: error("Relay field 'name' was null"),
)

public interface FixturesClientUser_user_Key : FragmentRef<FixturesClientUser_user_Data>


public object FixturesClientUser_user : RelayFragment<FixturesClientUser_user_Key, FixturesClientUser_user_Data> {
    public const val hash: String = "aa56d9bd30c0717d4ca64649a989a8eb"
    public val nodeJson: String = """{
  "argumentDefinitions": [],
  "kind": "Fragment",
  "metadata": null,
  "name": "FixturesClientUser_user",
  "selections": [
    {
      "alias": null,
      "args": null,
      "kind": "ScalarField",
      "name": "id",
      "storageKey": null
    },
    {
      "alias": null,
      "args": null,
      "kind": "ScalarField",
      "name": "name",
      "storageKey": null
    },
    {
      "alias": null,
      "args": null,
      "fragment": {
        "args": null,
        "kind": "FragmentSpread",
        "name": "FixturesUserGreeting_user"
      },
      "kind": "RelayResolver",
      "name": "greeting",
      "resolverModule": {"__jsModule": "../src/FixturesClient.js", "importName": "greeting"},
      "path": "greeting"
    },
    {
      "kind": "ClientExtension",
      "selections": [
        {
          "alias": null,
          "args": null,
          "kind": "ScalarField",
          "name": "isSelected",
          "storageKey": null
        },
        {
          "alias": null,
          "args": null,
          "kind": "ScalarField",
          "name": "draftNote",
          "storageKey": null
        }
      ]
    }
  ],
  "type": "User",
  "abstractKey": null
}"""
    public override val fragment: ReaderFragment by lazy { RelayArtifactJson.parseFragment(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesClientUser_user_Data = FixturesClientUser_user_Data_parse(raw)

    /** Registers the `User.greeting` Relay Resolver implementation. */
    public fun registerGreetingResolver(
        registry: RelayResolverRegistry,
        resolver: (dep: FixturesUserGreeting_user_Data?, args: Map<String, Any?>) -> String?,
    ) {
        registry.register("User", "greeting") { dep, args ->
            resolver(dep?.let { raw -> FixturesUserGreeting_user.parseData(raw) }, args)
        }
    }
}
