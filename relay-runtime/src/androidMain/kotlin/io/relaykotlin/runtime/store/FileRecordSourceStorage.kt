package io.relaykotlin.runtime.store

import java.io.File
import java.io.FileOutputStream

/**
 * File-backed offline persistence for [RelayStore] on Android (e.g.
 * `File(context.cacheDir, "relay_store.json")`; parity item 22).
 *
 * [save] writes the versioned snapshot ([RelayStore.exportSnapshot], base
 * source only) to a temp file in the same directory, fsyncs it, then
 * renames it over the target (POSIX rename replaces atomically; the JVM
 * variant uses `Files.move(ATOMIC_MOVE)`, which needs API 26, above this
 * library's minSdk 24). A crash mid-save leaves either the old or the new
 * complete snapshot, never a torn file. [load] reads current and legacy
 * unversioned snapshots; a missing file loads empty.
 */
public class FileRecordSourceStorage(
    private val file: File,
) {
    public fun save(store: RelayStore) {
        val directory = file.absoluteFile.parentFile
        directory?.mkdirs()
        val temp = File.createTempFile(file.name + ".", ".tmp", directory)
        try {
            FileOutputStream(temp).use { out ->
                out.write(store.exportSnapshot().toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            check(temp.renameTo(file)) {
                "Failed to atomically replace ${file.absolutePath} with ${temp.absolutePath}"
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    public fun load(): RecordSource {
        if (!file.exists()) return RecordSource()
        return RelayStorePersistence.deserialize(file.readText())
    }
}
