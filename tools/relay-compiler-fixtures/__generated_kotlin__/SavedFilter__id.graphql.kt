/**
 * @generated SignedSource<<b49159e794f322d8fe231961d5719d46>>
 * @lightSyntaxTransform
 */

package io.relaykotlin.fixtures.generated

import io.relaykotlin.runtime.query.FragmentRef
import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.RelayArtifactJson
import io.relaykotlin.runtime.query.RelayFragment


public typealias SavedFilter__id_FragmentType = SavedFilter__id_Key

public data class SavedFilter__id_Data(
    public val id: String,
)

@Suppress("UNCHECKED_CAST")
public fun SavedFilter__id_Data_parse(raw: Map<String, Any?>): SavedFilter__id_Data = SavedFilter__id_Data(
    id = (raw["id"] as? String) ?: error("Relay field 'id' was null"),
)

public interface SavedFilter__id_Key : FragmentRef<SavedFilter__id_Data>


public object SavedFilter__id : RelayFragment<SavedFilter__id_Key, SavedFilter__id_Data> {
    public val nodeJson: String = """{
  "argumentDefinitions": [],
  "kind": "Fragment",
  "metadata": null,
  "name": "SavedFilter__id",
  "selections": [
    {
      "kind": "ClientExtension",
      "selections": [
        {
          "alias": null,
          "args": null,
          "kind": "ScalarField",
          "name": "id",
          "storageKey": null
        }
      ]
    }
  ],
  "type": "SavedFilter",
  "abstractKey": null
}"""
    public override val fragment: ReaderFragment by lazy { RelayArtifactJson.parseFragment(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): SavedFilter__id_Data = SavedFilter__id_Data_parse(raw)
}
