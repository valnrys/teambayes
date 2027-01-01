package io.github.valnrys.teambayes.backup

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/**
 * A copy of what was on the phone just before a restore, so the restore can be undone.
 *
 * It is one backup file, `before-restore.json`, in [dir] (the app's own
 * `filesDir/backup`, which no other app can read and which Android's cloud backup never
 * takes, since backup is off). It is written to a temporary file first and then renamed
 * over the old one, so a crash mid-write leaves either the old copy or the new one, never
 * half a file. It stays until the organiser undoes the restore or says to keep the
 * restored data, so the offer to undo survives leaving the screen and the app being closed.
 *
 * **It is never replaced.** [save] refuses while a copy exists, so a second restore can't
 * quietly overwrite the only copy of the data from before the first. Only [delete] removes
 * one, and the callers delete only after the organiser decided, or a copy they just made.
 *
 * **One per process.** [AppContainer][io.github.valnrys.teambayes.AppContainer] holds the
 * app's only instance, and everything that reads, writes or deletes the copy holds [lock]
 * while it does, so two screens' ViewModels (or the start-up check) can't interleave.
 *
 * @param dir the folder to keep it in; made on the first [save].
 * @param io where the file work runs; tests pass their own dispatcher.
 */
class SafetyCopy(private val dir: File, private val io: CoroutineDispatcher = Dispatchers.IO) {

    /** Held by every user of the copy around each check-then-act on it. Not re-entrant. */
    val lock = Mutex()

    private val file get() = File(dir, FILE_NAME)
    private val temp get() = File(dir, "$FILE_NAME.tmp")

    /**
     * Stores [json] as the copy. Returns only once it's safely on disk.
     *
     * @throws IOException if it couldn't be written, or if a copy already exists (which is
     *   never touched).
     */
    suspend fun save(json: String): Unit = withContext(io) {
        if (file.exists()) throw IOException("A safety copy is already kept")
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Couldn't make the folder for the safety copy")
        try {
            FileOutputStream(temp).use { out ->
                out.write(json.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            if (!temp.renameTo(file)) throw IOException("Couldn't move the safety copy into place")
        } catch (e: IOException) {
            temp.delete()
            throw e
        }
    }

    /** The stored copy's text, or `null` if there is none. @throws IOException if it can't be read. */
    suspend fun read(): String? = withContext(io) {
        if (file.isFile) file.readText(Charsets.UTF_8) else null
    }

    /** True if a copy is kept. Touches the disk: call it off the main thread. */
    fun exists(): Boolean = file.exists()

    /** When the stored copy was written, or `null` if there is none. Touches the disk: call it off the main thread. */
    fun savedAt(): Instant? = file.takeIf { it.isFile }?.lastModified()?.takeIf { it > 0 }?.let(Instant::ofEpochMilli)

    /** Removes the copy (and any leftover temporary file). Having none is fine. */
    suspend fun delete(): Unit = withContext(io) {
        temp.delete()
        file.delete()
    }

    companion object {
        /** The copy's file name inside its folder. */
        const val FILE_NAME = "before-restore.json"

        /** The folder inside the app's `filesDir` that holds it. */
        const val DIR_NAME = "backup"
    }
}
