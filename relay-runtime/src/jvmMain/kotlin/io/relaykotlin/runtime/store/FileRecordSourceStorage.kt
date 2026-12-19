package io.relaykotlin.runtime.store

import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * File-backed offline persistence for [RelayStore] on JVM (parity item 22).
 *
 * [save] writes the versioned snapshot ([RelayStore.exportSnapshot], base
 * source only) to a temp file in the same directory, fsyncs it, then
 * atomically renames it over the target — a crash mid-save leaves either
 * the old or the new complete snapshot, never a torn file. [load] reads
 * current and legacy unversioned snapshots; a missing file loads empty.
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
            try {
                Files.move(
                    temp.toPath(),
                    file.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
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
