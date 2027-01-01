package io.github.valnrys.teambayes

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import io.github.valnrys.teambayes.backup.BackupRoute
import io.github.valnrys.teambayes.backup.rememberBackupPage
import io.github.valnrys.teambayes.history.HistoryRoute
import io.github.valnrys.teambayes.matchday.MatchDayRoute
import io.github.valnrys.teambayes.players.PlayersRoute
import io.github.valnrys.teambayes.rankings.RankingsRoute

/** The four tabs on the bottom bar, in the original web version's order. */
enum class Tab(@param:StringRes val label: Int, @param:DrawableRes val icon: Int) {
    MATCH_DAY(R.string.tab_match_day, R.drawable.ic_tab_match_day),
    RANKINGS(R.string.tab_rankings, R.drawable.ic_tab_rankings),
    PLAYERS(R.string.tab_players, R.drawable.ic_tab_players),
    HISTORY(R.string.tab_history, R.drawable.ic_tab_history),
}

/** Lets tests find a tab's button on the bottom bar. */
fun tabTag(tab: Tab) = "tab-${tab.name.lowercase()}"

/**
 * Which tab is showing, and the one cross-tab request the app has: "open this player's
 * detail page" from Rankings or History.
 *
 * A plain class with Compose state, rather than a navigation library's back stack: the
 * rules fit in a few lines and are tested on the laptop (`AppNavigationTest`). Kept
 * through rotation and process death by [rememberAppNavigation].
 *
 * **Back.** From any tab but Match day, the back gesture goes to Match day; on Match day
 * it leaves the app (or goes back a match-day step). A tab with its own inner page, like
 * a player's detail, handles back itself first.
 *
 * **Opening a player from another tab** switches to Players with [openPlayerRequest] set
 * and remembers where it came from. When the detail page closes, the Players screen calls
 * [leftPlayerDetail] and the app goes back to that tab, so back from a player opened on
 * Rankings lands on Rankings, as the browser's back does in the original web version.
 */
@Stable
class AppNavigation(
    tab: Tab = Tab.MATCH_DAY,
    openPlayerRequest: String? = null,
    returnTab: Tab? = null,
    showPlayerListRequest: Boolean = false,
) {

    /** The tab showing. */
    var tab by mutableStateOf(tab)
        private set

    /** A player whose detail page the Players tab should open, until it says it has. */
    var openPlayerRequest by mutableStateOf(openPlayerRequest)
        private set

    /**
     * The tab a player's detail page was opened from, to go back to when it closes, or
     * `null`. The page's back button is labelled with it.
     */
    var returnTab by mutableStateOf(returnTab)
        private set

    /**
     * The Players tab was tapped while already showing: it should close any detail page
     * and show its list, then call [showPlayerListHandled].
     */
    var showPlayerListRequest by mutableStateOf(showPlayerListRequest)
        private set

    /** True when the back gesture should be the app's: any tab but Match day. */
    val handlesBack: Boolean get() = tab != Tab.MATCH_DAY

    /**
     * A tap on the bottom bar. Forgets any tab to return to: the organiser chose where to go.
     *
     * Tapping Players while it's already showing goes back to its list, closing a player's
     * page, as tapping the current tab does in most apps. (Otherwise the page would stay
     * open but its back button would have lost the tab it promised to return to.)
     */
    fun selectTab(tab: Tab) {
        // Only a reselect of Players asks for its list; going anywhere else drops an unused ask.
        showPlayerListRequest = tab == Tab.PLAYERS && this.tab == Tab.PLAYERS
        // A player request not yet acted on is dropped too, so it can't open a page
        // later, on some unrelated tap of Players.
        openPlayerRequest = null
        returnTab = null
        this.tab = tab
    }

    /** The Players tab has shown its list after [showPlayerListRequest]. */
    fun showPlayerListHandled() {
        showPlayerListRequest = false
    }

    /** Opens player [playerId]'s detail page on the Players tab, from whichever tab is showing. */
    fun openPlayer(playerId: String) {
        returnTab = tab.takeIf { it != Tab.PLAYERS }
        openPlayerRequest = playerId
        showPlayerListRequest = false // the page wins over a list asked for a moment ago
        tab = Tab.PLAYERS
    }

    /** The Players tab has opened [openPlayerRequest]. */
    fun openPlayerRequestHandled() {
        openPlayerRequest = null
    }

    /** The Players tab's detail page has closed: back to the tab it was opened from, if any. */
    fun leftPlayerDetail() {
        val back = returnTab ?: return
        returnTab = null
        if (tab == Tab.PLAYERS) tab = back
    }

    /** The back gesture, when [handlesBack]: to Match day. */
    fun back() = selectTab(Tab.MATCH_DAY)

    companion object {
        /** Saves the four values as strings, which any saved-state bundle can hold. */
        val Saver = listSaver<AppNavigation, String?>(
            save = { listOf(it.tab.name, it.openPlayerRequest, it.returnTab?.name, it.showPlayerListRequest.toString()) },
            restore = { (tab, request, returnTab, showList) ->
                AppNavigation(Tab.valueOf(tab!!), request, returnTab?.let(Tab::valueOf), showList.toBoolean())
            },
        )
    }
}

/** An [AppNavigation] that survives rotation and Android closing the app in the background. */
@Composable
fun rememberAppNavigation(): AppNavigation = rememberSaveable(saver = AppNavigation.Saver) { AppNavigation() }

/**
 * The app after first run: one tab at a time above a bottom navigation bar.
 *
 * **Each tab keeps its state.** The tabs' ViewModels belong to the activity, so they live
 * while you're on another tab and through rotation (that's where a half-typed name lives).
 * What a screen keeps in `rememberSaveable` (a scroll position, say) is kept per tab by a
 * [rememberSaveableStateHolder], which saves it as the tab leaves the screen and restores
 * it when the tab comes back.
 *
 * **Insets.** The bar pads itself clear of the phone's navigation bar. The tab's content is
 * padded above the bar and told those insets are used up (`consumeWindowInsets`), so a
 * screen's own `Scaffold(contentWindowInsets = WindowInsets.safeDrawing)` adds only what
 * is left: the status bar at the top, and the keyboard's excess. Match day's pinned
 * footers therefore sit just above the bar.
 *
 * **While the keyboard is open the bar hides**, as match day's footers do, so a short
 * screen isn't squeezed to a sliver while typing. It comes back when the keyboard closes.
 */
@OptIn(ExperimentalLayoutApi::class) // isImeVisible
@Composable
fun AppShell(container: AppContainer, navigation: AppNavigation = rememberAppNavigation()) {
    // Declared before the tabs, so a tab's own BackHandler (a match-day step, a player's
    // detail page) is newer and gets the gesture first.
    BackHandler(enabled = navigation.handlesBack, onBack = navigation::back)

    val tabStates = rememberSaveableStateHolder()
    val backupPage = rememberBackupPage(navigation)
    // The Players tab shows either its list or the Back up & restore page. Each keeps its
    // remembered state (the list's scroll position) while the other shows.
    val playersPages = rememberSaveableStateHolder()
    Scaffold(
        // The bar handles the bottom inset and each tab's own Scaffold the rest.
        contentWindowInsets = WindowInsets(0),
        bottomBar = {
            if (!WindowInsets.isImeVisible) {
                AppNavigationBar(selected = navigation.tab, onSelect = navigation::selectTab)
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding),
        ) {
            val tab = navigation.tab
            tabStates.SaveableStateProvider(tab.name) {
                when (tab) {
                    Tab.MATCH_DAY -> MatchDayRoute(
                        container = container,
                        onViewRankings = { navigation.selectTab(Tab.RANKINGS) },
                    )
                    Tab.RANKINGS -> RankingsRoute(container = container, onOpenPlayer = navigation::openPlayer)
                    Tab.PLAYERS -> playersPages.SaveableStateProvider(if (backupPage.isOpen) "backup" else "players") {
                        if (backupPage.isOpen) {
                            BackupRoute(container = container, onClose = backupPage::close)
                        } else {
                            PlayersRoute(
                                container = container,
                                openPlayerRequest = navigation.openPlayerRequest,
                                onOpenPlayerRequestHandled = navigation::openPlayerRequestHandled,
                                onLeavePlayerDetail = navigation::leftPlayerDetail,
                                returnTo = navigation.returnTab,
                                showListRequest = navigation.showPlayerListRequest,
                                onShowListRequestHandled = navigation::showPlayerListHandled,
                                onOpenBackup = backupPage::open,
                            )
                        }
                    }
                    Tab.HISTORY -> HistoryRoute(container = container, onOpenPlayer = navigation::openPlayer)
                }
            }
        }
    }
}

/**
 * The Material 3 bottom bar. Each item is announced by TalkBack as a tab with its label
 * and whether it's selected; the icons are decoration, so they have no description.
 */
@Composable
private fun AppNavigationBar(selected: Tab, onSelect: (Tab) -> Unit) {
    NavigationBar {
        Tab.entries.forEach { tab ->
            NavigationBarItem(
                selected = tab == selected,
                onClick = { onSelect(tab) },
                icon = { Icon(painterResource(tab.icon), contentDescription = null) },
                // Ellipsis rather than a hard cut when large text doesn't fit a quarter of the bar.
                label = { Text(stringResource(tab.label), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.testTag(tabTag(tab)),
            )
        }
    }
}
