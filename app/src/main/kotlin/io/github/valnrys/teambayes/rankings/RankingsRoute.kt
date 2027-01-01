package io.github.valnrys.teambayes.rankings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.valnrys.teambayes.AppContainer

/**
 * The Rankings tab: players by Skill, with W-D-L, goals, games played and recent form,
 * and the provisional players (fewer than three games) listed apart.
 *
 * The signature is fixed: the app shell calls it. A trailing parameter with a default,
 * such as the screen's ViewModel, may be added.
 *
 * @param container the app's repositories: `ratingsRepository.standings` has every row.
 * @param onOpenPlayer opens a player's detail page on the Players tab. Back from there
 *   returns here.
 */
@Composable
fun RankingsRoute(
    container: AppContainer,
    onOpenPlayer: (playerId: String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: RankingsViewModel = viewModel(factory = RankingsViewModel.factory(container)),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    RankingsScreen(state = state, onOpenPlayer = onOpenPlayer, modifier = modifier)
}
