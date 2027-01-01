package io.github.valnrys.teambayes.history

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.valnrys.teambayes.AppContainer
import io.github.valnrys.teambayes.R
import io.github.valnrys.teambayes.data.FinalGame
import io.github.valnrys.teambayes.data.GameRepository
import io.github.valnrys.teambayes.data.GameSource
import io.github.valnrys.teambayes.data.NoSuchGameException
import io.github.valnrys.teambayes.data.PhoneClock
import io.github.valnrys.teambayes.data.PlayerRepository
import io.github.valnrys.teambayes.data.Score
import io.github.valnrys.teambayes.data.StoredPlayer
import io.github.valnrys.teambayes.data.keepWatching
import io.github.valnrys.teambayes.ui.Notice
import io.github.valnrys.teambayes.data.Team
import io.github.valnrys.teambayes.engine.Outcome
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch

/** One player on a game card. */
data class HistoryPlayer(val id: String, val name: String, val goals: Int)

/**
 * A finished game as the list shows it.
 *
 * @property score the final score, or `null` if it was never recorded (only an imported game).
 * @property imported the game came in from the web version, rather than being played on the app.
 */
data class HistoryGame(
    val id: String,
    val date: LocalDate,
    val outcome: Outcome,
    val score: Score?,
    val teamA: List<HistoryPlayer>,
    val teamB: List<HistoryPlayer>,
    val imported: Boolean = false,
)

/**
 * A game being edited.
 *
 * @property draft the edit so far.
 * @property original what the game was when the edit began, to tell whether anything
 *   changed. `null` only for the instant after a restart, before storage has been read;
 *   until then the edit counts as changed, so Back still asks "Discard your edits?".
 * @property addingTo the side a player is being added to (the "Add a player" list is open), or `null`.
 */
data class EditSession(val draft: GameDraft, val original: GameDraft?, val addingTo: Team? = null) {
    val changed: Boolean get() = original == null || !draft.sameAs(original)

    /**
     * "Add the final score" can still be undone: the game is stored without a score and
     * this edit gave it one. Once saved with a score there's no way back (storage refuses it).
     */
    val canRemoveScore: Boolean
        get() = original != null && !original.scoreRecorded && draft.scoreRecorded
}

/**
 * Everything the History screen draws.
 *
 * @property failed the last read of storage failed. It's watched again after a pause, and
 *   the next good read clears this. While it's set the screen says so instead of "none".
 * @property games finished games, newest first.
 * @property players every stored player, inactive ones included, A to Z: the names on the
 *   cards and the choices for "Add a player".
 * @property today the phone's date, the latest day a game can be dated.
 * @property busy a save or a delete is running: the controls wait, so nothing is sent twice.
 * @property notice a one-off message for the snackbar; cleared once shown.
 */
data class HistoryUiState(
    val loading: Boolean = true,
    val failed: Boolean = false,
    val games: List<HistoryGame> = emptyList(),
    val players: List<StoredPlayer> = emptyList(),
    // Not LocalDate.EPOCH: that needs API 34. The ViewModel always passes the real date.
    val today: LocalDate = LocalDate.of(1970, 1, 1),
    val editing: EditSession? = null,
    val discardPrompt: Boolean = false,
    val deletePrompt: Boolean = false,
    val busy: Boolean = false,
    val notice: Notice? = null,
) {
    /** Names by player id. */
    val names: Map<String, String> get() = players.associate { it.id to it.name }
}

/**
 * Runs the History screen: the list of finished games and editing or deleting one.
 *
 * **Where the data comes from.** [GameRepository.finalGames] (oldest first, so the list is
 * reversed) and [PlayerRepository.players] for names, both watched, so a game saved or
 * deleted anywhere shows up at once.
 *
 * **Every write** (save, delete) is one repository call. If it fails the screen says so and
 * stays where it is, so nothing typed is lost. A game that has gone (`NoSuchGameException`,
 * or missing when opened) gets a notice and a return to the list. While a write runs,
 * [HistoryUiState.busy] is true and every other action is ignored, so a double tap can't
 * save twice.
 *
 * **Surviving rotation and process death.** The ViewModel outlives a rotation. For process
 * death, which game is open and the edited values are mirrored into [savedStateHandle]
 * (see [SavedEdit]). After a restart the game is checked against storage again: if it has
 * gone, the edit closes with a notice.
 *
 * @param clock gives "today" and the time zone for dates. Tests pass a fixed one.
 */
class HistoryViewModel(
    private val playerRepository: PlayerRepository,
    private val gameRepository: GameRepository,
    private val savedStateHandle: SavedStateHandle,
    private val clock: Clock = PhoneClock,
) : ViewModel(), HistoryActions {

    /** The phone's time zone now: it can change while the app is open. */
    private val zone: java.time.ZoneId get() = clock.zone

    private fun notice(@StringRes message: Int) = Notice(message)

    /** Today's date, asked for afresh each time: the app can stay open past midnight. */
    private fun today(): LocalDate = LocalDate.now(clock)

    private val _state = MutableStateFlow(
        HistoryUiState(
            today = LocalDate.now(clock),
            editing = SavedEdit.readFrom(savedStateHandle)?.let { EditSession(draft = it, original = null) },
        ),
    )
    val state: StateFlow<HistoryUiState> = _state.asStateFlow()

    /** The game a delete is removing now, so its disappearance isn't reported as a surprise. */
    private var deletingId: String? = null

    init {
        viewModelScope.launch {
            combine(gameRepository.finalGames, playerRepository.players) { games, players -> games to players }
                .keepWatching { _, _ ->
                    // Shown on the list until a read works; storage is watched again after a pause.
                    _state.update { it.copy(loading = false, failed = true) }
                }
                .collect { (games, players) -> onStorageChanged(games, players) }
        }
    }

    // ---- reading ---------------------------------------------------------------------

    private fun onStorageChanged(games: List<FinalGame>, players: List<StoredPlayer>) {
        val names = players.associate { it.id to it.name }
        val cards = games.asReversed().map { game -> game.toCard(names) }
        _state.update { current ->
            val session = current.editing
            val game = session?.let { s -> games.firstOrNull { it.id == s.draft.gameId } }
            val gone = session != null && game == null
            val withOriginal = when {
                session == null || gone -> null
                session.original == null -> session.copy(original = game!!.toDraft(zone))
                else -> session
            }
            // Someone added to this edit may have been deleted on the Players tab since
            // (it's allowed while they have no games). Saving them would fail every time.
            val missing = withOriginal?.draft?.everyone.orEmpty().filter { it !in names }
            val editing = if (missing.isEmpty()) withOriginal else withOriginal!!.copy(
                draft = missing.fold(withOriginal.draft) { draft, id -> draft.removed(id) },
                addingTo = withOriginal.addingTo,
            )
            if (gone) {
                savedStateHandle.remove<Any>(SavedEdit.KEY_GAME_ID)
            }
            val announce = gone && session!!.draft.gameId != deletingId
            current.copy(
                loading = false,
                failed = false,
                games = cards,
                players = players,
                editing = editing,
                discardPrompt = current.discardPrompt && editing != null,
                deletePrompt = current.deletePrompt && editing != null,
                notice = when {
                    announce -> notice(R.string.history_notice_game_gone)
                    missing.isNotEmpty() -> notice(R.string.history_notice_player_gone)
                    else -> current.notice
                },
            )
        }
        _state.value.editing?.let { SavedEdit.writeTo(savedStateHandle, it.draft) }
    }

    private fun FinalGame.toCard(names: Map<String, String>): HistoryGame {
        fun List<io.github.valnrys.teambayes.data.PlayerGoals>.named() = map {
            HistoryPlayer(it.playerId, names[it.playerId].orEmpty(), it.goals)
        }.sortedBy { it.name.lowercase() }
        return HistoryGame(
            id = id,
            date = Instant.ofEpochMilli(playedAt).atZone(zone).toLocalDate(),
            outcome = outcome,
            score = score,
            teamA = teamA.named(),
            teamB = teamB.named(),
            imported = source == GameSource.IMPORT,
        )
    }

    // ---- opening and leaving an edit --------------------------------------------------

    /**
     * Opens [gameId] for editing, starting from what storage holds now. A game that has
     * gone gets a notice instead. Ignored while an edit is open or a write is running.
     */
    override fun openEdit(gameId: String) {
        val current = _state.value
        if (current.editing != null || current.busy) return
        viewModelScope.launch {
            val game = try {
                gameRepository.getFinalGame(gameId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(notice = notice(R.string.history_notice_load_failed)) }
                return@launch
            }
            if (game == null) {
                _state.update { it.copy(notice = notice(R.string.history_notice_game_gone)) }
                return@launch
            }
            val draft = game.toDraft(zone)
            _state.update { it.copy(today = today()) }
            val opened = _state.updateAndGet { s ->
                if (s.editing != null) s else s.copy(editing = EditSession(draft, original = draft))
            }
            if (opened.editing?.draft == draft) SavedEdit.writeTo(savedStateHandle, draft)
        }
    }

    /**
     * Back from the edit page (phone back or "← Back"). With changes it asks
     * "Discard your edits?"; without, it just leaves. Ignored while a write runs.
     */
    override fun back() {
        val current = _state.value
        val session = current.editing ?: return
        if (current.busy) return
        if (session.changed) _state.update { it.copy(discardPrompt = true) } else closeEdit()
    }

    /** "Discard" on the prompt: leave the edit, dropping the changes. */
    override fun confirmDiscard() {
        if (_state.value.busy) return
        closeEdit()
    }

    /** "Cancel" on the prompt: keep editing. */
    override fun dismissDiscard() = _state.update { it.copy(discardPrompt = false) }

    private fun closeEdit() {
        savedStateHandle.remove<Any>(SavedEdit.KEY_GAME_ID)
        _state.update { it.copy(editing = null, discardPrompt = false, deletePrompt = false) }
    }

    // ---- changing the draft -------------------------------------------------------------

    /** Applies [change] to the draft, unless no edit is open or a write is running. */
    private fun edit(change: (GameDraft) -> GameDraft) {
        _state.update { s ->
            val session = s.editing ?: return@update s
            if (s.busy) return@update s
            val draft = change(session.draft)
            if (draft == session.draft) s else s.copy(editing = session.copy(draft = draft))
        }
        _state.value.editing?.let { SavedEdit.writeTo(savedStateHandle, it.draft) }
    }

    /** The page or the date picker is about to use "today": take it fresh (see [today]). */
    override fun refreshToday() = _state.update { it.copy(today = today()) }

    /** A new day. A day after today is refused (the picker doesn't offer one either). */
    override fun setDate(date: LocalDate) {
        val today = today()
        _state.update { it.copy(today = today) }
        if (date.isAfter(today)) return
        edit { it.withDate(date) }
    }

    /** Moves [playerId] to the other side. */
    override fun movePlayer(playerId: String) = edit { it.moved(playerId) }

    /** Takes [playerId] out of the game, along with their goals. */
    override fun removePlayer(playerId: String) = edit { it.removed(playerId) }

    /** Opens the list of players to add to [team]. */
    override fun startAdding(team: Team) {
        _state.update { s ->
            val session = s.editing ?: return@update s
            if (s.busy) s else s.copy(editing = session.copy(addingTo = team))
        }
    }

    /** Closes the list of players to add without adding anyone. */
    override fun cancelAdding() {
        _state.update { s -> s.editing?.let { s.copy(editing = it.copy(addingTo = null)) } ?: s }
    }

    /** Adds [playerId], any stored player, to the side the list was opened for. */
    override fun addPlayer(playerId: String) {
        val session = _state.value.editing ?: return
        val team = session.addingTo ?: return
        if (_state.value.players.none { it.id == playerId }) return
        edit { it.added(playerId, team) }
        _state.update { s -> s.editing?.let { s.copy(editing = it.copy(addingTo = null)) } ?: s }
    }

    /** One more or one fewer goal ([change] is +1 or −1) for [playerId]. */
    override fun changeGoals(playerId: String, change: Int) = edit { it.withGoalChange(playerId, change) }

    /** "Adjust score" on or off. */
    override fun toggleAdjustScore() = edit { it.adjustToggled() }

    /** Typing in a score box while adjusting. */
    override fun setTypedScore(team: Team, text: String) = edit { it.withTypedScore(team, text) }

    /** Choosing who won a game whose score wasn't recorded. */
    override fun setUnrecordedWinner(winner: Outcome) = edit { it.withUnrecordedWinner(winner) }

    /** "Add the final score" on a game whose score wasn't recorded. */
    override fun addFinalScore() = edit { it.scoreAdded() }

    /** Undoes "Add the final score" before saving. Only while [EditSession.canRemoveScore]. */
    override fun removeScore() {
        if (_state.value.editing?.canRemoveScore != true) return
        edit { it.scoreRemoved() }
    }

    // ---- writing ------------------------------------------------------------------------

    /**
     * "Save": replaces the game in storage, which recalculates everyone's ratings. Does
     * nothing while there's a problem (see [GameDraft.problem]), nothing has changed, or a
     * write is running. On failure the edit stays open with a notice.
     */
    override fun save() {
        val current = _state.value
        val session = current.editing ?: return
        if (current.busy || !session.changed) return
        val today = today()
        _state.update { it.copy(today = today) }
        if (session.draft.problem(today) != null) return
        val edit = session.draft.toEdit(zone)
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            val failure = try {
                gameRepository.updateFinalGame(edit)
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: NoSuchGameException) {
                R.string.history_notice_game_gone
            } catch (e: Exception) {
                R.string.history_notice_save_failed
            }
            when (failure) {
                null -> {
                    closeEdit()
                    _state.update { it.copy(busy = false, notice = notice(R.string.history_notice_saved)) }
                }
                R.string.history_notice_game_gone -> {
                    closeEdit()
                    _state.update { it.copy(busy = false, notice = notice(failure)) }
                }
                else -> _state.update { it.copy(busy = false, notice = notice(failure)) }
            }
        }
    }

    /** "Delete game": asks first. */
    override fun askDelete() {
        _state.update { s -> if (s.editing == null || s.busy) s else s.copy(deletePrompt = true) }
    }

    /** "Cancel" on the delete question. */
    override fun dismissDelete() = _state.update { it.copy(deletePrompt = false) }

    /**
     * "Delete" on the delete question: removes the game, which recalculates everyone's
     * ratings without it. On failure the edit stays open with a notice.
     */
    override fun confirmDelete() {
        val current = _state.value
        val session = current.editing ?: return
        if (current.busy || !current.deletePrompt) return
        val id = session.draft.gameId
        deletingId = id
        _state.update { it.copy(busy = true, deletePrompt = false) }
        viewModelScope.launch {
            val failure = try {
                gameRepository.deleteFinalGame(id)
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: NoSuchGameException) {
                R.string.history_notice_game_gone
            } catch (e: Exception) {
                R.string.history_notice_delete_failed
            }
            deletingId = null
            if (failure == null || failure == R.string.history_notice_game_gone) {
                closeEdit()
                _state.update { it.copy(busy = false, notice = notice(failure ?: R.string.history_notice_deleted)) }
            } else {
                _state.update { it.copy(busy = false, notice = notice(failure)) }
            }
        }
    }

    /**
     * The snackbar showed, or was cut short by leaving the tab, the notice with [id]. Only
     * that one is cleared, so a newer notice that arrived meanwhile isn't lost.
     */
    override fun noticeShown(id: Long) = _state.update { if (it.notice?.id == id) it.copy(notice = null) else it }

    companion object {
        /** Builds the ViewModel from the app's [AppContainer], with Android's saved-state bundle. */
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                HistoryViewModel(
                    playerRepository = container.playerRepository,
                    gameRepository = container.gameRepository,
                    savedStateHandle = createSavedStateHandle(),
                )
            }
        }
    }
}
