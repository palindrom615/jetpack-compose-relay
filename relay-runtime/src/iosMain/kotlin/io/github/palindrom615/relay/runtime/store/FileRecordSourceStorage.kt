package io.github.palindrom615.relay.runtime.store

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUserDomainMask
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.create
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile

/**
 * File-backed offline persistence for [RelayStore] on iOS (loop7,
 * iOS phase 2), the counterpart of the JVM/Android
 * `FileRecordSourceStorage(File)`. Takes a filesystem [path] (see
 * [defaultPath] for the app Documents directory).
 *
 * [save] writes the versioned snapshot ([RelayStore.exportSnapshot],
 * base source only) with `NSString.writeToFile(atomically = true)`,
 * which writes a temp file in the same directory and renames it over
 * the target — a crash mid-save leaves either the old or the new
 * complete snapshot, never a torn file. The parent directory is
 * created if needed. [load] reads current and legacy unversioned
 * snapshots; a missing file loads empty.
 *
 * Verification status: Kotlin/Native iOS targets compile only on
 * macOS, so this file is type-checked by the macOS CI job and its
 * round-trip test runs in the iOS simulator job, not in the Linux
 * development VM.
 */
@OptIn(ExperimentalForeignApi::class)
public class FileRecordSourceStorage(
    private val path: String,
) {
    /**
     * Codec registry used by [load] to restore typed custom scalars
     * (loop5 L5-11). [save] writes `codec:<type>` tags for values the
     * store's registry encodes; loading such a file without the same
     * registry throws. Pass the store's registry here:
     * `FileRecordSourceStorage(path, store.scalarCodecs)`.
     */
    private var scalarCodecs: ScalarCodecRegistry? = null

    /** Serializes [save] so an older snapshot cannot rename over a newer one. */
    private val saveLock = StoreLock()

    public constructor(path: String, scalarCodecs: ScalarCodecRegistry) : this(path) {
        this.scalarCodecs = scalarCodecs
    }

    public fun save(store: RelayStore): Unit = saveLock.withLock { saveLocked(store) }

    private fun saveLocked(store: RelayStore) {
        val parent = path.substringBeforeLast('/', missingDelimiterValue = "")
        if (parent.isNotEmpty()) {
            memScoped {
                val error = alloc<ObjCObjectVar<NSError?>>()
                val created = NSFileManager.defaultManager.createDirectoryAtPath(
                    path = parent,
                    withIntermediateDirectories = true,
                    attributes = null,
                    error = error.ptr,
                )
                if (!created && error.value != null) {
                    throw IllegalStateException(
                        "Could not create directory $parent: " +
                            error.value?.localizedDescription,
                    )
                }
            }
        }
        memScoped {
            val error = alloc<ObjCObjectVar<NSError?>>()
            val written = NSString.create(string = store.exportSnapshot()).writeToFile(
                path = path,
                atomically = true,
                encoding = NSUTF8StringEncoding,
                error = error.ptr,
            )
            if (!written) {
                throw IllegalStateException(
                    "Could not write Relay store snapshot to $path: " +
                        error.value?.localizedDescription,
                )
            }
        }
    }

    public fun load(): RecordSource {
        if (!NSFileManager.defaultManager.fileExistsAtPath(path)) return RecordSource()
        val text = memScoped {
            val error = alloc<ObjCObjectVar<NSError?>>()
            val contents = NSString.stringWithContentsOfFile(
                path = path,
                encoding = NSUTF8StringEncoding,
                error = error.ptr,
            )
            contents?.toString() ?: throw IllegalStateException(
                "Could not read Relay store snapshot at $path: " +
                    error.value?.localizedDescription,
            )
        }
        return RelayStorePersistence.deserialize(text, scalarCodecs)
    }

    public companion object {
        /**
         * Path for [fileName] in the app's Documents directory (the
         * usual place for a persisted store snapshot on iOS).
         */
        public fun defaultPath(fileName: String = "relay_store.json"): String {
            val documents = NSSearchPathForDirectoriesInDomains(
                NSDocumentDirectory,
                NSUserDomainMask,
                true,
            ).firstOrNull()?.toString()
                ?: throw IllegalStateException("No Documents directory available")
            return "$documents/$fileName"
        }
    }
}
