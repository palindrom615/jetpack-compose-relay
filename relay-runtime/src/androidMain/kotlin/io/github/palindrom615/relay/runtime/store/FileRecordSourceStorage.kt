package io.github.palindrom615.relay.runtime.store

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
    /**
     * Codec registry used by [load] to restore typed custom scalars
     * (loop5 L5-11). [save] writes `codec:<type>` tags for values the
     * store's registry encodes; loading such a file without the same
     * registry throws. Pass the store's registry here:
     * `FileRecordSourceStorage(file, store.scalarCodecs)`.
     */
    private var scalarCodecs: ScalarCodecRegistry? = null

    public constructor(file: File, scalarCodecs: ScalarCodecRegistry) : this(file) {
        this.scalarCodecs = scalarCodecs
    }

    // Serialized (loop8): concurrent saves could rename an older
    // snapshot over a newer one when the older export finished last.
    @Synchronized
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
        return RelayStorePersistence.deserialize(file.readText(), scalarCodecs)
    }
}
