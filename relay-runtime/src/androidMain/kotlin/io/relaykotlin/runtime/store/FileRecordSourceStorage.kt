package io.relaykotlin.runtime.store

import java.io.File

/**
 * File-backed offline persistence for [RelayStore] on Android (e.g. `File(context.cacheDir, "relay_store.json")`).
 */
class FileRecordSourceStorage(
    private val file: File,
) {
    fun save(store: RelayStore) {
        file.parentFile?.mkdirs()
        file.writeText(RelayStorePersistence.serialize(store.getRecordSourceSnapshot()))
    }

    fun load(): RecordSource {
        if (!file.exists()) return RecordSource()
        return RelayStorePersistence.deserialize(file.readText())
    }
}
