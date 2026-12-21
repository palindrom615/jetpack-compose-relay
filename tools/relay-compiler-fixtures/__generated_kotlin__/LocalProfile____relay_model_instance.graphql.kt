/**
 * @generated SignedSource<<9d2b754edbf59cd80600685f5a7bc842>>
 * @lightSyntaxTransform
 */

package io.relaykotlin.fixtures.generated

import io.relaykotlin.runtime.query.FragmentRef
import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.RelayArtifactJson
import io.relaykotlin.runtime.query.RelayFragment


public typealias LocalProfile____relay_model_instance_FragmentType = LocalProfile____relay_model_instance_Key

public data class LocalProfile____relay_model_instance_Data(
    public val __relay_model_instance: LocalProfile,
)

@Suppress("UNCHECKED_CAST")
public fun LocalProfile____relay_model_instance_Data_parse(raw: Map<String, Any?>): LocalProfile____relay_model_instance_Data = LocalProfile____relay_model_instance_Data(
    __relay_model_instance = (raw["__relay_model_instance"] as? LocalProfile) ?: error("Relay field of custom scalar 'LocalProfile' (mapped to LocalProfile) held an undecodable value; register a ScalarCodec for 'LocalProfile' on RelayStore.scalarCodecs so it is decoded before parseData"),
)

public interface LocalProfile____relay_model_instance_Key : FragmentRef<LocalProfile____relay_model_instance_Data>


public object LocalProfile____relay_model_instance : RelayFragment<LocalProfile____relay_model_instance_Key, LocalProfile____relay_model_instance_Data> {
    public val nodeJson: String = """{
  "argumentDefinitions": [],
  "kind": "Fragment",
  "metadata": null,
  "name": "LocalProfile____relay_model_instance",
  "selections": [
    {
      "kind": "ClientExtension",
      "selections": [
        {
          "alias": null,
          "args": null,
          "kind": "ScalarField",
          "name": "__relay_model_instance",
          "storageKey": null,
          "concreteType": "LocalProfileModel"
        }
      ]
    }
  ],
  "type": "LocalProfile",
  "abstractKey": null
}"""
    public override val fragment: ReaderFragment by lazy { RelayArtifactJson.parseFragment(nodeJson) }
    public override fun parseData(raw: Map<String, Any?>): LocalProfile____relay_model_instance_Data = LocalProfile____relay_model_instance_Data_parse(raw)
}
