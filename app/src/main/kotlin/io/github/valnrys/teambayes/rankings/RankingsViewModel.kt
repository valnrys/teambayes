package io.github.valnrys.teambayes.rankings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.valnrys.teambayes.AppContainer
import io.github.valnrys.teambayes.data.GameRepository
import io.github.valnrys.teambayes.data.PlayerStanding
import io.github.valnrys.teambayes.data.RatingsRepository
import io.github.valnrys.teambayes.data.keepWatching
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One line of the ranked table: [rank] counts from 1 down the list, as in the web version. */
data class RankedRow(val rank: Int, val standing: PlayerStanding)

/**
 * What the Rankings screen draws.
 *
 * @property loading true until storage has reported once, so the empty message doesn't
 *   flash before the table arrives.
 * @property failed the last read of the standings failed. Storage is watched again, and
 *   the next good read clears it.
 * @property ranked players with three or more final games, highest Skill first.
 * @property provisional players with one or two final games, highest Skill first.
 * @property someScoresUnrecorded at least one final game has no score (imported from the
 *   web version), so the Goals column counts only games where scorers were recorded, and
 *   the screen says so under the table.
 */
data class RankingsUiState(
    val loading: Boolean = true,
    val failed: Boolean = false,
    val ranked: List<RankedRow> = emptyList(),
    val provisional: List<PlayerStanding> = emptyList(),
    val someScoresUnrecorded: Boolean = false,
)

/**
 * Splits the repository's standings into the table and the provisional shelf.
 *
 * Like the web version, only players who have played at least one final game appear
 * (active or not); everyone else is skipped. The input is already highest Skill first, and
 * this keeps that order in both lists.
 */
fun rankingsStateOf(standings: List<PlayerStanding>, someScoresUnrecorded: Boolean = false): RankingsUiState {
    val played = standings.filter { it.gamesPlayed > 0 }
    val (provisional, ranked) = played.partition { it.provisional }
    return RankingsUiState(
        loading = false,
        ranked = ranked.mapIndexed { index, standing -> RankedRow(index + 1, standing) },
        provisional = provisional,
        someScoresUnrecorded = someScoresUnrecorded,
    )
}

/**
 * Watches the standings and keeps [state] up to date. Read-only: there is nothing to save.
 *
 * Whether any game lacks a score comes from [GameRepository.finalGames], the same list the
 * standings are worked out from, watched alongside them.
 */
class RankingsViewModel(ratingsRepository: RatingsRepository, gameRepository: GameRepository) : ViewModel() {

    private val _state = MutableStateFlow(RankingsUiState())
    val state: StateFlow<RankingsUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val someScoresUnrecorded = gameRepository.finalGames
                .map { games -> games.any { it.score == null } }
                .distinctUntilChanged()
            ratingsRepository.standings
                .combine(someScoresUnrecorded) { standings, unrecorded -> standings to unrecorded }
                // A failed read shows the error but keeps what was on screen, and storage
                // is watched again, so the table comes back without restarting the app.
                .keepWatching { _, _ -> _state.update { it.copy(loading = false, failed = true) } }
                .collect { (standings, unrecorded) -> _state.value = rankingsStateOf(standings, unrecorded) }
        }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { RankingsViewModel(container.ratingsRepository, container.gameRepository) }
        }
    }
}
