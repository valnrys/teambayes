package io.github.valnrys.teambayes.backup

import io.github.valnrys.teambayes.data.BackupRepository
import io.github.valnrys.teambayes.data.Snapshot
import io.github.valnrys.teambayes.data.backup.BackupCodec
import io.github.valnrys.teambayes.data.backup.DecodeResult
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
 * **Whether it is an undo is kept on disk too.** A copy is an undo only once its restore
 * has replaced the phone's data. Beside the copy's folder (not in it: a folder that
 * refuses to let a file go may refuse new ones as well) a small note says when it is not,
 * or may not be: written as a restore starts ([save]), cleared once its replace commits
 * ([markUndo]), changed when a failed restore or a finished undo can't remove the copy
 * ([markNotRestored], [markPutBack]). [status] reads it with the copy, so after Android
 * closes the app a new screen still knows. When in doubt (a note that can't be read, or
 * one left by work that never said how it ended), the copy counts as [Kind.UNSURE]: it can
 * be removed, never put back.
 *
 * **One per process.** [AppContainer][io.github.valnrys.teambayes.AppContainer] holds the
 * app's only instance, and everything that reads, writes or deletes the copy holds [lock]
 * while it does, so two screens' ViewModels (or the start-up check) can't interleave.
 *
 * @param dir the folder to keep it in; made on the first [save].
 * @param io where the file work runs; tests pass their own dispatcher.
 */
open class SafetyCopy(private val dir: File, private val io: CoroutineDispatcher = Dispatchers.IO) {

    /**
     * Whether a copy is kept, and when it was written if that can be told.
     *
     * @property savedAt `null` when the file's time can't be read or is at or before the
     *   start of 1970 (a phone whose clock was that far wrong): the copy is still kept.
     * @property kind what the copy can be used for. Always given (no default), so nothing
     *   can be an undo by leaving it out; with no copy kept it means nothing.
     */
    data class Status(val kept: Boolean, val savedAt: Instant?, val kind: Kind)

    /** What a kept copy is for. */
    enum class Kind {
        /** What was on the phone before a restore that went ahead: it can be put back. */
        UNDO,

        /** Made by a restore that then failed: it equals what was, and is, on the phone. Remove only. */
        NOT_RESTORED,

        /** Its undo has already put it back. Remove only. */
        PUT_BACK,

        /** This app can't tell which of those it is. Remove only. */
        UNSURE,
    }

    /** Held by every user of the copy around each check-then-act on it. Not re-entrant. */
    val lock = Mutex()

    private val _changes = MutableStateFlow(0)

    /**
     * Goes up each time this object writes or deletes the copy, so a screen showing whether
     * a copy is kept can look again (the app's own check for a leftover runs without one).
     */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    private val file get() = File(dir, FILE_NAME)
    private val temp get() = File(dir, "$FILE_NAME.tmp")

    /** The note saying the copy isn't (or may not be) an undo. Beside [dir], not in it. */
    private val note get() = File(dir.absoluteFile.parentFile, "${dir.name}$NOTE_SUFFIX")

    private val noteTemp get() = File(note.path + ".tmp")

    /** Writes the note whole or not at all; a half-written one is never left behind. */
    private fun writeNote(text: String) {
        val tmp = noteTemp
        try {
            FileOutputStream(tmp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            if (!tmp.renameTo(note)) throw IOException("Couldn't write the safety copy's note")
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    /**
     * Marks the copy an undo: its restore has replaced the phone's data. If the note can't
     * be cleared, the copy stays [Kind.UNSURE] (so it can't be put back), which is the safe
     * way to be wrong. Never throws, apart from cancellation.
     */
    suspend fun markUndo(): Unit = withContext(io) {
        try {
            if (!note.delete() && note.exists()) throw IOException("note stays")
        } catch (_: Exception) {
            // Stays unsure.
        }
        _changes.update { it + 1 }
    }

    /** The copy's restore failed and the copy couldn't be removed. Never throws; left unsure if it can't be noted. */
    suspend fun markNotRestored(): Unit = noteQuietly(NOTE_NOT_RESTORED)

    /** The copy's undo has put it back, but the copy couldn't be removed. Never throws; left unsure if it can't be noted. */
    suspend fun markPutBack(): Unit = noteQuietly(NOTE_PUT_BACK)

    /**
     * An undo is about to replace the phone's data with the copy. Until it ends the copy is
     * [Kind.UNSURE], so if the app stops half-way nothing offers to put it back a second time.
     * [phoneNow] is the fingerprint of the phone's data just before the undo
     * ([BackupCodec.fingerprint]), so the leftover check can prove later that the undo never
     * happened ([forgetIfNothingToUndo]).
     *
     * @throws IOException if the note can't be written: the undo must not start.
     */
    suspend fun markUndoing(phoneNow: String?): Unit = withContext(io) {
        try {
            writeNote(NOTE_UNDOING + (phoneNow?.let { ":$it" } ?: ""))
        } finally {
            _changes.update { it + 1 }
        }
    }

    /** A restore or undo the note says was under way, and the fingerprint it wrote down. */
    data class Interrupted(val undoing: Boolean, val fingerprint: String)

    /**
     * The restore or undo the note says was under way, if it wrote down a fingerprint; `null`
     * otherwise (no note, another note, a note from before fingerprints, or one that can't
     * be read). Call holding [lock].
     */
    suspend fun interrupted(): Interrupted? = withContext(io) {
        try {
            if (!note.exists()) return@withContext null
            val text = note.readText(Charsets.UTF_8)
            val (kind, print) = text.split(':', limit = 2).takeIf { it.size == 2 } ?: return@withContext null
            when (kind) {
                NOTE_RESTORING -> Interrupted(undoing = false, fingerprint = print)
                NOTE_UNDOING -> Interrupted(undoing = true, fingerprint = print)
                else -> null
            }?.takeIf { it.fingerprint.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun noteQuietly(text: String): Unit = withContext(io) {
        try {
            writeNote(text)
        } catch (_: Exception) {
            // The note already says "restoring" or "undoing", so the copy reads as unsure.
        }
        _changes.update { it + 1 }
    }

    /**
     * Stores [json] as the copy, for a restore about to run. Returns only once it's safely on
     * disk. Until [markUndo] the copy is [Kind.UNSURE]: the note saying so is written first,
     * with [restoring], the fingerprint of the data the restore will put on the phone, so the
     * leftover check can prove later that the restore went ahead ([forgetIfNothingToUndo]).
     *
     * @throws IOException if it couldn't be written (or its note couldn't), or if a copy
     *   already exists (which is never touched).
     */
    suspend fun save(json: String, restoring: String? = null): Unit = withContext(io) {
        if (file.exists()) throw IOException("A safety copy is already kept")
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Couldn't make the folder for the safety copy")
        try {
            writeNote(NOTE_RESTORING + (restoring?.let { ":$it" } ?: ""))
            FileOutputStream(temp).use { out ->
                out.write(json.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            if (!temp.renameTo(file)) throw IOException("Couldn't move the safety copy into place")
        } catch (e: IOException) {
            temp.delete()
            throw e
        } finally {
            _changes.update { it + 1 }
        }
    }

    /** The stored copy's text, or `null` if there is none. @throws IOException if it can't be read. */
    open suspend fun read(): String? = withContext(io) {
        if (file.isFile) file.readText(Charsets.UTF_8) else null
    }

    /**
     * The one answer to "is a copy kept?", used both to block a restore and to show the
     * offer, so the two can never disagree. If the disk can't say, a copy counts as kept
     * (with no time): the offer then shows, so the organiser can still undo or let it go.
     * Touches the disk: call it off the main thread, holding [lock].
     */
    open fun status(): Status = try {
        if (!file.exists()) {
            Status(kept = false, savedAt = null, kind = Kind.UNDO)
        } else {
            Status(kept = true, savedAt = file.lastModified().takeIf { it > 0 }?.let(Instant::ofEpochMilli), kind = kind())
        }
    } catch (_: Exception) {
        Status(kept = true, savedAt = null, kind = Kind.UNSURE)
    }

    /** What the note says the kept copy is; no note (as from versions before the note) means an undo. */
    private fun kind(): Kind = try {
        if (!note.exists()) {
            Kind.UNDO
        } else {
            when (note.readText(Charsets.UTF_8)) {
                NOTE_NOT_RESTORED -> Kind.NOT_RESTORED
                NOTE_PUT_BACK -> Kind.PUT_BACK
                else -> Kind.UNSURE
            }
        }
    } catch (_: Exception) {
        Kind.UNSURE
    }

    /**
     * Removes the copy (and any leftover temporary file). Having none is fine.
     *
     * @throws IOException if the copy is still there afterwards.
     */
    open suspend fun delete(): Unit = withContext(io) {
        try {
            temp.delete()
            if (!file.delete() && file.exists()) throw IOException("Couldn't remove the safety copy")
            // With no copy a note means nothing; one that stays is harmless and is
            // rewritten by the next save.
            note.delete()
            noteTemp.delete()
        } finally {
            _changes.update { it + 1 }
        }
    }

    companion object {
        /** The copy's file name inside its folder. */
        const val FILE_NAME = "before-restore.json"

        /** The folder inside the app's `filesDir` that holds it. */
        const val DIR_NAME = "backup"

        /** Added to the folder's name for the note beside it (`filesDir/backup-copy-note`). */
        const val NOTE_SUFFIX = "-copy-note"

        private const val NOTE_RESTORING = "restoring"
        private const val NOTE_UNDOING = "undoing"
        private const val NOTE_NOT_RESTORED = "not-restored"
        private const val NOTE_PUT_BACK = "put-back"
    }
}

/**
 * [forgetIfNothingToUndo], taking the copy's lock first. What the app runs as the process
 * starts and when the activity is made ([io.github.valnrys.teambayes.AppContainer]).
 */
suspend fun SafetyCopy.forgetLeftover(backup: BackupRepository, now: Instant): Boolean =
    lock.withLock { forgetIfNothingToUndo(backup, now) }

/**
 * The leftover check. Deletes a kept copy that holds exactly what's on the phone now, so the
 * app never offers to "undo" a restore that changed nothing: Android closed the app after
 * the copy was written but before the restore replaced anything (the replace is one
 * transaction, so it either happened or it didn't), or an undo committed but its copy
 * couldn't be removed.
 *
 * Otherwise, if the note says a restore or undo was under way and wrote down a
 * fingerprint ([SafetyCopy.Interrupted]), it works out where that got to, and when it can
 * prove it, clears the note so the copy is an undo again:
 * - **An undo, and the phone's data still has the fingerprint taken just before it.** Almost
 *   always the undo never committed (had it committed, the phone would hold the copy's
 *   data, which differs, as the first check showed) and nothing has changed since, so the
 *   copy is still the way back. A game finished meanwhile changes the fingerprint, and then
 *   nothing is inferred. A restore can't bring the phone back to that data, since a kept
 *   copy blocks it. Hand edits can: after a committed undo whose copy couldn't be removed,
 *   someone could rename, add and delete until the phone holds exactly the restored data
 *   again. Then the offered undo puts back the copy's data, re-adding what those edits
 *   removed: a surprise, never a lost game.
 * - **A restore, and the phone's data has the fingerprint of the data being restored.**
 *   Almost always the restore committed (before it the phone held the copy's data, which
 *   differs) and nothing has changed since, so the copy is what was there before it: an
 *   undo. The same rare exception: if the restore didn't commit and its copy couldn't be
 *   removed, hand edits could turn the phone's data into exactly the file's. The offered
 *   undo then puts back the data from before those edits, which is what the copy holds:
 *   again a surprise, never a lost game.
 *
 * Anything else stays as the note says ([SafetyCopy.Kind.UNSURE] for an unfinished one):
 * remove only. An old note with no fingerprint is never resolved.
 *
 * The caller must hold [SafetyCopy.lock] ([forgetLeftover] takes it). It reads and
 * fingerprints the whole database, so it runs only at the points where a leftover can have
 * appeared: it's started as the process starts and each time the activity is made fresh
 * (usually how an interrupted restore or undo shows up, after the process died; nothing
 * waits for it), on every visit to the Backup page, and at once when an undo or a failed
 * restore can't remove its copy. A note that couldn't be cleared in a running app
 * ([SafetyCopy.markUndo] failing) is worked out at the next page visit. Until then the
 * copy reads as remove only, which can cost an undo, never a game. Never throws, apart
 * from cancellation.
 *
 * @return true if a copy was deleted.
 */
suspend fun SafetyCopy.forgetIfNothingToUndo(backup: BackupRepository, now: Instant): Boolean {
    return try {
        val text = read() ?: return false
        val copy = BackupCodec.decode(text, now) as? DecodeResult.Ok ?: return false
        val phone = backup.snapshot()
        if (sameData(copy.snapshot, phone)) {
            delete()
            return true
        }
        val under = interrupted() ?: return false
        if (BackupCodec.fingerprint(phone) == under.fingerprint) markUndo()
        false
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false // Leave it, as the note says.
    }
}

/** True if [a] and [b] hold the same players and games, whatever order they're listed in. */
internal fun sameData(a: Snapshot, b: Snapshot): Boolean {
    fun Snapshot.games() = games.map { it.copy(teamA = it.teamA.sortedBy { p -> p.playerId }, teamB = it.teamB.sortedBy { p -> p.playerId }) }.toSet()
    return a.players.toSet() == b.players.toSet() && a.games() == b.games()
}
