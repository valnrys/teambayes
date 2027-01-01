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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.valnrys.teambayes.AppContainer
import io.github.valnrys.teambayes.R
import io.github.valnrys.teambayes.Tab
import io.github.valnrys.teambayes.matchday.PlacementSheet
import io.github.valnrys.teambayes.ui.NoticeEffect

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
 *   the page's back button), after closing it. If the page was opened from another tab,
 *   the shell goes back to that tab; otherwise it does nothing and the list shows.
 * @param returnTo the tab the detail page's back button leads to, if it was opened from
 *   another tab; `null` means the Players list. The button is labelled for it ("← Rankings").
 * @param showListRequest the Players tab was tapped again while showing: close any open
 *   detail page (and rename) and show the list, then call [onShowListRequestHandled].
 */
@Composable
fun PlayersRoute(
    container: AppContainer,
    openPlayerRequest: String?,
    onOpenPlayerRequestHandled: () -> Unit,
    onLeavePlayerDetail: () -> Unit,
    modifier: Modifier = Modifier,
    returnTo: Tab? = null,
    showListRequest: Boolean = false,
    onShowListRequestHandled: () -> Unit = {},
    onOpenBackup: (() -> Unit)? = null,
    viewModel: PlayersViewModel = viewModel(factory = PlayersViewModel.factory(container)),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    // A request from another tab. A player who no longer exists opens nothing; the
    // ViewModel then asks to leave (below), so the shell sends the user back where they were.
    var actedOn by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(openPlayerRequest) {
        val request = openPlayerRequest
        if (request == null) {
            actedOn = null
        } else {
            viewModel.openDetail(request)
            actedOn = request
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
    // The Players tab tapped again: back to the list. The shell has already forgotten
    // any tab to return to, so the shell isn't told the page closed.
    LaunchedEffect(showListRequest) {
        if (showListRequest) {
            viewModel.cancelRename()
            viewModel.closeDetail()
            onShowListRequestHandled()
        }
    }

    val leave = {
        viewModel.closeDetail()
        onLeavePlayerDetail()
    }
    // Registered after the shell's own handler, so these win while they're on. Back first
    // closes an open rename field without saving (rather than the shell switching tab and
    // leaving the field behind), then a detail page.
    BackHandler(enabled = state.detailOpen, onBack = leave)
    BackHandler(enabled = state.renaming != null && !state.detailOpen, onBack = viewModel::cancelRename)

    // Until the request above has run (effects run after the first frame), draw the
    // requested player's page, still loading, not whichever player's page was open before:
    // otherwise that one flashes for a frame.
    val pending = openPlayerRequest?.takeIf { it != actedOn && it != state.openId }
    val shown = if (pending == null) state else state.copy(openId = pending, detail = null, renaming = null)

    val backLabel = returnTo?.takeIf { it != Tab.PLAYERS }
        ?.let { stringResource(R.string.players_back_to, stringResource(it.label)) }
        ?: stringResource(R.string.players_back_to_list)
    PlayersScreen(state = shown, actions = viewModel, onLeaveDetail = leave, backLabel = backLabel, modifier = modifier, onOpenBackup = onOpenBackup)
}

/**
 * The Players tab's screen: the list, or one player's page when [PlayersUiState.openId]
 * is set, with the snackbar, "Where do they fit?" sheet and delete question on top.
 * Stateless: it draws [state] and reports taps through [actions].
 *
 * @param onLeaveDetail the page's back button: close the page *and* tell the shell (the Route does both).
 * @param backLabel what the page's back button says: "← Players", or the tab it returns to.
 */
@Composable
fun PlayersScreen(
    state: PlayersUiState,
    actions: PlayersActions,
    modifier: Modifier = Modifier,
    onLeaveDetail: () -> Unit = actions::closeDetail,
    backLabel: String = stringResource(R.string.players_back_to_list),
    onOpenBackup: (() -> Unit)? = null,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    // Shows each new notice once, even if the organiser switches tab while it's up.
    NoticeEffect(state.notice, snackbarHostState, actions::noticeShown, actions::noticeAction)

    // The list and a player's page each keep their remembered state (the list's scroll
    // position) while the other shows.
    val pages = rememberSaveableStateHolder()
    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        when {
            state.loading -> Unit // A flash of an empty list would be worse than a blank moment.
            state.detailOpen -> pages.SaveableStateProvider("detail") {
                PlayerDetailPage(state, innerPadding, backLabel = backLabel, onBack = onLeaveDetail)
            }
            else -> pages.SaveableStateProvider("list") { PlayerList(state, actions, innerPadding, onOpenBackup) }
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
