/**
 * @generated SignedSource<<75128e2c393fde3b8f0c9dfc30c01b06>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayFragment
import io.github.palindrom615.relay.runtime.query.RelayResult


public typealias FixturesSemantic_user_FragmentType = FixturesSemantic_user_Key

public data class FixturesSemantic_user_Data(
    public val id: String,
    public val labels: List<String>,
    public val nickname: String,
    public val riskyBio: RelayResult<String?>,
    public val semanticBestFriend: FixturesSemantic_user_Data_SemanticBestFriend,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesSemantic_user_Data_parse(raw: Map<String, Any?>): FixturesSemantic_user_Data = FixturesSemantic_user_Data(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    labels = ((raw["labels"] as? List<*>)?.map { item0 -> (item0 as? String) ?: error("Relay field 'labels' was null") }) ?: error("Relay field 'labels' was null"),
    nickname = (raw["nickname"] as? String) ?: error("Relay field 'nickname' was null"),
    riskyBio = (raw["riskyBio"] as? RelayResult<*>)?.let { result -> when (result) { is RelayResult.Ok -> RelayResult.Ok(result.value as? String); is RelayResult.Err -> result } } ?: runCatching { RelayResult.Ok(raw["riskyBio"] as? String) }.getOrElse { RelayResult.Err(listOf(it)) },
    semanticBestFriend = ((raw["semanticBestFriend"] as? Map<String, Any?>)?.let { FixturesSemantic_user_Data_SemanticBestFriend_parse(it) }) ?: error("Relay field 'semanticBestFriend' was null"),
)

public data class FixturesSemantic_user_Data_SemanticBestFriend(
    public val id: String,
    public val nickname: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesSemantic_user_Data_SemanticBestFriend_parse(raw: Map<String, Any?>): FixturesSemantic_user_Data_SemanticBestFriend = FixturesSemantic_user_Data_SemanticBestFriend(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    nickname = (raw["nickname"] as? String) ?: error("Relay field 'nickname' was null"),
)

public interface FixturesSemantic_user_Key : FragmentRef<FixturesSemantic_user_Data>


public object FixturesSemantic_user : RelayFragment<FixturesSemantic_user_Key, FixturesSemantic_user_Data> {
    public const val hash: String = "557ed4c04c5884b1ba37536581437062"
    public val nodeJson: String = """{
  "argumentDefinitions": [],
  "kind": "Fragment",
  "metadata": {
    "throwOnFieldError": true
  },
  "name": "FixturesSemantic_user",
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
      "name": "nickname",
      "storageKey": null
    },
    {
      "alias": null,
      "args": null,
      "kind": "ScalarField",
      "name": "labels",
      "storageKey": null
    },
    {
      "alias": null,
      "args": null,
      "concreteType": "User",
      "kind": "LinkedField",
      "name": "semanticBestFriend",
      "plural": false,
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
          "name": "nickname",
          "storageKey": null
        }
      ],
      "storageKey": null
    },
    {
      "kind": "CatchField",
      "field": {
        "alias": null,
        "args": null,
        "kind": "ScalarField",
        "name": "riskyBio",
        "storageKey": null
      },
      "to": "RESULT"
    }
  ],
  "type": "User",
  "abstractKey": null
}"""
    public override val fragment: ReaderFragment by lazy { RelayArtifactJson.parseFragment(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesSemantic_user_Data = FixturesSemantic_user_Data_parse(raw)
}
