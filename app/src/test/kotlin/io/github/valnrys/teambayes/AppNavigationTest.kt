package io.github.valnrys.teambayes

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The tab rules in [AppNavigation], on the laptop. */
class AppNavigationTest {

    @Test
    fun startsOnMatchDay_whereBackIsLeftToTheScreen() {
        val nav = AppNavigation()
        assertEquals(Tab.MATCH_DAY, nav.tab)
        assertFalse(nav.handlesBack)
    }

    @Test
    fun backFromAnyOtherTab_goesToMatchDay() {
        Tab.entries.filter { it != Tab.MATCH_DAY }.forEach { tab ->
            val nav = AppNavigation()
            nav.selectTab(tab)
            assertTrue(nav.handlesBack)
            nav.back()
            assertEquals(Tab.MATCH_DAY, nav.tab)
        }
    }

    @Test
    fun openingAPlayerFromRankings_andLeavingTheirPage_returnsToRankings() {
        val nav = AppNavigation()
        nav.selectTab(Tab.RANKINGS)
        nav.openPlayer("p1")
        assertEquals(Tab.PLAYERS, nav.tab)
        assertEquals("p1", nav.openPlayerRequest)

        nav.openPlayerRequestHandled()
        assertNull(nav.openPlayerRequest)
        nav.leftPlayerDetail()
        assertEquals(Tab.RANKINGS, nav.tab)

        // Only once: a later detail page opened on the Players tab itself stays there.
        nav.selectTab(Tab.PLAYERS)
        nav.leftPlayerDetail()
        assertEquals(Tab.PLAYERS, nav.tab)
    }

    @Test
    fun choosingATabByHand_forgetsWhereToReturnTo() {
        val nav = AppNavigation()
        nav.selectTab(Tab.HISTORY)
        nav.openPlayer("p1")
        nav.selectTab(Tab.RANKINGS)
        nav.selectTab(Tab.PLAYERS)
        nav.leftPlayerDetail()
        assertEquals(Tab.PLAYERS, nav.tab)
    }

    @Test
    fun openingAPlayer_remembersWhereTheBackButtonLeads() {
        val nav = AppNavigation(tab = Tab.RANKINGS)
        nav.openPlayer("p1")
        assertEquals(Tab.RANKINGS, nav.returnTab)
    }

    @Test
    fun tappingPlayersWhileOnPlayers_asksForTheListAndForgetsTheWayBack() {
        val nav = AppNavigation(tab = Tab.RANKINGS)
        nav.openPlayer("p1")
        nav.openPlayerRequestHandled()
        nav.selectTab(Tab.PLAYERS)
        assertTrue(nav.showPlayerListRequest)
        assertNull(nav.returnTab)
        nav.showPlayerListHandled()
        assertFalse(nav.showPlayerListRequest)
        assertEquals(Tab.PLAYERS, nav.tab)
    }

    @Test
    fun aPlayerRequestNotYetActedOn_isDroppedByATabTap() {
        val nav = AppNavigation(tab = Tab.RANKINGS)
        nav.openPlayer("p1")
        nav.selectTab(Tab.HISTORY) // before the Players tab got to it
        assertNull(nav.openPlayerRequest)
        nav.selectTab(Tab.PLAYERS)
        assertNull("A later tap on Players must show the list, not p1", nav.openPlayerRequest)
    }

    @Test
    fun aListRequestNotYetActedOn_isDroppedOnLeavingPlayers() {
        val nav = AppNavigation(tab = Tab.PLAYERS)
        nav.selectTab(Tab.PLAYERS)
        assertTrue(nav.showPlayerListRequest)
        nav.selectTab(Tab.RANKINGS)
        assertFalse(nav.showPlayerListRequest)
    }

    @Test
    fun openingAPlayer_cancelsAListRequest() {
        val nav = AppNavigation(tab = Tab.PLAYERS)
        nav.selectTab(Tab.PLAYERS)
        nav.openPlayer("p1")
        assertFalse(nav.showPlayerListRequest)
        assertEquals("p1", nav.openPlayerRequest)
    }

    @Test
    fun tappingPlayersFromAnotherTab_isNotAReselect() {
        val nav = AppNavigation(tab = Tab.RANKINGS)
        nav.selectTab(Tab.PLAYERS)
        assertFalse(nav.showPlayerListRequest)
    }

    @Test
    fun openingAPlayerFromThePlayersTab_hasNothingToReturnTo() {
        val nav = AppNavigation(tab = Tab.PLAYERS)
        nav.openPlayer("p1")
        nav.leftPlayerDetail()
        assertEquals(Tab.PLAYERS, nav.tab)
    }

    @Test
    fun savesAndRestoresEverything_forRotationAndProcessDeath() {
        val nav = AppNavigation()
        nav.selectTab(Tab.HISTORY)
        nav.openPlayer("p1")

        val saved = with(AppNavigation.Saver) { SaverScope { true }.save(nav) }!!
        val restored = AppNavigation.Saver.restore(saved)!!
        assertEquals(Tab.PLAYERS, restored.tab)
        assertEquals("p1", restored.openPlayerRequest)
        restored.leftPlayerDetail()
        assertEquals(Tab.HISTORY, restored.tab)
    }
}
