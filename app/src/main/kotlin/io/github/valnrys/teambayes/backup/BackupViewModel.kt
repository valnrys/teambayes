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
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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

    /** Letting go of the safety copy ("Keep restored data"). */
    KEEPING,

    /** Removing a copy that isn't an undo ("Remove the copy"). */
    REMOVING,
}

/** How the last thing the organiser asked for ended, shown as a line on the page. */
sealed interface BackupOutcome {
    /**
     * A backup file was written. [unfinishedLeftOut] is true when a game was unfinished on
     * Match day at that moment: a backup file holds only finished games, so the line says
     * that game isn't in it.
     */
    data class Saved(val players: Int, val games: Int, val unfinishedLeftOut: Boolean = false) : BackupOutcome

    /**
     * Writing the backup file failed. Nothing on the phone changes when saving, whatever
     * happens. The half-written file was deleted, or nothing had been written.
     */
    data object SaveFailed : BackupOutcome

    /** As [SaveFailed], but the file couldn't be deleted afterwards, so part of a backup may be left in it. */
    data object SaveFailedFileLeft : BackupOutcome

    /**
     * The picked file was never written: it couldn't be opened, or the phone's data couldn't
     * be read first. The picker may have made an empty file there; an older backup chosen to
     * be saved over is untouched. Nothing is deleted, since this app can't tell which.
     */
    data object SaveNotOpened : BackupOutcome

    /**
     * The phone's data would make a file that can't be restored, for this reason. This is
     * found before the file picker opens, so no file is made. Only if Android closed the
     * app while the picker was open is it found after: then [fileLeft] is true, because the
     * picker may have made an empty file, which is left alone (it might be an older backup
     * chosen to be saved over, which was never touched).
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

    /**
     * As [RestoreFailed], but the safety copy this restore made couldn't be removed after.
     * It holds what's on the phone, as the restore didn't happen; the page offers to remove
     * it ([SafetyCopy.Kind.NOT_RESTORED]) rather than to "undo" a restore.
     */
    data object RestoreFailedCopyLeft : BackupOutcome

    /** "Keep restored data" (or "Remove the copy") couldn't remove the kept copy; it and the offer stay. */
    data object KeepFailed : BackupOutcome

    /** The copy of the phone's data couldn't be written, so the restore didn't go ahead. */
    data object SafetyCopyFailed : BackupOutcome

    /** An unfinished game on Match day stops a restore (or an undo); nothing changed. */
    data object PendingGame : BackupOutcome

    /** The safety copy was put back. */
    data class Undone(val players: Int, val games: Int) : BackupOutcome

    /**
     * As [Undone], but the copy couldn't be removed afterwards. The page offers only to
     * remove it ([SafetyCopy.Kind.PUT_BACK]), never to put it back again.
     */
    data class UndoneCopyLeft(val players: Int, val games: Int) : BackupOutcome

    /** Putting the safety copy back failed; the restored data is still on the phone. */
    data object UndoFailed : BackupOutcome

    /** The safety copy has gone or can't be read, so there's nothing to put back. */
    data object UndoCopyUnreadable : BackupOutcome

    /**
     * A restore was asked for while an earlier one can still be undone. Its safety copy is
     * the only copy of what was here before it, so the organiser decides about that first.
     */
    data object UndoFirst : BackupOutcome

    /** As [UndoFirst], for a kept copy that can only be removed, not put back. */
    data object RemoveCopyFirst : BackupOutcome
}

/**
 * "Replace everything on this phone?": a valid backup was picked and waits for a yes.
 *
 * @property phonePlayers how many players are on the phone now (0 on a fresh install,
 *   when nothing is replaced and no safety copy is kept).
 * @property noCopy set when what's on the phone can't be written as a backup, so no safety
 *   copy can be kept and the restore can't be undone: the reason. The question then asks
 *   "Replace anyway?", and a yes restores with no copy and no undo offer.
 * @property askedAt this phone's clock when the question was asked, so the wording never
 *   claims a date in the future was "saved on" (`null`: not known, plain wording).
 */
data class RestoreQuestion(
    val summary: BackupSummary,
    val phonePlayers: Int,
    val phoneGames: Int,
    val noCopy: BackupProblem? = null,
    val askedAt: Instant? = null,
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
 * @property copyKept true while a safety copy is kept: the page offers to deal with it
 *   ("Undo restore" and "Keep restored data" for an undo, "Remove the copy" for any other
 *   [copyKind]), and Restore is off. Comes from the same check that blocks a
 *   restore ([SafetyCopy.status]), made under the copy's lock, so the two always agree.
 * @property undoSince when that copy was written, if that can be told; `null` otherwise
 *   (and always `null` when no copy is kept). The offer is worded without a date then.
 * @property copyKind what the kept copy is for, from [SafetyCopy.status] (so it survives
 *   Android closing the app). Only [SafetyCopy.Kind.UNDO] is offered as "Undo restore";
 *   any other copy is offered only for removing, worded for what it is.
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
    val copyKept: Boolean = false,
    val undoSince: Instant? = null,
    val copyKind: SafetyCopy.Kind = SafetyCopy.Kind.UNDO,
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
     * The page was left (back, another tab, or the Players tab tapped again), not just
     * rotated: forget the last outcome, so it isn't shown the next time; stop a backup being
     * got ready for the save picker (so the picker never opens later without a fresh tap)
     * and a file or the safety copy being read; and drop any open question or refusal, so
     * nothing is asked or acted on later from what was true before.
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
 * takes the copy's one lock ([SafetyCopy.lock]), so "Keep restored data" can't race an
 * undo or a restore, even from another screen's ViewModel.
 *
 * **The safety copy's states and rules.** The copy is either *absent* or *kept* (on disk,
 * perhaps with no readable time). A kept copy is also of a kind, kept on disk beside it
 * ([SafetyCopy.Kind]): an undo, or one that may only be removed (its restore failed, its
 * undo is done, or this app can't tell). Only an undo is ever put back. It goes absent to kept only by a confirmed restore on a
 * phone with data, and kept to absent only by:
 * 1. "Keep restored data";
 * 2. an undo, after its replace has committed;
 * 3. the restore call that wrote it, when its own replace then fails;
 * 4. [forgetIfNothingToUndo], when it holds exactly what's on the phone (the restore never
 *    happened): as the process starts, when the activity is made, and on every visit to
 *    the page ([pageOpened]).
 *
 * And always:
 * - A kept copy is never replaced ([SafetyCopy.save] refuses) and blocks every restore
 *   until the organiser decides ([BackupOutcome.UndoFirst] for an undo,
 *   [BackupOutcome.RemoveCopyFirst] for a copy that can only be removed).
 * - The page's offer ([BackupUiState.copyKept]) shows exactly when a copy is kept: every
 *   operation on the copy runs inside [withCopy], which holds the one process-wide lock
 *   ([SafetyCopy.lock]) and publishes [SafetyCopy.status] before letting go.
 * - No decision is taken on a read of the copy made outside that lock.
 * - While an operation on the copy runs, [BackupUiState.work] is set, so this ViewModel
 *   starts no other (the page's buttons are off too). `work` is cleared only by the job
 *   that set it, or by leaving the page when that job is one leaving stopped.
 * - Nothing inside a [withCopy] block touches the page's state. The block returns what
 *   happened; [withCopy] publishes the copy's status and lets go of the lock; then one
 *   update clears `work` together with the outcome or question ([end]). So an outcome
 *   never shows beside a stale offer, and a question never shows while still busy.
 * - A restore or undo said yes to runs to the end from the moment it starts changing
 *   anything (writing the copy, or for an undo its note); before that, cancelling it
 *   changes nothing. If it finishes after the page was left, a question it re-asks is
 *   dropped, not shown on the next visit.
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

    /** The running work that leaving the page stops (a backup being got ready, a file or the copy being read). */
    private var stoppable: Job? = null

    /** The job that set [BackupUiState.work]: leaving the page clears `work` only if it stopped that job. */
    private var workJob: Job? = null

    /**
     * Counts visits to the page: one more each time it's left. A restore or undo runs to
     * the end whatever happens, so if it finishes on a later visit its re-asked question
     * (about what was true then) is dropped rather than popping up.
     */
    private var visit = 0

    /** True from [pageOpened] until [pageClosed]; rotation calls neither. */
    private var pageOpen = false

    init {
        // Shows from the start whether a copy is kept, and again whenever anything else in
        // the app writes or deletes it (the app's own check for a leftover, say).
        viewModelScope.launch { safety.changes.collect { withCopy { } } }
        viewModelScope.launch {
            // A read failure here only hides the note; the repository refuses anyway.
            games.pendingGame.keepWatching { _, _ -> }.collect { pending ->
                _state.update { it.copy(pendingGame = pending != null) }
            }
        }
    }

    /**
     * The page was entered (not rotated back to). Forgets a safety copy that holds exactly
     * what's on the phone (see [forgetIfNothingToUndo]), under the copy's lock. This
     * ViewModel lives as long as the activity, so this runs on every visit, not only once.
     */
    fun pageOpened() {
        if (pageOpen) return
        pageOpen = true
        viewModelScope.launch { withCopy { withContext(io) { safety.forgetIfNothingToUndo(backup, clock()) } } }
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
        if (picking) return
        launchWork(BackupWork.SAVING, stoppable = true) {
            prepared = null
            val file = try {
                val snapshot = backup.snapshot()
                withContext(io) { BackupCodec.export(snapshot, clock(), zone(), exportedBy) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                finish(BackupOutcome.SaveFailed)
                return@launchWork
            }
            when (file) {
                is ExportResult.Refused -> finish(BackupOutcome.CantBackUp(file.problem))
                is ExportResult.Ready -> {
                    prepared = file
                    picking = true
                    done { it.copy(savePickerName = suggestedFileName()) }
                }
            }
        }
    }

    /** The page has opened the save picker asked for by [BackupUiState.savePickerName]. */
    fun savePickerOpened() = _state.update { it.copy(savePickerName = null) }

    /**
     * The save picker answered. Writes the backup [prepareBackUp] checked; if Android closed
     * the app while the picker was open, that's gone, so it's made and checked again here.
     *
     * A picked file is deleted only if this app opened it (which emptied it) and then the
     * write failed; if even that fails, the message says part of a backup may be left in
     * it. A file never opened, because it couldn't be or because the check found a problem
     * first, is never deleted or blamed: it might be an older backup chosen to be saved over.
     */
    override fun backUpTo(document: String?) {
        picking = false
        val ready = prepared
        prepared = null
        if (document == null) return
        launchWork(BackupWork.SAVING, stoppable = false) {
            val file = ready ?: try {
                withContext(io) { BackupCodec.export(backup.snapshot(), clock(), zone(), exportedBy) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The phone's data couldn't be read. The picked file was never opened.
                null
            }
            val outcome = if (file == null) {
                BackupOutcome.SaveNotOpened
            } else {
                withContext(io) {
                    when (file) {
                        is ExportResult.Ready -> try {
                            documents.write(document, file.bytes)
                            // Read after the write, from storage, on this io thread. Backing up takes
                            // no copy lock and touches no page state, so this only fills the outcome.
                            BackupOutcome.Saved(file.summary.players, file.summary.games, unfinishedLeftOut = pendingGameNow())
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: DocumentNotOpenedException) {
                            // Never opened, so never emptied: an older backup chosen to be
                            // saved over is still whole. Leave it.
                            BackupOutcome.SaveNotOpened
                        } catch (_: Exception) {
                            // Opened (which emptied it), then the write failed part-way.
                            if (deleteQuietly(document)) BackupOutcome.SaveFailed else BackupOutcome.SaveFailedFileLeft
                        }
                        // Found only now (the check ran again after Android closed the app).
                        // The picked file was never opened: leave it, whatever it is.
                        is ExportResult.Refused -> BackupOutcome.CantBackUp(file.problem, fileLeft = true)
                    }
                }
            }
            finish(outcome)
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
        if (document == null) return
        launchWork(BackupWork.READING, stoppable = true) {
            // Decided under the lock, whose status is on screen before the outcome is.
            withCopy { blockedBy() }?.let {
                finish(it)
                return@launchWork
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
                return@launchWork
            }
            when (decoded) {
                is DecodeResult.Invalid -> done { it.copy(refusal = decoded.problem) }
                is DecodeResult.Ok -> {
                    val onPhone = try {
                        backup.snapshot()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        finish(BackupOutcome.RestoreFailed)
                        return@launchWork
                    }
                    val noCopy = if (onPhone.players.isEmpty()) {
                        null
                    } else {
                        try {
                            (withContext(io) { exportNow(onPhone) } as? ExportResult.Refused)?.problem
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // Export refuses bad values rather than throwing; if it throws
                            // anyway, say so rather than crash.
                            finish(BackupOutcome.RestoreFailed)
                            return@launchWork
                        }
                    }
                    val question = RestoreQuestion(decoded.summary, onPhone.players.size, onPhone.games.size, noCopy, askedAt = clock())
                    end(Step.AskRestore(question, decoded.snapshot, withoutCopy = noCopy != null), askedOnVisit = null)
                }
            }
        }
    }

    override fun confirmRestore() {
        val snapshot = toRestore ?: return
        if (_state.value.busy) return
        val withoutCopy = yesMeansWithoutCopy
        val question = _state.value.restoreQuestion
        val askedOnVisit = visit
        toRestore = null
        yesMeansWithoutCopy = false
        _state.update { it.copy(restoreQuestion = null) }
        launchWork(BackupWork.RESTORING, stoppable = false) {
            val step: Step = withCopy {
                try {
                    // Checked again here, not only when the button was drawn: an earlier
                    // restore's copy is the only copy of what was here before it.
                    blockedBy()?.let { return@withCopy Step.Finish(it) }
                    if (pendingGameNow()) throw PendingGameBlocksRestoreException()
                    val current = backup.snapshot()
                    // The question said what would be replaced. If that's no longer true
                    // (players added on another tab, say), ask again with the true numbers.
                    if (question != null && (current.players.size != question.phonePlayers || current.games.size != question.phoneGames)) {
                        val noCopy = if (current.players.isEmpty()) null else (withContext(io) { exportNow(current) } as? ExportResult.Refused)?.problem
                        val again = question.copy(phonePlayers = current.players.size, phoneGames = current.games.size, noCopy = noCopy, askedAt = clock())
                        return@withCopy Step.AskRestore(again, snapshot, withoutCopy = noCopy != null)
                    }
                    // From here the organiser's yes is carried out to the end, even if this
                    // ViewModel is cleared meanwhile (Back on the last screen finishes the
                    // activity): write the copy, replace, and on failure remove the copy this
                    // call made. Stopped half-way, it would leave a copy that equals the
                    // phone while the process lives, which a later game makes look like a
                    // real "before". The page's state then comes right from the lock and
                    // the copy's status, in whichever ViewModel asks next.
                    withContext(NonCancellable) {
                        val madeCopy = try {
                            keepSafetyCopy(current, withoutCopy, restoring = snapshot)
                        } catch (e: CopyNotPossibleException) {
                            // The phone's data changed since the question, and now can't be
                            // copied: ask again, plainly, rather than restore without a yes to that.
                            val asked = question ?: return@withContext Step.Finish(BackupOutcome.SafetyCopyFailed)
                            val again = asked.copy(phonePlayers = current.players.size, phoneGames = current.games.size, noCopy = e.problem, askedAt = clock())
                            return@withContext Step.AskRestore(again, snapshot, withoutCopy = true)
                        }
                        try {
                            backup.replaceAll(snapshot)
                            // Now, and only now, the copy is an undo.
                            if (madeCopy) safety.markUndo()
                            Step.Finish(BackupOutcome.Restored(snapshot.players.size, snapshot.games.size))
                        } catch (e: PendingGameBlocksRestoreException) {
                            if (madeCopy && !removeFailedRestoresCopy()) Step.Finish(BackupOutcome.RestoreFailedCopyLeft) else throw e
                        } catch (_: Exception) {
                            Step.Finish(if (madeCopy && !removeFailedRestoresCopy()) BackupOutcome.RestoreFailedCopyLeft else BackupOutcome.RestoreFailed)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: PendingGameBlocksRestoreException) {
                    Step.Finish(BackupOutcome.PendingGame)
                } catch (_: SafetyCopyException) {
                    Step.Finish(BackupOutcome.SafetyCopyFailed)
                } catch (_: Exception) {
                    Step.Finish(BackupOutcome.RestoreFailed)
                }
            }
            end(step, askedOnVisit)
        }
    }

    override fun cancelRestore() {
        toRestore = null
        yesMeansWithoutCopy = false
        _state.update { it.copy(restoreQuestion = null) }
    }

    override fun dismissRefusal() = _state.update { it.copy(refusal = null) }

    override fun askUndo() {
        if (!_state.value.copyKept) return
        launchWork(BackupWork.READING, stoppable = true) {
            val step = withCopy {
                // Only a copy known to be an undo is offered; the offer follows the status.
                if (withContext(io) { safety.status().kind } != SafetyCopy.Kind.UNDO) {
                    Step.Nothing
                } else {
                    undoQuestionFromCopy() ?: Step.Finish(BackupOutcome.UndoCopyUnreadable)
                }
            }
            end(step, askedOnVisit = null)
        }
    }

    /** "Undo the restore?" for the copy as it is now, or `null` if there's none or it can't be read. Call holding the lock. */
    private suspend fun undoQuestionFromCopy(): Step.AskUndo? {
        val copy = readCopy() ?: return null
        val savedAt = withContext(io) { safety.status().savedAt }
        return Step.AskUndo(UndoQuestion(copy.summary.players, copy.summary.games, savedAt), copy.snapshot)
    }

    /**
     * The restore that made the copy failed, so the phone still holds what the copy holds:
     * nothing to undo. Removes it (only a copy made by this call; an older one can't exist
     * here), trying once more through the "same as the phone" check. Returns true if it's
     * gone; if not, the page offers to remove it, not to undo. Call holding the lock.
     */
    private suspend fun removeFailedRestoresCopy(): Boolean {
        try {
            safety.delete()
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Try once more.
        }
        withContext(io) { safety.forgetIfNothingToUndo(backup, clock()) }
        val kept = withContext(io) { safety.status().kept }
        // Said on disk, so a new screen knows too. If even that can't be written, the copy
        // reads as unsure, which is also remove-only.
        if (kept) safety.markNotRestored()
        return !kept
    }

    /** The copy, read and checked, or `null` if there's none or it can't be read. Call holding the lock. */
    private suspend fun readCopy(): DecodeResult.Ok? = try {
        withContext(io) {
            val text = safety.read()
            if (text == null) null else BackupCodec.decode(text, clock()) as? DecodeResult.Ok
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    override fun confirmUndo() {
        val snapshot = toPutBack ?: return
        if (_state.value.busy) return
        val askedOnVisit = visit
        toPutBack = null
        _state.update { it.copy(undoQuestion = null) }
        launchWork(BackupWork.UNDOING, stoppable = false) {
            val step: Step = withCopy {
                try {
                    // The question said what the copy holds. Read it again: if it's gone or
                    // holds something else now, don't put back what the question described.
                    if (withContext(io) { safety.status().kind } != SafetyCopy.Kind.UNDO) return@withCopy Step.Nothing
                    val now = undoQuestionFromCopy() ?: return@withCopy Step.Finish(BackupOutcome.UndoCopyUnreadable)
                    if (!sameData(now.snapshot, snapshot)) return@withCopy now
                    if (pendingGameNow()) throw PendingGameBlocksRestoreException()
                    // What's on the phone just before the undo, so that if the app stops
                    // mid-undo the leftover check can prove it never happened.
                    val before = withContext(io) { BackupCodec.fingerprint(backup.snapshot()) }
                    // Carried out to the end even if this ViewModel is cleared meanwhile, so
                    // a committed undo never leaves its copy behind.
                    withContext(NonCancellable) {
                        // Noted first, so if the app stops half-way the copy can't be put
                        // back twice. If the note can't be written, nothing is changed.
                        safety.markUndoing(before)
                        // The copy is deleted only once this has committed; if it throws, the
                        // copy is an undo again and the offer stays.
                        try {
                            backup.replaceAll(snapshot)
                        } catch (e: Exception) {
                            safety.markUndo()
                            throw e
                        }
                        // Done with it. If that fails, the phone now equals the copy, so the
                        // "same as the phone" check tries again at once (and on later visits).
                        val gone = try {
                            safety.delete()
                            true
                        } catch (_: Exception) {
                            withContext(io) { safety.forgetIfNothingToUndo(backup, clock()) }
                        }
                        if (gone || !withContext(io) { safety.status().kept }) {
                            Step.Finish(BackupOutcome.Undone(snapshot.players.size, snapshot.games.size))
                        } else {
                            safety.markPutBack()
                            Step.Finish(BackupOutcome.UndoneCopyLeft(snapshot.players.size, snapshot.games.size))
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: PendingGameBlocksRestoreException) {
                    Step.Finish(BackupOutcome.PendingGame)
                } catch (_: Exception) {
                    Step.Finish(BackupOutcome.UndoFailed)
                }
            }
            end(step, askedOnVisit)
        }
    }

    override fun cancelUndo() {
        toPutBack = null
        _state.update { it.copy(undoQuestion = null) }
    }

    override fun keepRestored() {
        // Busy until the copy is gone and the offer says so: no Undo or Restore meanwhile.
        if (!_state.value.copyKept || _state.value.busy) return
        toPutBack = null
        _state.update { it.copy(undoQuestion = null) }
        val work = if (_state.value.copyKind == SafetyCopy.Kind.UNDO) BackupWork.KEEPING else BackupWork.REMOVING
        launchWork(work, stoppable = false) {
            val stillKept = withCopy {
                try {
                    safety.delete()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Still there: the offer stays, and the page says so.
                }
                withContext(io) { safety.status().kept }
            }
            if (stillKept) finish(BackupOutcome.KeepFailed) else done()
        }
    }

    override fun pageClosed() {
        // Back closes the page twice (its own handler, then leaving the screen): the second
        // must not wipe an outcome that arrived in between.
        if (!pageOpen) return
        picking = false
        prepared = null
        pageOpen = false
        visit++
        // A backup being got ready, a file being read, or the copy being read for an undo:
        // stopped. A restore or undo already said yes to finishes, even if this ViewModel
        // is then cleared (see confirmRestore); so does a keep. `work` is cleared only if
        // the job that set it is one stopped here.
        val stopped = stoppable?.takeIf { it.isActive }
        stoppable = null
        stopped?.cancel()
        val clearWork = stopped != null && workJob === stopped
        if (clearWork) workJob = null
        // No question or dialog outlives the page: by the next visit what it said may be
        // untrue (players added on another tab, or after first run).
        toRestore = null
        yesMeansWithoutCopy = false
        toPutBack = null
        _state.update {
            it.copy(
                outcome = null,
                savePickerName = null,
                restoreQuestion = null,
                refusal = null,
                undoQuestion = null,
                work = if (clearWork) null else it.work,
            )
        }
    }

    /** How a piece of work on the copy ends: worked out holding the lock, shown after it's let go. */
    private sealed interface Step {
        /** Nothing to show: the copy's status, published with the lock, says it all. */
        data object Nothing : Step
        data class Finish(val outcome: BackupOutcome) : Step
        data class AskRestore(val question: RestoreQuestion, val snapshot: Snapshot, val withoutCopy: Boolean) : Step
        data class AskUndo(val question: UndoQuestion, val snapshot: Snapshot) : Step
    }

    /**
     * Ends the running work with [step], in one state update, after the lock is let go. If
     * [askedOnVisit] is given and the page has been left since, a re-asked question (and an
     * "undo first", which the page says anyway) is dropped: it was about that visit.
     */
    private fun end(step: Step, askedOnVisit: Int?) {
        val stale = askedOnVisit != null && askedOnVisit != visit
        when (step) {
            Step.Nothing -> done()
            is Step.Finish -> if (stale && step.outcome.blocksOnly) done() else finish(step.outcome)
            is Step.AskRestore -> if (stale) {
                done()
            } else {
                toRestore = step.snapshot
                yesMeansWithoutCopy = step.withoutCopy
                done { it.copy(restoreQuestion = step.question) }
            }
            is Step.AskUndo -> if (stale) {
                done()
            } else {
                toPutBack = step.snapshot
                done { it.copy(undoQuestion = step.question) }
            }
        }
    }

    /**
     * Starts [work] on a new job running [body], or does nothing if something is running.
     * With [stoppable], leaving the page stops it.
     */
    private fun launchWork(work: BackupWork, stoppable: Boolean, body: suspend CoroutineScope.() -> Unit): Boolean {
        if (!start(work)) return false
        val job = viewModelScope.launch(start = CoroutineStart.LAZY, block = body)
        workJob = job
        if (stoppable) this.stoppable = job
        job.start()
        return true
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

    private fun finish(outcome: BackupOutcome) = done { it.copy(outcome = outcome) }

    /** Ends the running work, applying [change] in the same update. Never called holding the lock. */
    private fun done(change: (BackupUiState) -> BackupUiState = { it }) {
        workJob = null
        _state.update { change(it).copy(work = null) }
    }

    /**
     * Runs [block] holding the copy's one lock, then, still holding it, publishes whether a
     * copy is kept (and since when) to the page. Every read, write or delete of the copy
     * goes through here, so the offer on screen is always what's on disk.
     */
    private suspend fun <T> withCopy(block: suspend () -> T): T = safety.lock.withLock {
        val result = block()
        val status = withContext(io) { safety.status() }
        // The only change to the page's state made holding the lock: the copy's status.
        _state.update {
            it.copy(
                copyKept = status.kept,
                undoSince = status.savedAt.takeIf { status.kept },
                copyKind = status.kind,
            )
        }
        result
    }

    /** What to say if a kept copy blocks a restore, worded for its kind; `null` if none does. Call holding the lock. */
    private suspend fun blockedBy(): BackupOutcome? {
        val status = withContext(io) { safety.status() }
        return when {
            !status.kept -> null
            status.kind == SafetyCopy.Kind.UNDO -> BackupOutcome.UndoFirst
            else -> BackupOutcome.RemoveCopyFirst
        }
    }

    /** An outcome that only says a kept copy is in the way (which the page says anyway). */
    private val BackupOutcome.blocksOnly get() = this == BackupOutcome.UndoFirst || this == BackupOutcome.RemoveCopyFirst

    /**
     * Whether a game is unfinished on Match day right now. A read failure counts as "no".
     *
     * Two uses. A restore or undo asks first ([BackupRepository.replaceAll] checks again
     * anyway, so "no" on a failed read is safe). A successful back-up asks after the write, to
     * say the unfinished game isn't in the file. That answer is read at the moment of writing,
     * not at the moment the file's contents were read (which was before the file picker
     * opened, possibly minutes earlier), so a game finished or started in between can make
     * the line wrong in either direction. Making them agree would mean carrying the flag
     * inside [Snapshot], which every reader of it would then have to handle; for a line that
     * only nudges, that isn't worth it.
     */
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
    private suspend fun keepSafetyCopy(current: Snapshot, withoutCopy: Boolean, restoring: Snapshot): Boolean {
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
                // Decoding the text and a full encode and hash of the file to restore: off
                // the main thread.
                val (text, after) = withContext(io) { copy.bytes.toString(Charsets.UTF_8) to BackupCodec.fingerprint(restoring) }
                safety.save(text, restoring = after)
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
        /** Builds the ViewModel from the app's [AppContainer]; [context] gives the file access and the app's folder. */
        fun factory(container: AppContainer, context: Context): ViewModelProvider.Factory {
            val app = context.applicationContext
            return viewModelFactory {
                initializer {
                    BackupViewModel(
                        backup = container.backupRepository,
                        games = container.gameRepository,
                        safety = container.safetyCopy,
                        documents = ContentResolverDocuments(app.contentResolver),
                        clock = PhoneClock::instant,
                        zone = { PhoneClock.zone },
                    )
                }
            }
        }
    }
}
