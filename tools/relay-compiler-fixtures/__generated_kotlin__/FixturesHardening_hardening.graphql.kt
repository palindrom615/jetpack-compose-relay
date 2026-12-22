/**
 * @generated SignedSource<<a1197e29aa633084411243c0ab70f3eb>>
 * @lightSyntaxTransform
 */

package io.github.palindrom615.relay.fixtures.generated

import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayFragment


public typealias FixturesHardening_hardening_FragmentType = FixturesHardening_hardening_Key

public data class FixturesHardening_hardening_Data(
    public val child: FixturesHardening_hardening_Data_Child,
    public val children: List<FixturesHardening_hardening_Data_ChildrenItem>,
    public val `class`: String,
    public val data: Boolean,
    public val homepage: Any?,
    public val id: String,
    public val keywordStatus: KeywordEnum?,
    public val maybeChild: FixturesHardening_hardening_Data_MaybeChild?,
    public val maybeChildren: List<FixturesHardening_hardening_Data_MaybeChildrenItem?>?,
    public val maybeScores: List<Int?>?,
    public val maybeStatuses: List<PostStatus?>?,
    public val mirror: Any?,
    public val `object`: String,
    public val requiredStatus: PostStatus,
    public val scores: List<Int>,
    public val status: PostStatus?,
    public val statuses: List<PostStatus>,
    public val `val`: String?,
    public val `when`: Int?,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesHardening_hardening_Data_parse(raw: Map<String, Any?>): FixturesHardening_hardening_Data = FixturesHardening_hardening_Data(
    child = ((raw["child"] as? Map<String, Any?>)?.let { FixturesHardening_hardening_Data_Child_parse(it) }) ?: error("Relay field 'child' was null"),
    children = ((raw["children"] as? List<*>)?.map { item0 -> ((item0 as? Map<String, Any?>)?.let { FixturesHardening_hardening_Data_ChildrenItem_parse(it) }) ?: error("Relay field 'children' was null") }) ?: error("Relay field 'children' was null"),
    `class` = (raw["class"] as? String) ?: error("Relay field 'class' was null"),
    data = (raw["data"] as? Boolean) ?: error("Relay field 'data' was null"),
    homepage = raw["homepage"],
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    keywordStatus = (raw["keywordStatus"] as? String)?.let { KeywordEnum.safeValueOf(it) },
    maybeChild = (raw["maybeChild"] as? Map<String, Any?>)?.let { FixturesHardening_hardening_Data_MaybeChild_parse(it) },
    maybeChildren = (raw["maybeChildren"] as? List<*>)?.map { item0 -> (item0 as? Map<String, Any?>)?.let { FixturesHardening_hardening_Data_MaybeChildrenItem_parse(it) } },
    maybeScores = (raw["maybeScores"] as? List<*>)?.map { item0 -> (item0 as? Number)?.toInt() },
    maybeStatuses = (raw["maybeStatuses"] as? List<*>)?.map { item0 -> (item0 as? String)?.let { PostStatus.safeValueOf(it) } },
    mirror = raw["mirror"],
    `object` = (raw["object"] as? String) ?: error("Relay field 'object' was null"),
    requiredStatus = (raw["requiredStatus"] as? String)?.let { PostStatus.safeValueOf(it) } ?: error("Relay field 'requiredStatus' was null"),
    scores = ((raw["scores"] as? List<*>)?.map { item0 -> (item0 as? Number)?.toInt() ?: error("Relay field 'scores' was null") }) ?: error("Relay field 'scores' was null"),
    status = (raw["status"] as? String)?.let { PostStatus.safeValueOf(it) },
    statuses = ((raw["statuses"] as? List<*>)?.map { item0 -> (item0 as? String)?.let { PostStatus.safeValueOf(it) } ?: error("Relay field 'statuses' was null") }) ?: error("Relay field 'statuses' was null"),
    `val` = raw["val"] as? String,
    `when` = (raw["when"] as? Number)?.toInt(),
)

public data class FixturesHardening_hardening_Data_Child(
    public val id: String,
    public val `object`: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesHardening_hardening_Data_Child_parse(raw: Map<String, Any?>): FixturesHardening_hardening_Data_Child = FixturesHardening_hardening_Data_Child(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
    `object` = (raw["object"] as? String) ?: error("Relay field 'object' was null"),
)

public data class FixturesHardening_hardening_Data_ChildrenItem(
    public val id: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesHardening_hardening_Data_ChildrenItem_parse(raw: Map<String, Any?>): FixturesHardening_hardening_Data_ChildrenItem = FixturesHardening_hardening_Data_ChildrenItem(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
)

public data class FixturesHardening_hardening_Data_MaybeChild(
    public val id: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesHardening_hardening_Data_MaybeChild_parse(raw: Map<String, Any?>): FixturesHardening_hardening_Data_MaybeChild = FixturesHardening_hardening_Data_MaybeChild(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
)

public data class FixturesHardening_hardening_Data_MaybeChildrenItem(
    public val id: String,
)

@Suppress("UNCHECKED_CAST")
public fun FixturesHardening_hardening_Data_MaybeChildrenItem_parse(raw: Map<String, Any?>): FixturesHardening_hardening_Data_MaybeChildrenItem = FixturesHardening_hardening_Data_MaybeChildrenItem(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
)

public interface FixturesHardening_hardening_Key : FragmentRef<FixturesHardening_hardening_Data>


public object FixturesHardening_hardening : RelayFragment<FixturesHardening_hardening_Key, FixturesHardening_hardening_Data> {
    public const val hash: String = "b1196cfd5fbaacf04c5118a7a8b19b66"
    public val nodeJson: String = """{
  "argumentDefinitions": [],
  "kind": "Fragment",
  "metadata": null,
  "name": "FixturesHardening_hardening",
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
      "name": "object",
      "storageKey": null
    },
    {
      "alias": null,
      "args": null,
      "kind": "ScalarField",
      "name": "when",
      "storageKey": null
    },
    {
      "alias": null,
      "args": null,
      "kind": "ScalarField",
      "name": "data",
      "storageKey": null
    },
    {
      "alias": null,
      "args": null,
      "kind": "ScalarField",
      "name": "val",
      "storageKey": null
    },
    {
      "alias": "class",
      "args": null,
      "kind": "ScalarField",
      "name": "object",
      "storageKey": null
    },
    {
      "alias": null,
      "args": null,
      "kind": "ScalarField",
      "name": "status",
      "storageKey": null
    },
    {
      "alias": null,
      "args": null,
      "kind": "ScalarField",
      "name": "requiredStatus",
      "storageKey": null
    },
    {
      "alias": null,
      "args": null,
      "kind": "ScalarField",
      "name": "keywordStatus",
      "storageKey": null
    },
    {
      "alias": null,
      "args": null,
      "kind": "ScalarField",
      "name": "homepage",
      "storageKey": null,
      "concreteType": "URL"
    },
    {
      "alias": null,
      "args": null,
      "kind": "ScalarField",
      "name": "mirror",
      "storageKey": null,
      "concreteType": "URL"
    },
    {
      "alias": null,
      "args": null,
      "kind": "ScalarField",
      "name": "scores",
      "storageKey": null
    },
    {
      "alias": null,
      "args": null,
      "kind": "ScalarField",
      "name": "maybeScores",
      "storageKey": null
    },
    {
      "alias": null,
      "args": null,
      "kind": "ScalarField",
      "name": "statuses",
      "storageKey": null
    },
    {
      "alias": null,
      "args": null,
      "kind": "ScalarField",
      "name": "maybeStatuses",
      "storageKey": null
    },
    {
      "alias": null,
      "args": null,
      "concreteType": "Hardening",
      "kind": "LinkedField",
      "name": "child",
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
          "name": "object",
          "storageKey": null
        }
      ],
      "storageKey": null
    },
    {
      "alias": null,
      "args": null,
      "concreteType": "Hardening",
      "kind": "LinkedField",
      "name": "maybeChild",
      "plural": false,
      "selections": [
        {
          "alias": null,
          "args": null,
          "kind": "ScalarField",
          "name": "id",
          "storageKey": null
        }
      ],
      "storageKey": null
    },
    {
      "alias": null,
      "args": null,
      "concreteType": "Hardening",
      "kind": "LinkedField",
      "name": "children",
      "plural": true,
      "selections": [
        {
          "alias": null,
          "args": null,
          "kind": "ScalarField",
          "name": "id",
          "storageKey": null
        }
      ],
      "storageKey": null
    },
    {
      "alias": null,
      "args": null,
      "concreteType": "Hardening",
      "kind": "LinkedField",
      "name": "maybeChildren",
      "plural": true,
      "selections": [
        {
          "alias": null,
          "args": null,
          "kind": "ScalarField",
          "name": "id",
          "storageKey": null
        }
      ],
      "storageKey": null
    }
  ],
  "type": "Hardening",
  "abstractKey": null
}"""
    public override val fragment: ReaderFragment by lazy { RelayArtifactJson.parseFragment(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): FixturesHardening_hardening_Data = FixturesHardening_hardening_Data_parse(raw)
}
