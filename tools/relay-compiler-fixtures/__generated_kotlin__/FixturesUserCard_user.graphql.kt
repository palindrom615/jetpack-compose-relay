/**
 * @generated SignedSource<<396f3aa3241a0115957c919908015cb8>>
 * @lightSyntaxTransform
 */

package io.relaykotlin.fixtures.generated

import io.relaykotlin.runtime.query.FragmentRef
import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.RelayArtifactJson
import io.relaykotlin.runtime.query.RelayFragment


public typealias FixturesUserCard_user_FragmentType = FixturesUserCard_user_Key

public data class FixturesUserCard_user_Data(
    public val avatarUrl: String?,
    public val bio: String? = null,
    public val id: String,
    public val name: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesUserCard_user_Data_parse(raw: Map<String, Any?>): FixturesUserCard_user_Data = FixturesUserCard_user_Data(
    avatarUrl = raw["avatarUrl"] as? String,
    bio = raw["bio"] as? String,
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    name = (raw["name"] as? String) ?: error("Relay field 'name' was null"),
)

public interface FixturesUserCard_user_Key : FragmentRef<FixturesUserCard_user_Data>


public object FixturesUserCard_user : RelayFragment<FixturesUserCard_user_Key, FixturesUserCard_user_Data> {
    public const val hash: String = "93ad5dddadf133fff721047d97e2fab3"
    public val nodeJson: String = """{
  "argumentDefinitions": [
    {
      "defaultValue": 64,
      "kind": "LocalArgument",
      "name": "avatarSize"
    },
    {
      "defaultValue": false,
      "kind": "LocalArgument",
      "name": "showBio"
    }
  ],
  "kind": "Fragment",
  "metadata": null,
  "name": "FixturesUserCard_user",
  "selections": [
    {
      "alias": null,
      "args": null,
      "kind": "ScalarField",
      "name": "id",
      "storageKey": null
    },
    {
      "kind": "RequiredField",
      "field": {
        "alias": null,
        "args": null,
        "kind": "ScalarField",
        "name": "name",
        "storageKey": null
      },
      "action": "THROW"
    },
    {
      "condition": "showBio",
      "kind": "Condition",
      "passingValue": true,
      "selections": [
        {
          "alias": null,
          "args": null,
          "kind": "ScalarField",
          "name": "bio",
          "storageKey": null
        }
      ]
    },
    {
      "alias": null,
      "args": [
        {
          "kind": "Variable",
          "name": "size",
          "variableName": "avatarSize"
        }
      ],
      "kind": "ScalarField",
      "name": "avatarUrl",
      "storageKey": null
    }
  ],
  "type": "User",
  "abstractKey": null
}"""
    public override val fragment: ReaderFragment by lazy { RelayArtifactJson.parseFragment(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesUserCard_user_Data = FixturesUserCard_user_Data_parse(raw)
}
