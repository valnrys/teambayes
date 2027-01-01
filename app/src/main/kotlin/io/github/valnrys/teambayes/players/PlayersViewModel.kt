package io.github.valnrys.teambayes.players

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.valnrys.teambayes.AppContainer
import io.github.valnrys.teambayes.R
import io.github.valnrys.teambayes.data.DuplicateNameException
import io.github.valnrys.teambayes.data.NoSuchPlayerException
import io.github.valnrys.teambayes.data.PlayerHasGamesException
import io.github.valnrys.teambayes.data.PlayerRatingHistory
import io.github.valnrys.teambayes.data.PlayerRepository
import io.github.valnrys.teambayes.data.PlayerStanding
import io.github.valnrys.teambayes.data.RatedPlayer
import io.github.valnrys.teambayes.data.RatingsRepository
import io.github.valnrys.teambayes.data.StoredPlayer
import io.github.valnrys.teambayes.data.keepWatching
import io.github.valnrys.teambayes.data.cutName
import io.github.valnrys.teambayes.data.normaliseName
import io.github.valnrys.teambayes.matchday.MAX_NAME_LENGTH
import io.github.valnrys.teambayes.matchday.NewPlayerPlacement
import io.github.valnrys.teambayes.matchday.Player
import io.github.valnrys.teambayes.matchday.startingMuAt
import io.github.valnrys.teambayes.ui.Notice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Where [PlayersViewModel] keeps "which player's page is open" so it survives process death. */
private const val OPEN_PLAYER_KEY = "players.openPlayerId"

/**
 * A rename in progress on one row.
 *
 * @property duplicate the name storage (or our own check) said is already taken, shown
 *   under the field; the edit stays open so the name can be changed.
 * @property saving true while the new name is being written.
 */
data class Renaming(val id: String, val text: String, val duplicate: String? = null, val saving: Boolean = false)

/**
 * The "Delete Ottoline?" question.
 *
 * @property refused true once storage has said this player is in a game after all (it
 *   can happen if a match day was started meanwhile). The dialog then explains and offers
 *   to deactivate instead.
 * @property working true while the delete is being written.
 */
data class DeletePrompt(val id: String, val name: String, val refused: Boolean = false, val working: Boolean = false)

/** What the detail page shows: the player's record and their rating after each game. */
data class PlayerDetail(val standing: PlayerStanding, val history: PlayerRatingHistory?)

/**
 * Everything the Players screen draws.
 *
 * @property failed the last read of storage failed. It's watched again after a pause, and
 *   the next good read clears this. While it's set the screen says so instead of "none".
 * @property players everyone, active and inactive, A to Z.
 * @property playedIds players who are in any game, pending or final: these can't be deleted.
 * @property ranking the active players best first by rating, for "Where do they fit?".
 * @property openId the player whose detail page is open, or `null` for the list.
 * @property detail that player's record; `null` until it has loaded.
 * @property leaveDetail a one-off: the open player has gone (or was asked for but doesn't
 *   exist), so the screen should do what "← Players" does. Cleared by [PlayersViewModel.leftDetail].
 */
data class PlayersUiState(
    val loading: Boolean = true,
    val failed: Boolean = false,
    val players: List<StoredPlayer> = emptyList(),
    val playedIds: Set<String> = emptySet(),
    val ranking: List<Player> = emptyList(),
    val showInactive: Boolean = false,
    val search: String = "",
    val renaming: Renaming? = null,
    val adding: Boolean = false,
    val newPlayerName: String = "",
    val duplicateName: String? = null,
    val placing: NewPlayerPlacement? = null,
    val deletePrompt: DeletePrompt? = null,
    val openId: String? = null,
    val detail: PlayerDetail? = null,
    val leaveDetail: Boolean = false,
    val notice: Notice? = null,
) {
    /** The rows to list: active players, or everyone when "Show inactive" is on, narrowed by the search. */
    val visiblePlayers: List<StoredPlayer>
        get() {
            val needle = search.trim().lowercase()
            return players.filter { (showInactive || it.active) && it.name.lowercase().contains(needle) }
        }

    /** Whether a player's page is open. */
    val detailOpen: Boolean get() = openId != null

    /** Only someone in no game at all can be deleted. */
    fun canDelete(id: String): Boolean = id !in playedIds
}

/** Everything the Players screen can ask for; previews pass [NoPlayersActions]. */
interface PlayersActions {
    fun setShowInactive(show: Boolean)
    fun setSearch(text: String)
    fun startRename(id: String)
    fun setRenameText(text: String)
    fun commitRename(id: String)
    fun cancelRename()
    fun toggleActive(id: String)
    fun requestDelete(id: String)
    fun confirmDelete()
    fun deactivateInstead()
    fun dismissDelete()
    fun startAdding()
    fun cancelAdding()
    fun setNewPlayerName(text: String)
    fun addPlayer()
    fun moveNewPlayer(position: Int)
    fun saveNewPlayer()
    fun cancelNewPlayer()
    fun openDetail(id: String)
    fun closeDetail()
    fun noticeShown(id: Long)
    fun noticeAction(notice: Notice)
}

/** Does nothing: for previews, which only draw. */
object NoPlayersActions : PlayersActions {
    override fun setShowInactive(show: Boolean) = Unit
    override fun setSearch(text: String) = Unit
    override fun startRename(id: String) = Unit
    override fun setRenameText(text: String) = Unit
    override fun commitRename(id: String) = Unit
    override fun cancelRename() = Unit
    override fun toggleActive(id: String) = Unit
    override fun requestDelete(id: String) = Unit
    override fun confirmDelete() = Unit
    override fun deactivateInstead() = Unit
    override fun dismissDelete() = Unit
    override fun startAdding() = Unit
    override fun cancelAdding() = Unit
    override fun setNewPlayerName(text: String) = Unit
    override fun addPlayer() = Unit
    override fun moveNewPlayer(position: Int) = Unit
    override fun saveNewPlayer() = Unit
    override fun cancelNewPlayer() = Unit
    override fun openDetail(id: String) = Unit
    override fun closeDetail() = Unit
    override fun noticeShown(id: Long) = Unit
    override fun noticeAction(notice: Notice) = Unit
}

/**
 * Runs the Players tab: the list and its edits, and each player's detail page.
 *
 * **Where the data comes from.** Players and "who is in a game" come straight from
 * [playerRepository]; current ratings (for "Where do they fit?") from
 * [RatingsRepository.roster]; the open player's record and chart from
 * [RatingsRepository.standings] and [RatingsRepository.ratingHistory]. All are watched, so
 * an edit made anywhere shows up here by itself.
 *
 * **Surviving process death.** Which player's page is open lives in [savedStateHandle]
 * and nothing else does: a half-typed rename isn't worth restoring. Because the
 * ViewModel is shared by every tab, it also outlives a trip to another tab.
 *
 * **Failed writes** never crash: each shows a notice (see [PlayersUiState.notice]).
 *
 * @param savedStateHandle the bundle that outlives process death. Tests pass a plain
 *   `SavedStateHandle()`, or a used one to act out a restart.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayersViewModel(
    private val playerRepository: PlayerRepository,
    private val ratingsRepository: RatingsRepository,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel(), PlayersActions {

    private val _state = MutableStateFlow(PlayersUiState(openId = savedStateHandle[OPEN_PLAYER_KEY]))

    /** The current screen state. Collect it; it always has a value. */
    val state: StateFlow<PlayersUiState> = _state.asStateFlow()

    init {
        val openId = savedStateHandle.getStateFlow<String?>(OPEN_PLAYER_KEY, null)
        // The record and chart of whichever player is open; switches when the page changes.
        val detail = openId.flatMapLatest { id ->
            if (id == null) {
                flowOf(null)
            } else {
                combine(ratingsRepository.standings, ratingsRepository.ratingHistory(id)) { standings, history ->
                    standings.firstOrNull { it.player.id == id }?.let { PlayerDetail(it, history) }
                }
            }
        }
        viewModelScope.launch {
            combine(
                playerRepository.players,
                playerRepository.playerIdsInGames,
                ratingsRepository.roster,
                detail,
            ) { players, playedIds, roster, detailNow ->
                val ranking = roster
                    .filter { it.stored.active }
                    .sortedWith(compareByDescending<RatedPlayer> { it.rating.mu }.thenBy { it.stored.name.lowercase() })
                    .map { Player(it.stored.id, it.stored.name, it.rating) }
                Loaded(players, playedIds, ranking, detailNow)
            }.keepWatching { _, _ ->
                // Shown on the list until a read works; storage is watched again after a pause.
                _state.update { it.copy(loading = false, failed = true) }
            }.collect { loaded -> apply(loaded) }
        }
    }

    private class Loaded(
        val players: List<StoredPlayer>,
        val playedIds: Set<String>,
        val ranking: List<Player>,
        val detail: PlayerDetail?,
    )

    private fun apply(loaded: Loaded) {
        // If the open player has been deleted, close their page; the screen then leaves it.
        val open = savedStateHandle.get<String?>(OPEN_PLAYER_KEY)
        val gone = open != null && loaded.players.none { it.id == open }
        if (gone) savedStateHandle[OPEN_PLAYER_KEY] = null
        _state.update {
            it.copy(
                loading = false,
                failed = false,
                players = loaded.players,
                playedIds = loaded.playedIds,
                ranking = loaded.ranking,
                // Ignore a record for the player we were showing a moment ago.
                detail = loaded.detail?.takeIf { d -> !gone && d.standing.player.id == open },
                openId = if (gone) null else open,
                leaveDetail = it.leaveDetail || gone,
            )
        }
    }

    // ---- The list ----------------------------------------------------------------------

    override fun setShowInactive(show: Boolean) = _state.update { it.copy(showInactive = show) }

    override fun setSearch(text: String) = _state.update { it.copy(search = text) }

    // ---- Rename ------------------------------------------------------------------------

    /**
     * The pencil: opens the name field on [id]'s row, filled with their name. Another open
     * rename is dropped, unless it's being saved: then this waits its turn (ignored), so
     * that save finishing can't close or overwrite the new field.
     */
    override fun startRename(id: String) {
        val player = _state.value.players.firstOrNull { it.id == id } ?: return
        _state.update { if (it.renaming?.saving == true) it else it.copy(renaming = Renaming(id, player.name)) }
    }

    /** Typing in the rename field; cut to [MAX_NAME_LENGTH] characters. */
    override fun setRenameText(text: String) = _state.update {
        val renaming = it.renaming
        if (renaming == null || renaming.saving) it else it.copy(renaming = renaming.copy(text = cutName(text, MAX_NAME_LENGTH), duplicate = null))
    }

    /** Closes the rename field without saving. */
    override fun cancelRename() = _state.update { if (it.renaming?.saving == true) it else it.copy(renaming = null) }

    /**
     * The keyboard's Done or the tick: saves the new name. A blank name, or the same name
     * as before, just closes the field. A different spelling of their own name
     * ("bramwell" for "Bramwell") is a real change and is allowed. A name another player
     * has keeps the field open with a message.
     *
     * Divergence from the web version, which also saves when the field loses focus: here
     * only an explicit Done or tick saves. Focus leaves the field for many reasons that
     * aren't "save" (TalkBack or a keyboard moving to the cross, rotating, switching tab,
     * scrolling the row away), and saving then would store a half-typed name.
     *
     * [id] is the row asking: a request from a field that has already closed is ignored.
     */
    override fun commitRename(id: String) {
        val current = _state.value
        val renaming = current.renaming ?: return
        if (renaming.id != id || renaming.saving) return
        val player = current.players.firstOrNull { it.id == id }
        val name = normaliseName(renaming.text)
        if (player == null) {
            _state.update { it.copy(renaming = null, notice = Notice(R.string.players_notice_gone)) }
            return
        }
        if (name.isEmpty() || name == player.name) {
            _state.update { it.copy(renaming = null) }
            return
        }
        if (current.players.any { it.id != id && it.name.lowercase() == name.lowercase() }) {
            _state.update { it.copy(renaming = renaming.copy(duplicate = name)) }
            return
        }
        _state.update { it.copy(renaming = renaming.copy(saving = true)) }
        viewModelScope.launch {
            try {
                playerRepository.renamePlayer(id, name)
                _state.update { it.copy(renaming = null) }
            } catch (e: DuplicateNameException) {
                // Someone took the name between our check and the write (another tab, say).
                _state.update { it.copy(renaming = renaming.copy(duplicate = e.name)) }
            } catch (e: NoSuchPlayerException) {
                _state.update { it.copy(renaming = null, notice = Notice(R.string.players_notice_gone)) }
            } catch (e: IllegalArgumentException) {
                _state.update { it.copy(renaming = null) } // Blank after cleaning: same as cancelling.
            } catch (e: CancellationException) {
                throw e // The screen went away; not a failure to report.
            } catch (e: Exception) {
                // Keep what was typed so they can try again.
                _state.update {
                    it.copy(renaming = renaming.copy(saving = false), notice = Notice(R.string.players_notice_rename_failed))
                }
            }
        }
    }

    // ---- Deactivate, reactivate ----------------------------------------------------------

    /** ⏸ / ↺: flips whether [id] is active (on match day's roster). */
    override fun toggleActive(id: String) {
        val player = _state.value.players.firstOrNull { it.id == id } ?: return
        setActive(id, !player.active)
    }

    /**
     * Stores whether [id] is active. Deactivating says so with an Undo, since without
     * "Show inactive" on the row simply disappears and it's easy to tap the wrong one.
     */
    private fun setActive(id: String, active: Boolean) {
        val name = _state.value.players.firstOrNull { it.id == id }?.name
        viewModelScope.launch {
            try {
                playerRepository.setActive(id, active)
                if (!active && name != null) {
                    _state.update {
                        it.copy(notice = Notice(R.string.players_notice_deactivated, name, action = R.string.players_undo, target = id))
                    }
                }
            } catch (e: NoSuchPlayerException) {
                _state.update { it.copy(notice = Notice(R.string.players_notice_gone)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(notice = Notice(R.string.players_notice_active_failed)) }
            }
        }
    }

    // ---- Delete --------------------------------------------------------------------------

    /**
     * The bin: asks "Delete X?". Anyone already in a game gets the "can't be deleted,
     * deactivate instead" version at once (the screen doesn't offer the bin for them, so
     * this is only a safety net).
     */
    override fun requestDelete(id: String) {
        val current = _state.value
        val player = current.players.firstOrNull { it.id == id } ?: return
        _state.update { it.copy(deletePrompt = DeletePrompt(id, player.name, refused = !current.canDelete(id))) }
    }

    /**
     * "Delete" in the question. Storage makes the final call: if the player has been put
     * in a game since the question opened, it refuses and the dialog turns into the
     * "deactivate instead" one. A player who is already gone counts as deleted.
     */
    override fun confirmDelete() {
        val prompt = _state.value.deletePrompt ?: return
        if (prompt.refused || prompt.working) return
        _state.update { it.copy(deletePrompt = prompt.copy(working = true)) }
        viewModelScope.launch {
            try {
                playerRepository.deletePlayer(prompt.id)
                _state.update {
                    it.copy(deletePrompt = null, notice = Notice(R.string.players_notice_deleted, prompt.name))
                }
            } catch (e: PlayerHasGamesException) {
                _state.update { it.copy(deletePrompt = prompt.copy(refused = true, working = false)) }
            } catch (e: NoSuchPlayerException) {
                _state.update { it.copy(deletePrompt = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(deletePrompt = null, notice = Notice(R.string.players_notice_delete_failed))
                }
            }
        }
    }

    /** "Deactivate" in the refused dialog: the alternative to deleting someone who has played. */
    override fun deactivateInstead() {
        val prompt = _state.value.deletePrompt ?: return
        _state.update { it.copy(deletePrompt = null) }
        setActive(prompt.id, false)
    }

    /** Cancel, OK, or tapping outside the dialog. */
    override fun dismissDelete() = _state.update { if (it.deletePrompt?.working == true) it else it.copy(deletePrompt = null) }

    // ---- New player ----------------------------------------------------------------------

    /** "+ New player": shows the name field. */
    override fun startAdding() = _state.update { it.copy(adding = true) }

    /** Cancel next to the name field: hides it and forgets the name. */
    override fun cancelAdding() = _state.update {
        if (it.placing != null) it else it.copy(adding = false, newPlayerName = "", duplicateName = null)
    }

    /** Typing a new name; cut to [MAX_NAME_LENGTH] characters. */
    override fun setNewPlayerName(text: String) =
        _state.update { it.copy(newPlayerName = cutName(text, MAX_NAME_LENGTH), duplicateName = null) }

    /**
     * "Add": opens "Where do they fit?" so the newcomer is placed among the active
     * players before being saved, exactly as on match day, because a starting skill
     * matters here (the web version just added them at the default). A blank name is
     * ignored; a name already taken (by anyone, inactive players included) is refused.
     * They start in the middle of the ranking, the shortest drag to either end.
     */
    override fun addPlayer() {
        val current = _state.value
        val name = normaliseName(current.newPlayerName)
        if (name.isEmpty() || current.placing != null) return
        if (current.players.any { it.name.lowercase() == name.lowercase() }) {
            _state.update { it.copy(duplicateName = name) }
            return
        }
        _state.update { it.copy(placing = NewPlayerPlacement(name, position = it.ranking.size / 2), duplicateName = null) }
    }

    /** Drag or TalkBack "Move up/down" on the sheet. Positions past either end are pulled in. */
    override fun moveNewPlayer(position: Int) = _state.update {
        val placing = it.placing
        if (placing == null || placing.saving) it else it.copy(placing = placing.copy(position = position.coerceIn(0, it.ranking.size)))
    }

    /** Cancel on the sheet: nothing is saved and the typed name stays. */
    override fun cancelNewPlayer() = _state.update { if (it.placing?.saving == true) it else it.copy(placing = null) }

    /** Save on the sheet: stores the player with a starting mu between their neighbours. */
    override fun saveNewPlayer() {
        val current = _state.value
        val placing = current.placing ?: return
        if (placing.saving) return
        val startingMu = startingMuAt(current.ranking, placing.position)
        _state.update { it.copy(placing = placing.copy(saving = true)) }
        viewModelScope.launch {
            try {
                playerRepository.addPlayer(placing.name, startingMu)
                _state.update {
                    it.copy(
                        placing = null,
                        adding = false,
                        newPlayerName = "",
                        notice = Notice(R.string.players_notice_added, placing.name),
                    )
                }
            } catch (e: DuplicateNameException) {
                _state.update { it.copy(placing = null, duplicateName = e.name) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(placing = null, notice = Notice(R.string.notice_player_save_failed)) }
            }
        }
    }

    // ---- Detail page -----------------------------------------------------------------------

    /**
     * Opens [id]'s page, from a tap here or from another tab's request. If the player
     * doesn't exist (deleted meanwhile) nothing opens and [PlayersUiState.leaveDetail] is
     * set, so the shell can send the user back to the tab they came from. Before the
     * players have loaded, the id is taken on trust and checked on arrival.
     */
    override fun openDetail(id: String) {
        val current = _state.value
        if (!current.loading && current.players.none { it.id == id }) {
            _state.update { it.copy(leaveDetail = true) }
            return
        }
        savedStateHandle[OPEN_PLAYER_KEY] = id
        // Keep the record only if it's already this player's: the collector may have delivered it
        // the instant the handle changed.
        _state.update { it.copy(openId = id, detail = it.detail?.takeIf { d -> d.standing.player.id == id }, renaming = null) }
    }

    /** "← Players" or the back gesture: shows the list again. */
    override fun closeDetail() {
        savedStateHandle[OPEN_PLAYER_KEY] = null
        _state.update { it.copy(openId = null, detail = null) }
    }

    /** The screen has acted on [PlayersUiState.leaveDetail]. */
    fun leftDetail() = _state.update { it.copy(leaveDetail = false) }

    /**
     * The snackbar has shown notice [id], or was closed before it finished (see
     * [io.github.valnrys.teambayes.ui.NoticeEffect]), so it can be cleared. A newer notice is left alone.
     */
    override fun noticeShown(id: Long) = _state.update { if (it.notice?.id == id) it.copy(notice = null) else it }

    /** The notice's button: "Undo" on "X deactivated" makes them active again. */
    override fun noticeAction(notice: Notice) {
        val id = notice.target ?: return
        if (notice.message == R.string.players_notice_deactivated) setActive(id, true)
    }

    companion object {
        /** Builds the ViewModel from the app's [AppContainer], with a [SavedStateHandle] Android keeps across process death. */
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                PlayersViewModel(
                    playerRepository = container.playerRepository,
                    ratingsRepository = container.ratingsRepository,
                    savedStateHandle = createSavedStateHandle(),
                )
            }
        }
    }
}
