package io.github.valnrys.teambayes.history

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
 * The History tab: every final game, newest first, with its date, result, score and
 * line-ups, and a way to edit or delete one.
 *
 * The signature is fixed: the app shell calls it. A trailing parameter with a default,
 * such as the screen's ViewModel, may be added.
 *
 * @param container the app's repositories: `gameRepository` for the games and their
 *   edits, `playerRepository.players` for names (inactive players included).
 * @param onOpenPlayer opens a player's detail page on the Players tab. Back from there
 *   returns here.
 */
@Composable
fun HistoryRoute(
    container: AppContainer,
    onOpenPlayer: (playerId: String) -> Unit,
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
            StepHeading(stringResource(R.string.history_title))
            HintText(stringResource(R.string.history_placeholder))
        }
    }
}
