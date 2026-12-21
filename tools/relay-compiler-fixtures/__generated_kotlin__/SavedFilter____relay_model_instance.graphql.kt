/**
 * @generated SignedSource<<8720c4337e73141688397635ad9b4333>>
 * @lightSyntaxTransform
 */

package io.relaykotlin.fixtures.generated

import io.relaykotlin.runtime.query.FragmentRef
import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.RelayArtifactJson
import io.relaykotlin.runtime.query.RelayFragment


public typealias SavedFilter____relay_model_instance_FragmentType = SavedFilter____relay_model_instance_Key

public data class SavedFilter____relay_model_instance_Data(
    public val __relay_model_instance: Any?,
)

@Suppress("UNCHECKED_CAST")
public fun SavedFilter____relay_model_instance_Data_parse(raw: Map<String, Any?>): SavedFilter____relay_model_instance_Data = SavedFilter____relay_model_instance_Data(
    __relay_model_instance = raw["__relay_model_instance"],
)

public interface SavedFilter____relay_model_instance_Key : FragmentRef<SavedFilter____relay_model_instance_Data>


public object SavedFilter____relay_model_instance : RelayFragment<SavedFilter____relay_model_instance_Key, SavedFilter____relay_model_instance_Data> {
    public val nodeJson: String = """{
  "argumentDefinitions": [],
  "kind": "Fragment",
  "metadata": null,
  "name": "SavedFilter____relay_model_instance",
  "selections": [
    {
      "alias": null,
      "args": null,
      "fragment": {
        "args": null,
        "kind": "FragmentSpread",
        "name": "SavedFilter__id"
      },
      "kind": "RelayResolver",
      "name": "__relay_model_instance",
      "resolverModule": {"__relayResolverModel": {"graphqlModuleName": "SavedFilter__id", "graphqlModulePath": "SavedFilter__id", "resolverFn": {"__jsModule": "../src/FixturesClientEdges.js", "importName": "SavedFilter"}, "injectedFieldName": "id", "injectedFieldIsPlural": true}},
      "path": "__relay_model_instance"
    }
  ],
  "type": "SavedFilter",
  "abstractKey": null
}"""
    public override val fragment: ReaderFragment by lazy { RelayArtifactJson.parseFragment(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): SavedFilter____relay_model_instance_Data = SavedFilter____relay_model_instance_Data_parse(raw)
}
