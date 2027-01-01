package io.github.valnrys.teambayes.players

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.valnrys.teambayes.AppContainer
import io.github.valnrys.teambayes.R
import io.github.valnrys.teambayes.matchday.HintText
import io.github.valnrys.teambayes.matchday.StepHeading

/**
 * The Players tab: every player, with add, rename, deactivate or reactivate, and delete
 * (only for someone who has never played), and a detail page per player with their
 * record and rating chart.
 *
 * The signature is fixed: the app shell calls it. A trailing parameter with a default,
 * such as the screen's ViewModel, may be added.
 *
 * @param container the app's repositories: `playerRepository` for the list and its
 *   writes, `ratingsRepository.standings` and `ratingsRepository.ratingHistory` for a
 *   player's record and chart.
 * @param openPlayerRequest a player whose detail page another tab asked to open (from
 *   Rankings or History), or `null`. Open that player's detail page, then call
 *   [onOpenPlayerRequestHandled] so the request isn't acted on twice. The shell keeps the
 *   request through rotation until it is handled.
 * @param onOpenPlayerRequestHandled tells the shell [openPlayerRequest] has been acted on.
 * @param onLeavePlayerDetail call whenever the detail page closes (the back gesture or
 *   "← Players"), after closing it. If the page was opened from another tab, the shell
 *   goes back to that tab; otherwise it does nothing and the list shows.
 */
@Composable
fun PlayersRoute(
    container: AppContainer,
    openPlayerRequest: String?,
    onOpenPlayerRequestHandled: () -> Unit,
    onLeavePlayerDetail: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Placeholder(modifier)
}

/**
 * Placeholder until the screen is built: the title and "Coming soon." Uses the same
 * Scaffold and insets every tab uses (see MatchDayScreen), so the real screen drops in.
 */
@Composable
private fun Placeholder(modifier: Modifier) {
    Scaffold(modifier = modifier, contentWindowInsets = WindowInsets.safeDrawing) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StepHeading(stringResource(R.string.players_title))
            HintText(stringResource(R.string.players_placeholder))
        }
    }
}
