package io.github.valnrys.teambayes.players

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.valnrys.teambayes.AppContainer
import io.github.valnrys.teambayes.matchday.PlacementSheet

/**
 * The Players tab: every player, with add, rename, deactivate or reactivate, and delete
 * (only for someone who has never played), and a detail page per player with their
 * record and rating chart.
 *
 * This is the only function that knows about the ViewModel; what's drawn is in
 * [PlayersScreen], which takes plain values so previews and tests can drive it.
 *
 * @param container the app's repositories, for [PlayersViewModel.factory]. The ViewModel
 *   is activity-scoped, so it lives while another tab shows.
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
    viewModel: PlayersViewModel = viewModel(factory = PlayersViewModel.factory(container)),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    // A request from another tab. A player who no longer exists opens nothing; the
    // ViewModel then asks to leave (below), so the shell sends the user back where they were.
    LaunchedEffect(openPlayerRequest) {
        openPlayerRequest?.let {
            viewModel.openDetail(it)
            onOpenPlayerRequestHandled()
        }
    }
    // The open player was deleted (or the request named someone who doesn't exist).
    LaunchedEffect(state.leaveDetail) {
        if (state.leaveDetail) {
            viewModel.leftDetail()
            onLeavePlayerDetail()
        }
    }

    val leave = {
        viewModel.closeDetail()
        onLeavePlayerDetail()
    }
    // Registered after the shell's own handler, so this wins while a page is open. Off on
    // the list, so back then behaves as the shell says.
    BackHandler(enabled = state.detailOpen, onBack = leave)

    PlayersScreen(state = state, actions = viewModel, onLeaveDetail = leave, modifier = modifier)
}

/**
 * The Players tab's screen: the list, or one player's page when [PlayersUiState.openId]
 * is set, with the snackbar, "Where do they fit?" sheet and delete question on top.
 * Stateless: it draws [state] and reports taps through [actions].
 *
 * @param onLeaveDetail "← Players": close the page *and* tell the shell (the Route does both).
 */
@Composable
fun PlayersScreen(
    state: PlayersUiState,
    actions: PlayersActions,
    modifier: Modifier = Modifier,
    onLeaveDetail: () -> Unit = actions::closeDetail,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val notice = state.notice?.let { n ->
        if (n.argument != null) stringResource(n.message, n.argument) else stringResource(n.message)
    }
    // Runs whenever a new notice arrives: show it, then tell the ViewModel it's been shown.
    LaunchedEffect(notice) {
        if (notice != null) {
            snackbarHostState.showSnackbar(notice)
            actions.noticeShown()
        }
    }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        when {
            state.loading -> Unit // A flash of an empty list would be worse than a blank moment.
            state.detailOpen -> PlayerDetailPage(state, innerPadding, onBack = onLeaveDetail)
            else -> PlayerList(state, actions, innerPadding)
        }
    }

    state.placing?.let {
        PlacementSheet(
            ranking = state.ranking,
            placing = it,
            onMove = actions::moveNewPlayer,
            onSave = actions::saveNewPlayer,
            onCancel = actions::cancelNewPlayer,
        )
    }
    state.deletePrompt?.let { DeleteDialog(it, actions) }
}
