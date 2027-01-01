package io.github.valnrys.teambayes.backup

import android.content.Context
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.valnrys.teambayes.AppContainer
import io.github.valnrys.teambayes.Tab
import io.github.valnrys.teambayes.TeamBayesApp
import io.github.valnrys.teambayes.data.PlayerGoals
import io.github.valnrys.teambayes.data.Score
import io.github.valnrys.teambayes.data.Selection
import io.github.valnrys.teambayes.data.Snapshot
import io.github.valnrys.teambayes.data.backup.BackupCodec
import io.github.valnrys.teambayes.data.backup.DecodeResult
import io.github.valnrys.teambayes.data.toEdit
import io.github.valnrys.teambayes.engine.Outcome
import io.github.valnrys.teambayes.inMemoryContainer
import io.github.valnrys.teambayes.tabTag
import io.github.valnrys.teambayes.ui.theme.TeamBayesTheme
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A backup written to a real file and restored from it, through the same code the file
 * picker's answer feeds ([BackupViewModel.backUpTo] and [BackupViewModel.restoreFrom] with
 * [ContentResolverDocuments]). The picker itself is the system's and isn't driven here; a
 * `file://` address in the app's cache folder stands in for the one it would return.
 */
@RunWith(AndroidJUnit4::class)
class BackupFileRoundTripTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val containers = mutableListOf<AppContainer>()
    private val work = File(context.cacheDir, "backup-round-trip-test")

    @Before fun clean() {
        work.deleteRecursively()
        work.mkdirs()
    }

    @After fun closeAll() {
        containers.forEach { it.database.close() }
        work.deleteRecursively()
    }

    private fun container() = inMemoryContainer().also { containers += it }

    private fun viewModel(container: AppContainer, safetyDir: String) = BackupViewModel(
        backup = container.backupRepository,
        games = container.gameRepository,
        safety = SafetyCopy(File(work, safetyDir)),
        documents = ContentResolverDocuments(context.contentResolver),
        clock = Instant::now,
        zone = ZoneId::systemDefault,
        exportedBy = "TeamBayes test",
    )

    private fun BackupViewModel.awaitIdle() = runBlocking {
        withTimeout(10_000) { while (state.value.busy) delay(20) }
        state.value
    }

    private val day = 24L * 60 * 60 * 1000

    /** Players ranked, one added later and deactivated, three games with one edited: as the app fills a phone. */
    private suspend fun fill(container: AppContainer) {
        val players = container.playerRepository
        val games = container.gameRepository
        players.addPlayersInOrder(listOf("Ottoline", "Bramwell", "Zephyra", "Perpetua"))
        val late = players.addPlayer("Augustina", 21.5)
        val ids = players.players.first().associate { it.name to it.id }
        val (o, b, z, p) = listOf("Ottoline", "Bramwell", "Zephyra", "Perpetua").map(ids::getValue)
        val start = System.currentTimeMillis() - 30 * day
        suspend fun finish(playedAt: Long, teamA: List<String>, teamB: List<String>, winner: Outcome, score: Score): String {
            games.savePending(playedAt, teamA, teamB, Selection.GENERATED)
            games.setGoals(teamA.first(), score.a)
            return games.finalise(winner, score.a, score.b)
        }
        val first = finish(start, listOf(o, b), listOf(z, p), Outcome.A_WINS, Score(2, 1))
        finish(start + 7 * day, listOf(o, z), listOf(b, p, late), Outcome.DRAW, Score(1, 1))
        finish(start + 7 * day, listOf(p), listOf(o), Outcome.B_WINS, Score(0, 3))
        games.updateFinalGame(
            games.getFinalGame(first)!!.toEdit().copy(
                teamA = listOf(PlayerGoals(o, 3), PlayerGoals(z, 0)),
                teamB = listOf(PlayerGoals(b, 0), PlayerGoals(p, 0)),
                score = Score(3, 0),
            ),
        )
        players.setActive(late, false)
    }

    private fun Snapshot.sorted() = copy(players = players.sortedBy { it.id })

    @Test
    fun aFileThatCantBeOpened_isReportedAsNotOpened_andLeftWhole() {
        val older = File(work, "older-backup.json")
        older.writeText("an older backup")
        older.setWritable(false)
        val documents = ContentResolverDocuments(context.contentResolver)
        try {
            documents.write(Uri.fromFile(older).toString(), "new".toByteArray())
            throw AssertionError("expected the write to fail")
        } catch (_: DocumentNotOpenedException) {
        }
        assertEquals("an older backup", older.readText())
        // A missing folder is the same: never opened.
        try {
            documents.write(Uri.fromFile(File(work, "no-such-folder/x.json")).toString(), "new".toByteArray())
            throw AssertionError("expected the write to fail")
        } catch (_: DocumentNotOpenedException) {
        }
    }

    @Test
    fun aBackupFile_restoresIdenticalPlayersGamesAndRatings_onAnotherPhone() = runBlocking {
        val phone = container()
        fill(phone)
        val file = File(work, "teambayes-backup.json")
        // A longer file already there: saving over it must leave no old tail behind.
        file.writeText("x".repeat(2 * 1024 * 1024))
        val address = Uri.fromFile(file).toString()

        val saving = viewModel(phone, "phone")
        saving.backUpTo(address)
        assertEquals(BackupOutcome.Saved(players = 5, games = 3), saving.awaitIdle().outcome)
        assertTrue(BackupCodec.decodeBytes(file.readBytes(), Instant.now()) is DecodeResult.Ok)

        val other = container()
        val restoring = viewModel(other, "other")
        restoring.restoreFrom(address)
        val question = restoring.awaitIdle().restoreQuestion!!
        assertEquals(5, question.summary.players)
        assertEquals(3, question.summary.games)
        assertEquals(0, question.phonePlayers)
        restoring.confirmRestore()
        assertEquals(BackupOutcome.Restored(players = 5, games = 3), restoring.awaitIdle().outcome)

        assertEquals(phone.backupRepository.snapshot().sorted(), other.backupRepository.snapshot().sorted())
        assertEquals(phone.ratingsRepository.ratings.first(), other.ratingsRepository.ratings.first())
        // Nothing was on the other phone, so there's no copy to undo to.
        assertTrue(!File(work, "other/${SafetyCopy.FILE_NAME}").exists())
    }

    @Test
    fun restoringOverData_keepsACopy_andUndoPutsItBack() = runBlocking {
        val source = container()
        fill(source)
        val file = File(work, "backup.json")
        val address = Uri.fromFile(file).toString()
        viewModel(source, "source").apply { backUpTo(address) }.awaitIdle()

        val phone = container()
        phone.playerRepository.addPlayersInOrder(listOf("Kazimir", "Bramwell"))
        val before = phone.backupRepository.snapshot().sorted()
        val vm = viewModel(phone, "phone")
        vm.restoreFrom(address)
        assertEquals(2, vm.awaitIdle().restoreQuestion!!.phonePlayers)
        vm.confirmRestore()
        assertEquals(BackupOutcome.Restored(5, 3), vm.awaitIdle().outcome)
        assertTrue(File(work, "phone/${SafetyCopy.FILE_NAME}").isFile)

        vm.askUndo()
        assertEquals(2, vm.awaitIdle().undoQuestion!!.players)
        vm.confirmUndo()
        assertEquals(BackupOutcome.Undone(2, 0), vm.awaitIdle().outcome)
        assertEquals(before, phone.backupRepository.snapshot().sorted())
    }

    /** Amendment E: restoring on a fresh install takes the app past first run. */
    @Test
    fun restoringOnFirstRun_goesOnToTheTabs() {
        val source = container()
        runBlocking { fill(source) }
        val file = File(work, "first-run.json")
        val address = Uri.fromFile(file).toString()
        viewModel(source, "source").apply { backUpTo(address) }.awaitIdle()

        val fresh = container()
        // The page asks the activity for its ViewModel; this one is there first, on the test's files.
        val vm = ViewModelProvider(
            composeRule.activity,
            viewModelFactory { initializer { viewModel(fresh, "fresh") } },
        )[BackupViewModel::class.java]
        composeRule.setContent { TeamBayesTheme { TeamBayesApp(fresh) } }

        composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText("Restore from a backup").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithText("Restore from a backup").performClick()
        composeRule.onNodeWithTag(BACKUP_PAGE_TAG).assertExists()

        // What the open picker would hand over.
        composeRule.runOnUiThread { vm.restoreFrom(address) }
        composeRule.waitUntil(10_000) { composeRule.onAllNodesWithText("Restore this backup?").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithText("There's nothing on this phone yet, so nothing will be replaced.").assertExists()
        composeRule.onNodeWithText("Restore").performClick()
        composeRule.waitUntil(10_000) { composeRule.onAllNodesWithText("Continue →").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithText("Restored 5 players and 3 games.").assertExists()
        composeRule.onNodeWithText("Continue →").performClick()

        composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText("Who's playing?").fetchSemanticsNodes().isNotEmpty() }
        Tab.entries.forEach { composeRule.onNodeWithTag(tabTag(it)).assertExists() }
    }
}
