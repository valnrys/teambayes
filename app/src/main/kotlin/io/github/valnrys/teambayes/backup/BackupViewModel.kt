package io.github.valnrys.teambayes.backup

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.valnrys.teambayes.AppContainer
import io.github.valnrys.teambayes.BuildConfig
import io.github.valnrys.teambayes.data.BackupRepository
import io.github.valnrys.teambayes.data.GameRepository
import io.github.valnrys.teambayes.data.PendingGameBlocksRestoreException
import io.github.valnrys.teambayes.data.PhoneClock
import io.github.valnrys.teambayes.data.Snapshot
import io.github.valnrys.teambayes.data.backup.BackupCodec
import io.github.valnrys.teambayes.data.backup.BackupProblem
import io.github.valnrys.teambayes.data.backup.BackupSummary
import io.github.valnrys.teambayes.data.backup.DecodeResult
import io.github.valnrys.teambayes.data.backup.ExportResult
import io.github.valnrys.teambayes.data.keepWatching
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** What the Backup page is busy with, for its progress line. */
enum class BackupWork {
    /** Writing a backup file. */
    SAVING,

    /** Reading and checking a picked file (a backup, or the safety copy for an undo). */
    READING,

    /** Keeping a copy of the phone's data, then replacing it with the backup's. */
    RESTORING,

    /** Putting back the safety copy. */
    UNDOING,
}

/** How the last thing the organiser asked for ended, shown as a line on the page. */
sealed interface BackupOutcome {
    /** A backup file was written. */
    data class Saved(val players: Int, val games: Int) : BackupOutcome

    /**
     * Writing the backup file failed. Nothing on the phone changes when saving, whatever
     * happens. The half-written file was deleted, or nothing had been written.
     */
    data object SaveFailed : BackupOutcome

    /** As [SaveFailed], but the file couldn't be deleted afterwards, so part of a backup may be left in it. */
    data object SaveFailedFileLeft : BackupOutcome

    /**
     * The phone's data would make a file that can't be restored, for this reason. This is
     * found before the file picker opens, so no file is made. Only if Android closed the
     * app while the picker was open is it found after: then the picked file is deleted,
     * and [fileLeft] says that failed, so an empty file may be left.
     */
    data class CantBackUp(val problem: BackupProblem, val fileLeft: Boolean = false) : BackupOutcome

    /** The picked file couldn't be opened or read at all (the file picker's app refused, or it's gone). */
    data object ReadFailed : BackupOutcome

    /** The phone has no system file picker to open (some locked-down phones). */
    data object NoFilePicker : BackupOutcome

    /** A backup replaced everything on the phone. */
    data class Restored(val players: Int, val games: Int) : BackupOutcome

    /** The phone's data couldn't be read or replaced; it is as it was. */
    data object RestoreFailed : BackupOutcome

    /** The copy of the phone's data couldn't be written, so the restore didn't go ahead. */
    data object SafetyCopyFailed : BackupOutcome

    /** An unfinished game on Match day stops a restore (or an undo); nothing changed. */
    data object PendingGame : BackupOutcome

    /** The safety copy was put back. */
    data class Undone(val players: Int, val games: Int) : BackupOutcome

    /** Putting the safety copy back failed; the restored data is still on the phone. */
    data object UndoFailed : BackupOutcome

    /** The safety copy has gone or can't be read, so there's nothing to put back. */
    data object UndoCopyUnreadable : BackupOutcome

    /**
     * A restore was asked for while an earlier one can still be undone. Its safety copy is
     * the only copy of what was here before it, so the organiser decides about that first.
     */
    data object UndoFirst : BackupOutcome
}

/**
 * "Replace everything on this phone?": a valid backup was picked and waits for a yes.
 *
 * @property phonePlayers how many players are on the phone now (0 on a fresh install,
 *   when nothing is replaced and no safety copy is kept).
 * @property noCopy set when what's on the phone can't be written as a backup, so no safety
 *   copy can be kept and the restore can't be undone: the reason. The question then asks
 *   "Replace anyway?", and a yes restores with no copy and no undo offer.
 */
data class RestoreQuestion(
    val summary: BackupSummary,
    val phonePlayers: Int,
    val phoneGames: Int,
    val noCopy: BackupProblem? = null,
) {
    /** True when the phone has data that the restore would replace. */
    val replacesData: Boolean get() = phonePlayers > 0
}

/** "Undo the restore?": the safety copy was read and holds this much. */
data class UndoQuestion(val players: Int, val games: Int, val savedAt: Instant?)

/**
 * Everything the Backup page draws.
 *
 * @property work what it's doing, or `null` when idle. While set, every button is off.
 * @property restoreQuestion a checked backup waiting to be confirmed, or `null`.
 * @property refusal why the picked file can't be restored (the "Can't restore this file"
 *   dialog), or `null`.
 * @property undoQuestion the "Undo the restore?" dialog, or `null`.
 * @property outcome how the last request ended, or `null`.
 * @property undoSince when the safety copy was kept, while there is one: the page offers
 *   "Undo restore". `null` when there's nothing to undo.
 * @property pendingGame true while a game is unfinished on Match day, which blocks restore.
 * @property savePickerName set when a checked backup is ready to save: the page opens the
 *   "save a file" picker with this suggested name, then calls
 *   [BackupViewModel.savePickerOpened]. `null` the rest of the time.
 */
data class BackupUiState(
    val work: BackupWork? = null,
    val restoreQuestion: RestoreQuestion? = null,
    val refusal: BackupProblem? = null,
    val undoQuestion: UndoQuestion? = null,
    val outcome: BackupOutcome? = null,
    val undoSince: Instant? = null,
    val pendingGame: Boolean = false,
    val savePickerName: String? = null,
) {
    /** True while something is running. */
    val busy: Boolean get() = work != null
}

/** Everything the Backup page can ask for. [BackupViewModel] does the work; tests pass a fake. */
interface BackupActions {
    /**
     * A Back up or Restore button was tapped. Returns true if the file picker should open;
     * false while busy or while a picker is already open (a double tap).
     */
    fun beginPick(): Boolean

    /** The page is showing again (the picker closed, one way or another). */
    fun pickerClosed()

    /** The file picker couldn't be opened at all. */
    fun pickerUnavailable()

    /** The "save a file" picker returned [document], or `null` if it was cancelled. */
    fun backUpTo(document: String?)

    /** The "open a file" picker returned [document], or `null` if it was cancelled. */
    fun restoreFrom(document: String?)

    fun confirmRestore()
    fun cancelRestore()
    fun dismissRefusal()

    /** "Undo restore" was tapped: read the safety copy and ask. */
    fun askUndo()
    fun confirmUndo()
    fun cancelUndo()

    /** "Keep restored data": forget the safety copy, and with it the offer to undo. */
    fun keepRestored()

    /**
     * The page was left (back, another tab, or the Players tab tapped again): forget the
     * last outcome, so it isn't shown the next time, and drop a backup being got ready for
     * the save picker, so the picker never opens later without a fresh tap.
     */
    fun pageClosed()
}

/**
 * Backs up to a file, and restores from one, replacing everything on the phone.
 *
 * **Nothing changes unless everything worked.** A file is read and checked completely
 * before anything is asked. Restoring first writes a copy of the phone's data (the
 * [SafetyCopy]); if that fails, nothing is replaced. The replace itself is one database
 * transaction. Every failure is said in plain words, with what was (or wasn't) changed.
 *
 * **Never restores without a fresh yes.** The checked backup waiting for confirmation
 * lives only here, in memory. It survives rotation (this ViewModel belongs to the
 * activity) but not Android closing the app: then the page comes back without the
 * question, and the organiser picks the file again.
 *
 * **One thing at a time.** While [BackupUiState.work] is set every request is ignored,
 * so a double tap can't start two restores. Everything that touches the safety copy also
 * takes [copyLock], so "Keep restored data" can't race an undo or a restore.
 *
 * **An earlier restore's copy is never lost.** While one is kept, a restore is refused
 * ([BackupOutcome.UndoFirst]) until the organiser undoes it or keeps the restored data. A
 * failed restore deletes only the copy it made itself; an undo deletes the copy only after
 * its replace has committed.
 *
 * File contents and player names are never logged.
 *
 * @param clock now, for "is this dated in the future?", the file's export time and its suggested name.
 * @param zone the phone's time zone now (passed to the encoder and used for the file's date).
 * @param exportedBy written into each backup, such as "TeamBayes 0.2.0".
 * @param io where file and encoding work runs; tests pass their own dispatcher.
 */
class BackupViewModel(
    private val backup: BackupRepository,
    private val games: GameRepository,
    private val safety: SafetyCopy,
    private val documents: BackupDocuments,
    private val clock: () -> Instant,
    private val zone: () -> ZoneId,
    private val exportedBy: String = "TeamBayes ${BuildConfig.VERSION_NAME}",
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel(), BackupActions {

    private val _state = MutableStateFlow(BackupUiState())
    val state: StateFlow<BackupUiState> = _state.asStateFlow()

    /** The checked backup behind [BackupUiState.restoreQuestion]. */
    private var toRestore: Snapshot? = null

    /** True when the question on screen said no copy can be kept, so a yes means "replace anyway". */
    private var yesMeansWithoutCopy = false

    /** The checked safety copy behind [BackupUiState.undoQuestion]. */
    private var toPutBack: Snapshot? = null

    /** True from a Back up or Restore tap until the page shows again. */
    private var picking = false

    /** The checked backup waiting for the save picker's answer, made by [prepareBackUp]. */
    private var prepared: ExportResult.Ready? = null

    /** [prepareBackUp]'s work while it runs; cancelled if the page is left. */
    private var preparing: Job? = null

    /** Held by everything that reads, writes or deletes the safety copy. */
    private val copyLock = Mutex()

    init {
        viewModelScope.launch {
            copyLock.withLock { forgetCopyIfNothingToUndo() }
            refreshUndo()
        }
        viewModelScope.launch {
            // A read failure here only hides the note; the repository refuses anyway.
            games.pendingGame.keepWatching { _, _ -> }.collect { pending ->
                _state.update { it.copy(pendingGame = pending != null) }
            }
        }
    }

    /** The name the save picker suggests: `teambayes-backup-2027-01-01.json`. */
    fun suggestedFileName(): String =
        "teambayes-backup-${DateTimeFormatter.ISO_LOCAL_DATE.format(clock().atZone(zone()).toLocalDate())}.json"

    override fun beginPick(): Boolean {
        if (picking || _state.value.busy) return false
        picking = true
        return true
    }

    override fun pickerClosed() {
        picking = false
    }

    override fun pickerUnavailable() {
        picking = false
        prepared = null
        if (!_state.value.busy) finish(BackupOutcome.NoFilePicker)
    }

    /**
     * "Back up to a file" was tapped. Makes the backup and reads it back first; only if a
     * restore would accept it does the page open the save picker (through
     * [BackupUiState.savePickerName]), so a refusal never leaves a file behind. The bytes
     * checked here are the bytes [backUpTo] writes.
     */
    fun prepareBackUp() {
        if (picking || !start(BackupWork.SAVING)) return
        prepared = null
        preparing = viewModelScope.launch {
            val file = try {
                val snapshot = backup.snapshot()
                withContext(io) { BackupCodec.export(snapshot, clock(), zone(), exportedBy) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                finish(BackupOutcome.SaveFailed)
                return@launch
            }
            when (file) {
                is ExportResult.Refused -> finish(BackupOutcome.CantBackUp(file.problem))
                is ExportResult.Ready -> {
                    prepared = file
                    picking = true
                    _state.update { it.copy(work = null, savePickerName = suggestedFileName()) }
                }
            }
        }
    }

    /** The page has opened the save picker asked for by [BackupUiState.savePickerName]. */
    fun savePickerOpened() = _state.update { it.copy(savePickerName = null) }

    /**
     * The save picker answered. Writes the backup [prepareBackUp] checked; if Android closed
     * the app while the picker was open, that's gone, so it's made and checked again here
     * (and the picked file deleted if it's refused).
     *
     * If writing fails, the picked file (empty, or holding part of a backup) is deleted; if
     * even that fails, the message says part of a backup may be left in it.
     */
    override fun backUpTo(document: String?) {
        picking = false
        val ready = prepared
        prepared = null
        if (document == null || !start(BackupWork.SAVING)) return
        viewModelScope.launch {
            val outcome = try {
                val file = ready ?: withContext(io) { BackupCodec.export(backup.snapshot(), clock(), zone(), exportedBy) }
                withContext(io) {
                    when (file) {
                        is ExportResult.Ready -> try {
                            documents.write(document, file.bytes)
                            BackupOutcome.Saved(file.summary.players, file.summary.games)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: DocumentNotOpenedException) {
                            // Never opened, so never emptied: an older backup chosen to be
                            // saved over is still whole. Leave it.
                            BackupOutcome.SaveFailed
                        } catch (_: Exception) {
                            // Opened (which emptied it), then the write failed part-way.
                            if (deleteQuietly(document)) BackupOutcome.SaveFailed else BackupOutcome.SaveFailedFileLeft
                        }
                        is ExportResult.Refused -> BackupOutcome.CantBackUp(file.problem, fileLeft = !deleteQuietly(document))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The phone's data couldn't be read: nothing was written, so drop the empty file.
                if (withContext(io) { deleteQuietly(document) }) BackupOutcome.SaveFailed else BackupOutcome.SaveFailedFileLeft
            }
            _state.update { it.copy(work = null, outcome = outcome) }
        }
    }

    /** Deletes [document], returning whether it's gone. Never throws. */
    private fun deleteQuietly(document: String): Boolean = try {
        documents.delete(document)
    } catch (_: Exception) {
        false
    }

    override fun restoreFrom(document: String?) {
        picking = false
        if (document == null || !start(BackupWork.READING)) return
        viewModelScope.launch {
            if (copyKeptNow()) {
                finish(BackupOutcome.UndoFirst)
                return@launch
            }
            val decoded = try {
                withContext(io) {
                    val bytes = documents.read(document)
                    if (bytes == null) DecodeResult.Invalid(BackupProblem.TooBig) else BackupCodec.decodeBytes(bytes, clock())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // SecurityException, FileNotFoundException, IOException: the picker's app said no.
                finish(BackupOutcome.ReadFailed)
                return@launch
            }
            when (decoded) {
                is DecodeResult.Invalid -> _state.update { it.copy(work = null, refusal = decoded.problem) }
                is DecodeResult.Ok -> {
                    val onPhone = try {
                        backup.snapshot()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        finish(BackupOutcome.RestoreFailed)
                        return@launch
                    }
                    val noCopy = if (onPhone.players.isEmpty()) {
                        null
                    } else {
                        (withContext(io) { exportNow(onPhone) } as? ExportResult.Refused)?.problem
                    }
                    toRestore = decoded.snapshot
                    yesMeansWithoutCopy = noCopy != null
                    _state.update {
                        it.copy(
                            work = null,
                            restoreQuestion = RestoreQuestion(decoded.summary, onPhone.players.size, onPhone.games.size, noCopy),
                        )
                    }
                }
            }
        }
    }

    override fun confirmRestore() {
        val snapshot = toRestore ?: return
        if (!start(BackupWork.RESTORING)) return
        val withoutCopy = yesMeansWithoutCopy
        val question = _state.value.restoreQuestion
        toRestore = null
        yesMeansWithoutCopy = false
        _state.update { it.copy(restoreQuestion = null) }
        viewModelScope.launch {
            val outcome = copyLock.withLock {
                try {
                    // Checked again here, not only when the button was drawn: an earlier
                    // restore's copy is the only copy of what was here before it.
                    if (copyKeptNow()) return@withLock BackupOutcome.UndoFirst
                    if (pendingGameNow()) throw PendingGameBlocksRestoreException()
                    val current = backup.snapshot()
                    val madeCopy = try {
                        keepSafetyCopy(current, withoutCopy)
                    } catch (e: CopyNotPossibleException) {
                        // The phone's data changed since the question, and now can't be
                        // copied: ask again, plainly, rather than restore without a yes to that.
                        val asked = question ?: return@withLock BackupOutcome.SafetyCopyFailed
                        toRestore = snapshot
                        yesMeansWithoutCopy = true
                        _state.update {
                            it.copy(restoreQuestion = asked.copy(phonePlayers = current.players.size, phoneGames = current.games.size, noCopy = e.problem))
                        }
                        return@withLock null
                    }
                    try {
                        backup.replaceAll(snapshot)
                    } catch (e: CancellationException) {
                        throw e // The app is closing; the transaction decides. Keep the copy either way.
                    } catch (e: Exception) {
                        // The phone still holds what this call's copy holds: nothing to undo.
                        // Only a copy made just now is removed; an older one can't exist here.
                        if (madeCopy) runCatching { safety.delete() }
                        throw e
                    }
                    BackupOutcome.Restored(snapshot.players.size, snapshot.games.size)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: PendingGameBlocksRestoreException) {
                    BackupOutcome.PendingGame
                } catch (_: SafetyCopyException) {
                    BackupOutcome.SafetyCopyFailed
                } catch (_: Exception) {
                    BackupOutcome.RestoreFailed
                }
            }
            refreshUndo()
            if (outcome == null) _state.update { it.copy(work = null) } else finish(outcome)
        }
    }

    override fun cancelRestore() {
        toRestore = null
        yesMeansWithoutCopy = false
        _state.update { it.copy(restoreQuestion = null) }
    }

    override fun dismissRefusal() = _state.update { it.copy(refusal = null) }

    override fun askUndo() {
        if (_state.value.undoSince == null || !start(BackupWork.READING)) return
        viewModelScope.launch {
            val decoded = copyLock.withLock {
                try {
                    withContext(io) {
                        val text = safety.read()
                        if (text == null) null else BackupCodec.decode(text, clock())
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
            if (decoded !is DecodeResult.Ok) {
                refreshUndo()
                finish(BackupOutcome.UndoCopyUnreadable)
                return@launch
            }
            toPutBack = decoded.snapshot
            val savedAt = withContext(io) { safety.savedAt() }
            _state.update {
                it.copy(work = null, undoQuestion = UndoQuestion(decoded.summary.players, decoded.summary.games, savedAt))
            }
        }
    }

    override fun confirmUndo() {
        val snapshot = toPutBack ?: return
        if (!start(BackupWork.UNDOING)) return
        toPutBack = null
        _state.update { it.copy(undoQuestion = null) }
        viewModelScope.launch {
            val outcome = copyLock.withLock {
                try {
                    if (pendingGameNow()) throw PendingGameBlocksRestoreException()
                    // The copy is deleted only once this has committed; if it throws, the
                    // copy and the offer stay.
                    backup.replaceAll(snapshot)
                    // Done with it. If this fails the offer stays: the phone now equals the
                    // copy, which is forgotten the next time the page starts.
                    runCatching { safety.delete() }
                    BackupOutcome.Undone(snapshot.players.size, snapshot.games.size)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: PendingGameBlocksRestoreException) {
                    BackupOutcome.PendingGame
                } catch (_: Exception) {
                    BackupOutcome.UndoFailed
                }
            }
            refreshUndo()
            finish(outcome)
        }
    }

    override fun cancelUndo() {
        toPutBack = null
        _state.update { it.copy(undoQuestion = null) }
    }

    override fun keepRestored() {
        if (_state.value.busy || _state.value.undoSince == null) return
        // The offer goes at once, so a quick "Undo restore" after this tap does nothing.
        _state.update { it.copy(undoSince = null, undoQuestion = null) }
        toPutBack = null
        viewModelScope.launch {
            copyLock.withLock {
                try {
                    safety.delete()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Still there: refreshUndo offers it again, which is the truth.
                }
            }
            refreshUndo()
        }
    }

    override fun pageClosed() {
        picking = false
        prepared = null
        val wasPreparing = preparing?.isActive == true
        preparing?.cancel()
        preparing = null
        _state.update {
            it.copy(
                outcome = null,
                savePickerName = null,
                work = if (wasPreparing) null else it.work,
            )
        }
    }

    /** Marks [work] as started, or returns false if something is already running. */
    private fun start(work: BackupWork): Boolean {
        var started = false
        _state.update {
            if (it.busy) {
                it
            } else {
                started = true
                it.copy(work = work, outcome = null)
            }
        }
        return started
    }

    private fun finish(outcome: BackupOutcome) = _state.update { it.copy(work = null, outcome = outcome) }

    private suspend fun refreshUndo() {
        val since = try {
            withContext(io) { safety.savedAt() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        _state.update { it.copy(undoSince = since) }
    }

    /** True if a safety copy is kept (or if that can't be told, which is treated the same). */
    private suspend fun copyKeptNow(): Boolean = try {
        withContext(io) { safety.exists() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        true
    }

    /**
     * Deletes a kept copy that holds exactly what's on the phone now. That happens when
     * Android closed the app after the copy was written but before the restore replaced
     * anything (the replace is one transaction, so it either happened or it didn't), or
     * after an undo whose own delete failed. Offering to "undo" a restore that changed
     * nothing would be untrue. A copy that can't be read is left for the organiser.
     */
    private suspend fun forgetCopyIfNothingToUndo() {
        try {
            val text = withContext(io) { safety.read() } ?: return
            val copy = withContext(io) { BackupCodec.decode(text, clock()) }
            if (copy is DecodeResult.Ok && sameData(copy.snapshot, backup.snapshot())) safety.delete()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Leave it: the offer stays, and undoing puts back what's already here.
        }
    }

    /** A read failure counts as "no": [BackupRepository.replaceAll] checks again anyway. */
    private suspend fun pendingGameNow(): Boolean = try {
        games.pendingGame.first() != null
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    /**
     * Writes [current] as the safety copy, checking first that it reads back as a valid
     * backup (otherwise the undo would fail when it's needed). A phone with no players has
     * nothing to keep. Returns true if this call wrote a copy. Called only when no copy is
     * kept ([SafetyCopy.save] refuses to replace one anyway).
     *
     * If the data can't be written as a backup at all (a row no backup can hold), that's
     * not a passing failure that trying again would fix: with [withoutCopy] (the organiser
     * said "Replace anyway") the restore goes ahead with no copy, and otherwise
     * [CopyNotPossibleException] asks them.
     *
     * @throws SafetyCopyException if the copy couldn't be written; the restore must stop.
     */
    private suspend fun keepSafetyCopy(current: Snapshot, withoutCopy: Boolean): Boolean {
        if (current.players.isEmpty()) return false
        val copy = try {
            withContext(io) { exportNow(current) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw SafetyCopyException(e)
        }
        when (copy) {
            is ExportResult.Refused -> if (withoutCopy) return false else throw CopyNotPossibleException(copy.problem)
            is ExportResult.Ready -> try {
                safety.save(copy.bytes.toString(Charsets.UTF_8))
                return true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw SafetyCopyException(e)
            }
        }
    }

    private fun exportNow(snapshot: Snapshot): ExportResult = BackupCodec.export(snapshot, clock(), zone(), exportedBy)

    /** The safety copy couldn't be written. */
    private class SafetyCopyException(cause: Throwable) : Exception(cause)

    /** What's on the phone can't be written as a backup, for [problem]; ask before restoring without a copy. */
    private class CopyNotPossibleException(val problem: BackupProblem) : Exception()

    companion object {
        /** True if [a] and [b] hold the same players and games, whatever order they're listed in. */
        private fun sameData(a: Snapshot, b: Snapshot): Boolean {
            fun Snapshot.games() = games.map { it.copy(teamA = it.teamA.sortedBy { p -> p.playerId }, teamB = it.teamB.sortedBy { p -> p.playerId }) }.toSet()
            return a.players.toSet() == b.players.toSet() && a.games() == b.games()
        }

        /** Builds the ViewModel from the app's [AppContainer]; [context] gives the file access and the app's folder. */
        fun factory(container: AppContainer, context: Context): ViewModelProvider.Factory {
            val app = context.applicationContext
            return viewModelFactory {
                initializer {
                    BackupViewModel(
                        backup = container.backupRepository,
                        games = container.gameRepository,
                        safety = SafetyCopy(File(app.filesDir, SafetyCopy.DIR_NAME)),
                        documents = ContentResolverDocuments(app.contentResolver),
                        clock = PhoneClock::instant,
                        zone = { PhoneClock.zone },
                    )
                }
            }
        }
    }
}
