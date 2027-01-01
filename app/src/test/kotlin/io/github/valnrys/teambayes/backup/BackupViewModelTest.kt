package io.github.valnrys.teambayes.backup

import io.github.valnrys.teambayes.R
import io.github.valnrys.teambayes.data.BackupRepository
import io.github.valnrys.teambayes.data.FinalGame
import io.github.valnrys.teambayes.data.GameSource
import io.github.valnrys.teambayes.data.PendingGame
import io.github.valnrys.teambayes.data.PlayerGoals
import io.github.valnrys.teambayes.data.Score
import io.github.valnrys.teambayes.data.Selection
import io.github.valnrys.teambayes.data.Snapshot
import io.github.valnrys.teambayes.data.StoredPlayer
import io.github.valnrys.teambayes.data.backup.BackupCodec
import io.github.valnrys.teambayes.data.backup.BackupProblem
import io.github.valnrys.teambayes.data.backup.DecodeResult
import io.github.valnrys.teambayes.data.backup.ExportResult
import io.github.valnrys.teambayes.data.backup.GameReason
import io.github.valnrys.teambayes.engine.Outcome
import io.github.valnrys.teambayes.fakes.InMemoryBackupRepository
import io.github.valnrys.teambayes.fakes.InMemoryGameRepository
import io.github.valnrys.teambayes.fakes.InMemoryPlayerRepository
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.sync.withLock
import org.junit.After
import org.junit.Assert.assertArrayEquals
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private val NOW: Instant = Instant.parse("2027-01-01T12:00:00Z")
private val LONDON: ZoneId = ZoneId.of("Europe/London")

/** A time in late 2026, [minutes] after a fixed start: valid in any backup. */
private fun at(minutes: Long): Long = Instant.parse("2026-11-17T19:00:00Z").toEpochMilli() + minutes * 60_000

private fun person(id: String, name: String = id.removePrefix("p-").replaceFirstChar(Char::uppercase), created: Long = 0) =
    StoredPlayer(id = id, name = name, active = true, startingMu = 25.0, createdAt = at(created))

private fun game(id: String, a: List<String>, b: List<String>, day: Long, score: Score? = Score(1, 0)) = FinalGame(
    id = id,
    playedAt = at(day * 24 * 60),
    createdAt = at(day * 24 * 60 + 1),
    selection = if (score == null) Selection.UNKNOWN else Selection.GENERATED,
    source = if (score == null) GameSource.IMPORT else GameSource.APP,
    outcome = Outcome.A_WINS,
    score = score,
    teamA = a.map { PlayerGoals(it, 0) },
    teamB = b.map { PlayerGoals(it, 0) },
)

/** What's on the phone at the start of most tests: 2 players, 1 game. */
private val onPhone = Snapshot(
    players = listOf(person("p-ottoline", created = 0), person("p-bramwell", created = 1)),
    games = listOf(game("g-phone", listOf("p-ottoline"), listOf("p-bramwell"), day = 1)),
)

/** The backup the tests restore: 3 players, 2 games over two days, one without a score. */
private val inFile = Snapshot(
    players = listOf(person("p-perpetua", created = 0), person("p-kazimir", created = 1), person("p-zephyra", created = 2)),
    games = listOf(
        game("g-1", listOf("p-perpetua"), listOf("p-kazimir"), day = 2, score = null),
        game("g-2", listOf("p-zephyra"), listOf("p-kazimir", "p-perpetua"), day = 5),
    ),
)

private fun fileOf(snapshot: Snapshot): ByteArray =
    BackupCodec.encode(snapshot, NOW.minusSeconds(3600), LONDON, "TeamBayes test").toByteArray(Charsets.UTF_8)

/** Picked files in memory, by address. */
private class FakeDocuments : BackupDocuments {
    val files = mutableMapOf<String, ByteArray>()
    var failWrite: Exception? = null
    var failRead: Exception? = null
    var tooBig = false
    var writes = 0
    var failDelete = false
    var failOpen = false
    val deleted = mutableListOf<String>()

    override fun write(document: String, bytes: ByteArray) {
        if (failOpen) throw DocumentNotOpenedException(SecurityException("revoked"))
        writes++
        failWrite?.let { throw it }
        files[document] = bytes
    }

    override fun delete(document: String): Boolean {
        if (failDelete) throw IOException("can't delete")
        deleted += document
        files.remove(document)
        return true
    }

    override fun read(document: String): ByteArray? {
        failRead?.let { throw it }
        if (tooBig) return null
        return files[document] ?: throw FileNotFoundException(document)
    }
}

/**
 * An io dispatcher that runs nothing until the test says: [step] runs the oldest waiting
 * task. Every switch to io is then a pause the test can look at.
 */
class Stepper : kotlinx.coroutines.CoroutineDispatcher() {
    private val waiting = ArrayDeque<Runnable>()

    override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
        waiting.addLast(block)
    }

    /** Runs one waiting task; false if none was waiting. */
    fun step(): Boolean {
        val next = waiting.removeFirstOrNull() ?: return false
        next.run()
        return true
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class BackupViewModelTest {
    @get:Rule val temp = TemporaryFolder()

    private val dispatcher = UnconfinedTestDispatcher()
    private val documents = FakeDocuments()
    private lateinit var players: InMemoryPlayerRepository
    private lateinit var games: InMemoryGameRepository
    private lateinit var backup: InMemoryBackupRepository
    private lateinit var safetyDir: File

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        safetyDir = File(temp.root, "backup")
        phoneHolds(onPhone)
    }

    @After fun tearDown() = Dispatchers.resetMain()

    private fun phoneHolds(snapshot: Snapshot) {
        games = InMemoryGameRepository(finalGames = snapshot.games)
        players = InMemoryPlayerRepository(snapshot.players, games = games)
        backup = InMemoryBackupRepository(players, games)
    }

    /** What's on the phone, with a player given 150 goals: the repository holds it, a backup can't. */
    private fun overNinetyNineGoals(): Snapshot {
        val game = onPhone.games.single()
        return onPhone.copy(games = listOf(game.copy(teamA = game.teamA.map { it.copy(goals = 150) })))
    }

    @Test fun backUp_aGameSavedAfterTheClockWasPutBack_stillBacksUp() {
        // A game saved, then the phone's clock put back by more than a day.
        val game = onPhone.games.single()
        phoneHolds(onPhone.copy(games = listOf(game.copy(createdAt = NOW.toEpochMilli() + 3 * 24 * 60 * 60 * 1000L))))
        val vm = viewModel()
        vm.prepareBackUp()
        vm.backUpTo("content://out")
        assertEquals(BackupOutcome.Saved(2, 1), vm.state.value.outcome)
        assertTrue(BackupCodec.decodeBytes(documents.files.getValue("content://out"), NOW) is DecodeResult.Ok)
    }

    /** The process's one safety copy: every ViewModel in a test shares it, and its lock, as in the app. */
    private var sharedSafety: SafetyCopy? = null
    private fun safety() = sharedSafety ?: SafetyCopy(safetyDir, dispatcher).also { sharedSafety = it }

    private fun viewModel() = BackupViewModel(
        backup = backup,
        games = games,
        safety = safety(),
        documents = documents,
        clock = { NOW },
        zone = { LONDON },
        exportedBy = "TeamBayes test",
        io = dispatcher,
    ).also { it.pageOpened() }

    private fun phoneNow() = Snapshot(players.storedNow().sortedBy { it.createdAt }, games.finalGames.value)

    private fun safetyCopyText(): String? = File(safetyDir, SafetyCopy.FILE_NAME).takeIf { it.isFile }?.readText()

    /** Picks [snapshot]'s file and answers yes. */
    private fun BackupViewModel.restore(snapshot: Snapshot = inFile) {
        documents.files["content://picked"] = fileOf(snapshot)
        restoreFrom("content://picked")
        confirmRestore()
    }

    // --- Back up ---

    @Test fun backUp_checksFirst_thenOpensThePicker_andWritesTheSameBytes() {
        val vm = viewModel()
        vm.prepareBackUp()
        assertEquals("teambayes-backup-2027-01-01.json", vm.state.value.savePickerName)
        assertNull(vm.state.value.work)
        vm.savePickerOpened()
        assertNull(vm.state.value.savePickerName)
        val expected = BackupCodec.export(phoneNow(), NOW, LONDON, "TeamBayes test") as ExportResult.Ready

        // Whatever changes while the picker is open, the checked bytes are what's written.
        backup.failSnapshot = true
        vm.backUpTo("content://out")
        assertEquals(BackupOutcome.Saved(players = 2, games = 1), vm.state.value.outcome)
        assertArrayEquals(expected.bytes, documents.files.getValue("content://out"))
    }

    @Test fun backUp_withAnUnfinishedGame_saysItIsNotInTheFile() {
        games.seedPending(PendingGame("g-pending", at(10), at(10), Selection.GENERATED, listOf(PlayerGoals("p-ottoline", 0)), listOf(PlayerGoals("p-bramwell", 0)), null))
        val vm = viewModel()
        vm.prepareBackUp()
        vm.savePickerOpened()
        vm.backUpTo("content://out")
        assertEquals(BackupOutcome.Saved(players = 2, games = 1, unfinishedLeftOut = true), vm.state.value.outcome)
    }

    @Test fun backUp_withNoUnfinishedGame_saysNothingExtra() {
        val vm = viewModel()
        vm.prepareBackUp()
        vm.savePickerOpened()
        vm.backUpTo("content://out")
        assertEquals(false, (vm.state.value.outcome as BackupOutcome.Saved).unfinishedLeftOut)
    }

    @Test fun backUp_aRefusal_isFoundBeforeThePickerOpens_soNoFileIsMade() {
        phoneHolds(overNinetyNineGoals())
        val vm = viewModel()
        vm.prepareBackUp()
        assertNull("The picker never opens", vm.state.value.savePickerName)
        val outcome = vm.state.value.outcome
        assertTrue("$outcome", outcome is BackupOutcome.CantBackUp)
        assertEquals(GameReason.BAD_GOALS, ((outcome as BackupOutcome.CantBackUp).problem as BackupProblem.BadGame).reason)
        assertEquals(0, documents.writes)
        // Tapping again is allowed (nothing is left "picking").
        vm.prepareBackUp()
        assertTrue(vm.state.value.outcome is BackupOutcome.CantBackUp)
    }

    @Test fun backUp_aFailedWrite_deletesThePickedFile_orSaysPartOfOneMayBeLeft() {
        documents.failWrite = IOException("disk full")
        var vm = viewModel()
        vm.prepareBackUp()
        vm.backUpTo("content://out")
        assertEquals(BackupOutcome.SaveFailed, vm.state.value.outcome)
        assertEquals(listOf("content://out"), documents.deleted)

        documents.failDelete = true
        vm = viewModel()
        vm.prepareBackUp()
        vm.backUpTo("content://out")
        assertEquals(BackupOutcome.SaveFailedFileLeft, vm.state.value.outcome)
        assertTrue(BackupOutcome.SaveFailedFileLeft.isProblem)
    }

    @Test fun backUp_aFileThatCantBeOpened_isLeftAlone_soAnOlderBackupChosenToSaveOverSurvives() {
        documents.files["content://older"] = "an older backup".toByteArray()
        documents.failOpen = true
        val vm = viewModel()
        vm.prepareBackUp()
        vm.backUpTo("content://older")
        assertEquals(BackupOutcome.SaveNotOpened, vm.state.value.outcome)
        assertEquals(R.string.backup_save_not_opened, (BackupOutcome.SaveNotOpened.sentence { "" } as Words.Text).id)
        assertTrue(BackupOutcome.SaveNotOpened.isProblem)
        assertTrue(documents.deleted.isEmpty())
        assertEquals("an older backup", String(documents.files.getValue("content://older")))
    }

    @Test fun backUp_aWriteThatFailsAfterOpening_deletesTheFile() {
        documents.files["content://older"] = "an older backup".toByteArray()
        documents.failWrite = IOException("disk full")
        val vm = viewModel()
        vm.prepareBackUp()
        vm.backUpTo("content://older")
        assertEquals(BackupOutcome.SaveFailed, vm.state.value.outcome)
        assertEquals(listOf("content://older"), documents.deleted)
    }

    @Test fun backUp_afterTheAppWasClosed_aRefusal_leavesANeverOpenedOlderBackupAlone() {
        phoneHolds(overNinetyNineGoals())
        documents.files["content://older"] = "an older backup".toByteArray()
        val vm = viewModel()
        vm.backUpTo("content://older")
        val outcome = vm.state.value.outcome as BackupOutcome.CantBackUp
        assertTrue("The picker may have left an empty file", outcome.fileLeft)
        assertEquals(R.string.backup_cant_back_up_file_left, (outcome.sentence { "" } as Words.Text).id)
        assertTrue(documents.deleted.isEmpty())
        assertEquals("an older backup", String(documents.files.getValue("content://older")))
    }

    @Test fun backUp_afterTheAppWasClosed_aFailedRead_leavesANeverOpenedOlderBackupAlone() {
        backup.failSnapshot = true
        documents.files["content://older"] = "an older backup".toByteArray()
        val vm = viewModel()
        vm.backUpTo("content://older")
        assertEquals(BackupOutcome.SaveNotOpened, vm.state.value.outcome)
        assertTrue(documents.deleted.isEmpty())
        assertEquals("an older backup", String(documents.files.getValue("content://older")))
    }

    @Test fun backUp_aFailedReadWhilePreparing_saysSo_andOpensNoPicker() {
        backup.failSnapshot = true
        val vm = viewModel()
        vm.prepareBackUp()
        assertEquals(BackupOutcome.SaveFailed, vm.state.value.outcome)
        assertNull(vm.state.value.savePickerName)
    }

    @Test fun backUp_writesEveryPlayerAndGame_andSaysHowMany() {
        val vm = viewModel()
        assertTrue(vm.beginPick())
        vm.backUpTo("content://out")

        assertEquals(BackupOutcome.Saved(players = 2, games = 1), vm.state.value.outcome)
        assertNull(vm.state.value.work)
        val decoded = BackupCodec.decodeBytes(documents.files.getValue("content://out"), NOW)
        assertTrue(decoded is DecodeResult.Ok)
        assertEquals(phoneNow(), (decoded as DecodeResult.Ok).snapshot)
    }

    @Test fun backUp_suggestsTodaysDateInTheFileName() {
        assertEquals("teambayes-backup-2027-01-01.json", viewModel().suggestedFileName())
    }

    @Test fun backUp_aFileThatCantBeWritten_saysSo() {
        listOf(IOException("disk full"), SecurityException("revoked"), FileNotFoundException("gone")).forEach { failure ->
            documents.failWrite = failure
            val vm = viewModel()
            vm.backUpTo("content://out")
            assertEquals(BackupOutcome.SaveFailed, vm.state.value.outcome)
            assertNull(vm.state.value.work)
            assertEquals(onPhone.players.toSet(), players.storedNow().toSet())
        }
    }

    /** The picker answered after Android closed the app, so the checked bytes are gone. */
    @Test fun backUp_afterTheAppWasClosed_checksAgain_andWritesNothingIfRefused() {
        phoneHolds(overNinetyNineGoals())
        val vm = viewModel()
        vm.backUpTo("content://out")
        val outcome = vm.state.value.outcome
        assertTrue("$outcome", outcome is BackupOutcome.CantBackUp)
        assertEquals(GameReason.BAD_GOALS, ((outcome as BackupOutcome.CantBackUp).problem as BackupProblem.BadGame).reason)
        assertTrue(outcome.isProblem)
        assertEquals(0, documents.writes)
        assertTrue("Never opened, so never deleted", documents.deleted.isEmpty())
        assertNull(vm.state.value.work)
    }

    @Test fun backUp_aFailedRead_saysSo_andWritesNothing() {
        backup.failSnapshot = true
        val vm = viewModel()
        vm.backUpTo("content://out")
        assertEquals(BackupOutcome.SaveNotOpened, vm.state.value.outcome)
        assertEquals(0, documents.writes)
        assertTrue(documents.deleted.isEmpty())
    }

    @Test fun cancelledPickers_doNothing() {
        val vm = viewModel()
        assertTrue(vm.beginPick())
        vm.backUpTo(null)
        assertTrue(vm.beginPick())
        vm.restoreFrom(null)
        val state = vm.state.value
        assertNull(state.work)
        assertNull(state.outcome)
        assertNull(state.restoreQuestion)
        assertNull(state.refusal)
        assertEquals(0, documents.writes)
        assertTrue(vm.beginPick()) // the buttons work again
    }

    @Test fun aDoubleTap_opensOnePicker() {
        val vm = viewModel()
        assertTrue(vm.beginPick())
        assertFalse(vm.beginPick())
        vm.pickerClosed()
        assertTrue(vm.beginPick())
    }

    @Test fun whileBusy_requestsAreIgnored_andTheWorkIsShown() {
        val gate = CompletableDeferred<Unit>()
        backup.gate = gate
        val vm = viewModel()
        vm.backUpTo("content://out")
        assertEquals(BackupWork.SAVING, vm.state.value.work)
        assertFalse(vm.beginPick())
        vm.backUpTo("content://second")
        vm.restoreFrom("content://picked")

        gate.complete(Unit)
        assertNull(vm.state.value.work)
        assertEquals(1, documents.writes)
        assertEquals(setOf("content://out"), documents.files.keys)
        assertNull(vm.state.value.restoreQuestion)
    }

    @Test fun noFilePicker_saysSo() {
        val vm = viewModel()
        assertTrue(vm.beginPick())
        vm.pickerUnavailable()
        assertEquals(BackupOutcome.NoFilePicker, vm.state.value.outcome)
        assertTrue(vm.beginPick())
    }

    // --- Restore ---

    @Test fun restore_asksFirst_withTheFilesSummaryAndWhatItReplaces() {
        val vm = viewModel()
        documents.files["content://picked"] = fileOf(inFile)
        vm.restoreFrom("content://picked")

        val question = vm.state.value.restoreQuestion!!
        assertEquals(3, question.summary.players)
        assertEquals(2, question.summary.games)
        assertEquals(1, question.summary.gamesWithoutScore)
        assertEquals(Instant.ofEpochMilli(inFile.games[0].playedAt), question.summary.firstPlayed)
        assertEquals(Instant.ofEpochMilli(inFile.games[1].playedAt), question.summary.lastPlayed)
        assertEquals(NOW.minusSeconds(3600), question.summary.exportedAt)
        assertEquals(2, question.phonePlayers)
        assertEquals(1, question.phoneGames)
        assertTrue(question.replacesData)
        // Nothing has changed yet.
        assertTrue(backup.replaced.isEmpty())
        assertNull(safetyCopyText())
    }

    @Test fun restore_onYes_keepsACopyFirst_thenReplacesEverything() {
        val vm = viewModel()
        vm.restore()

        assertEquals(listOf(inFile), backup.replaced)
        assertEquals(inFile.players.toSet(), players.storedNow().toSet())
        assertEquals(inFile.games, games.finalGames.value)
        assertEquals(BackupOutcome.Restored(players = 3, games = 2), vm.state.value.outcome)
        assertNull(vm.state.value.restoreQuestion)
        // The copy holds what was on the phone before.
        val copy = BackupCodec.decode(assertNotNullText(safetyCopyText()), NOW) as DecodeResult.Ok
        assertEquals(onPhone.players.toSet(), copy.snapshot.players.toSet())
        assertEquals(onPhone.games, copy.snapshot.games)
        assertUndoOffered(vm)
    }

    @Test fun restore_theCopyIsWrittenBeforeTheReplace() {
        val order = mutableListOf<String>()
        val watching = object : BackupRepository by backup {
            override suspend fun replaceAll(snapshot: Snapshot) {
                order += if (safetyCopyText() != null) "copy, then replace" else "replace with no copy"
                backup.replaceAll(snapshot)
            }
        }
        val vm = BackupViewModel(watching, games, safety(), documents, { NOW }, { LONDON }, "TeamBayes test", dispatcher).also { it.pageOpened() }
        vm.restore()
        assertEquals(listOf("copy, then replace"), order)
    }

    @Test fun restore_onAnEmptyPhone_saysNothingIsReplaced_andKeepsNoCopy() {
        phoneHolds(Snapshot(emptyList(), emptyList()))
        val vm = viewModel()
        documents.files["content://picked"] = fileOf(inFile)
        vm.restoreFrom("content://picked")
        val question = vm.state.value.restoreQuestion!!
        assertFalse(question.replacesData)
        assertEquals(0, question.phonePlayers)

        vm.confirmRestore()
        assertEquals(BackupOutcome.Restored(3, 2), vm.state.value.outcome)
        assertNull(safetyCopyText())
        assertNull(vm.state.value.undoSince)
    }

    // --- An earlier restore's copy is never lost ---

    /** A third backup, different from both [onPhone] and [inFile]. */
    private val another = Snapshot(
        players = listOf(person("p-quillon", created = 0), person("p-tamsin", created = 1)),
        games = listOf(game("g-3", listOf("p-quillon"), listOf("p-tamsin"), day = 6)),
    )

    @Test fun restore_whileAnUndoIsOnOffer_isRefused_andTheFirstCopyIsIntact() {
        val vm = viewModel()
        vm.restore()
        val firstCopy = assertNotNullText(safetyCopyText())

        documents.files["content://another"] = fileOf(another)
        vm.restoreFrom("content://another")
        assertEquals(BackupOutcome.UndoFirst, vm.state.value.outcome)
        assertNull("Not even asked", vm.state.value.restoreQuestion)
        assertEquals(firstCopy, safetyCopyText())
        assertEquals(listOf(inFile), backup.replaced)
    }

    @Test fun restore_askedBeforeAnotherRestoreFinished_isRefusedAtTheYes() {
        val asking = viewModel()
        documents.files["content://another"] = fileOf(another)
        asking.restoreFrom("content://another")
        assertNotNull(asking.state.value.restoreQuestion)
        // Meanwhile (another screen's ViewModel, say) a restore goes through and keeps a copy.
        viewModel().restore()
        val firstCopy = assertNotNullText(safetyCopyText())

        asking.confirmRestore()
        assertEquals(BackupOutcome.UndoFirst, asking.state.value.outcome)
        assertEquals(firstCopy, safetyCopyText())
        assertEquals(listOf(inFile), backup.replaced)
    }

    @Test fun restore_thenAnotherAttempt_thenUndo_putsBackWhatWasThereExactly() {
        val vm = viewModel()
        vm.restore()
        vm.restore(another) // refused
        backup.failReplace = true
        vm.restore(another) // refused again, and couldn't have replaced anyway
        backup.failReplace = false
        assertEquals(BackupOutcome.UndoFirst, vm.state.value.outcome)
        assertUndoOffered(vm)

        vm.askUndo()
        vm.confirmUndo()
        assertEquals(BackupOutcome.Undone(2, 1), vm.state.value.outcome)
        assertEquals(onPhone.players.toSet(), players.storedNow().toSet())
        assertEquals(onPhone.games, games.finalGames.value)
        assertNull(safetyCopyText())
    }

    @Test fun aRestoreConfirmedWhileACopyIsKept_neverReachesTheStepsThatCouldFail() {
        // The question was asked before the copy existed; by the yes, one is kept. Whatever
        // would have gone wrong next, the yes stops first, and the copy is untouched.
        listOf<() -> Unit>(
            { backup.failReplace = true },
            { backup.pendingGameBlocks = true },
            { backup.failSnapshot = true },
        ).forEach { breakIt ->
            phoneHolds(onPhone)
            safetyDir.deleteRecursively()
            val asking = viewModel()
            documents.files["content://another"] = fileOf(another)
            asking.restoreFrom("content://another")
            assertNotNull(asking.state.value.restoreQuestion)
            viewModel().restore() // another screen's restore keeps a copy meanwhile
            val firstCopy = assertNotNullText(safetyCopyText())
            val readsBefore = backup.snapshotCalls
            breakIt()
            asking.confirmRestore()
            assertEquals(BackupOutcome.UndoFirst, asking.state.value.outcome)
            assertEquals("Stopped before reading the phone", readsBefore, backup.snapshotCalls)
            assertEquals(firstCopy, safetyCopyText())
            assertTrue(asking.state.value.copyKept)
        }
    }

    @Test fun afterKeepingTheRestoredData_restoringIsAllowedAgain() {
        val vm = viewModel()
        vm.restore()
        vm.keepRestored()
        vm.restore(another)
        assertEquals(BackupOutcome.Restored(2, 1), vm.state.value.outcome)
        // The new copy holds the first restore's data, not the original.
        val copy = BackupCodec.decode(assertNotNullText(safetyCopyText()), NOW) as DecodeResult.Ok
        assertEquals(inFile.players.toSet(), copy.snapshot.players.toSet())
    }

    @Test fun keepRestored_twice_deletesOnce_andTheOfferGoes() {
        val vm = viewModel()
        vm.restore()
        vm.keepRestored()
        vm.keepRestored() // a second tap
        assertNull(safetyCopyText())
        assertFalse(vm.state.value.copyKept)
        assertNull(vm.state.value.outcome)
        assertEquals(inFile.players.toSet(), players.storedNow().toSet())
    }

    @Test fun theRestoreQuestion_knowsThisPhonesClock_soItsWordingStaysTrue() {
        val vm = viewModel()
        documents.files["content://picked"] = fileOf(inFile)
        vm.restoreFrom("content://picked")
        assertEquals(NOW, vm.state.value.restoreQuestion!!.askedAt)
    }

    // --- A question never outlives the page, and is never acted on once untrue ---

    @Test fun leavingThePageWhileAFileIsRead_leavesNoQuestionForNextTime() {
        val reading = CompletableDeferred<Unit>()
        backup.gate = reading // held while it reads the phone, after the file decoded
        val vm = viewModel()
        documents.files["content://picked"] = fileOf(inFile)
        vm.restoreFrom("content://picked")
        assertEquals(BackupWork.READING, vm.state.value.work)
        vm.pageClosed()
        assertNull("Free to start again", vm.state.value.work)
        // Players are added (first run, another tab), then the page is opened again.
        players.replaceAllStored(onPhone.players + person("p-wilhelmina", created = 2))
        reading.complete(Unit)
        backup.gate = null
        assertNull("No question from before the page was left", vm.state.value.restoreQuestion)
        assertNull(vm.state.value.refusal)
        assertEquals(onPhone.players.size + 1, players.storedNow().size)
    }

    @Test fun leavingThePage_dropsAnOpenRestoreQuestion_andTheYesThatWentWithIt() {
        val vm = viewModel()
        documents.files["content://picked"] = fileOf(inFile)
        vm.restoreFrom("content://picked")
        assertNotNull(vm.state.value.restoreQuestion)
        vm.pageClosed()
        assertNull(vm.state.value.restoreQuestion)
        vm.confirmRestore() // a late tap: nothing to say yes to
        assertTrue(backup.replaced.isEmpty())
        assertNull(safetyCopyText())
    }

    @Test fun leavingThePage_dropsAnOpenUndoQuestion_andARefusal() {
        val vm = viewModel()
        vm.restore()
        vm.askUndo()
        assertNotNull(vm.state.value.undoQuestion)
        vm.pageClosed()
        assertNull(vm.state.value.undoQuestion)
        vm.confirmUndo()
        assertEquals(inFile.players.toSet(), players.storedNow().toSet())
        assertTrue("The offer stays", vm.state.value.copyKept)

        documents.files["content://junk"] = "not a backup".toByteArray()
        vm.pageOpened() // the next visit
        vm.keepRestored()
        vm.restoreFrom("content://junk")
        assertNotNull(vm.state.value.refusal)
        vm.pageClosed()
        assertNull(vm.state.value.refusal)
    }

    @Test fun aRestoreQuestionWhoseCountsWentStale_isAskedAgain_notActedOn() {
        val vm = viewModel()
        documents.files["content://picked"] = fileOf(inFile)
        vm.restoreFrom("content://picked")
        assertEquals(2, vm.state.value.restoreQuestion!!.phonePlayers)
        // Another tab adds a player while the question is open.
        players.replaceAllStored(onPhone.players + person("p-wilhelmina", created = 2))
        vm.confirmRestore()
        assertTrue("Nothing replaced", backup.replaced.isEmpty())
        assertNull(safetyCopyText())
        val again = assertNotNullQuestion(vm.state.value.restoreQuestion)
        assertEquals(3, again.phonePlayers)
        assertEquals(1, again.phoneGames)
        assertNull(vm.state.value.work)
        vm.confirmRestore()
        assertEquals(BackupOutcome.Restored(3, 2), vm.state.value.outcome)
    }

    @Test fun aRestoreQuestionForAnEmptyPhone_isAskedAgainOnceItHoldsPlayers() {
        phoneHolds(Snapshot(emptyList(), emptyList()))
        val vm = viewModel()
        documents.files["content://picked"] = fileOf(inFile)
        vm.restoreFrom("content://picked")
        assertEquals(0, vm.state.value.restoreQuestion!!.phonePlayers)
        players.replaceAllStored(listOf(person("p-wilhelmina")))
        vm.confirmRestore()
        assertTrue(backup.replaced.isEmpty())
        assertEquals(1, vm.state.value.restoreQuestion!!.phonePlayers)
    }

    @Test fun anUndoQuestionWhoseCopyChanged_isAskedAgain_notActedOn() {
        val asking = viewModel()
        asking.restore() // copy holds onPhone: 2 players, 1 game
        asking.askUndo()
        assertEquals(2, asking.state.value.undoQuestion!!.players)
        // Meanwhile another screen keeps the restored data and restores something else,
        // so the copy now holds inFile: 3 players, 2 games.
        val other = viewModel()
        other.keepRestored()
        other.restore(another)
        asking.confirmUndo()
        assertEquals("Nothing put back", another.players.toSet(), players.storedNow().toSet())
        assertEquals(3, asking.state.value.undoQuestion!!.players)
        assertNull(asking.state.value.work)
        asking.confirmUndo()
        assertEquals(BackupOutcome.Undone(3, 2), asking.state.value.outcome)
        assertEquals(inFile.players.toSet(), players.storedNow().toSet())
    }

    @Test fun anUndoQuestionWhoseCopyWentAway_putsNothingBack() {
        val asking = viewModel()
        asking.restore()
        asking.askUndo()
        viewModel().keepRestored()
        asking.confirmUndo()
        assertEquals(BackupOutcome.UndoCopyUnreadable, asking.state.value.outcome)
        assertEquals(inFile.players.toSet(), players.storedNow().toSet())
        assertFalse(asking.state.value.copyKept)
    }

    private fun assertNotNullQuestion(q: RestoreQuestion?): RestoreQuestion { assertNotNull(q); return q!! }

    // --- A yes is carried out even if the ViewModel is cleared (Back finishes the activity) ---

    /** A ViewModel held in its own store, as an activity holds it; clearing the store cancels its work. */
    private fun heldViewModel(store: ViewModelStore, repo: BackupRepository = backup, copy: SafetyCopy = safety()): BackupViewModel =
        ViewModelProvider(
            store,
            viewModelFactory { initializer { BackupViewModel(repo, games, copy, documents, { NOW }, { LONDON }, "TeamBayes test", dispatcher) } },
        )[BackupViewModel::class.java].also { it.pageOpened() }

    @Test fun clearedWhileReplacing_theRestoreStillFinishes_andANewViewModelOffersAnHonestUndo() {
        val replacing = CompletableDeferred<Unit>()
        val slow = object : BackupRepository by backup {
            override suspend fun replaceAll(snapshot: Snapshot) {
                replacing.await()
                backup.replaceAll(snapshot)
            }
        }
        val store = ViewModelStore()
        heldViewModel(store, slow).restore()
        assertNotNull("The copy is written", safetyCopyText())
        store.clear() // Back twice: the activity finishes, its ViewModel is cleared
        replacing.complete(Unit)
        assertEquals("The restore finished", inFile.players.toSet(), players.storedNow().toSet())
        val copy = BackupCodec.decode(assertNotNullText(safetyCopyText()), NOW) as DecodeResult.Ok
        assertTrue("The copy holds what was here before", sameData(copy.snapshot, phoneNowWas()))

        // The app is opened again in the same process.
        val next = viewModel()
        assertTrue(next.state.value.copyKept)
        assertUndoOffered(next)
        assertEquals(SafetyCopy.Kind.UNDO, next.state.value.copyKind)
        next.askUndo()
        assertEquals(onPhone.players.size, next.state.value.undoQuestion!!.players)
    }

    @Test fun clearedWhileUndoing_theUndoStillRemovesItsCopy() {
        val deleting = CompletableDeferred<Unit>()
        val slowDelete = object : SafetyCopy(safetyDir, dispatcher) {
            var hold = false
            override suspend fun delete() {
                if (hold) deleting.await()
                super.delete()
            }
        }
        val store = ViewModelStore()
        val vm = heldViewModel(store, copy = slowDelete)
        vm.restore()
        vm.askUndo()
        slowDelete.hold = true
        vm.confirmUndo() // replaceAll has committed; now waiting to delete the copy
        assertEquals(onPhone.players.toSet(), players.storedNow().toSet())
        store.clear()
        deleting.complete(Unit)
        assertNull("A committed undo leaves no copy", safetyCopyText())
    }

    @Test fun clearedBeforeTheCopyIsWritten_leavesNothingBehind() = kotlinx.coroutines.test.runTest(dispatcher) {
        val store = ViewModelStore()
        val vm = heldViewModel(store)
        documents.files["content://picked"] = fileOf(inFile)
        vm.restoreFrom("content://picked")
        safety().lock.lock() // another step holds the copy's lock
        vm.confirmRestore()
        store.clear()
        safety().lock.unlock()
        assertNull(safetyCopyText())
        assertTrue(backup.replaced.isEmpty())
        assertEquals(onPhone.players.toSet(), players.storedNow().toSet())
    }

    /** What the phone held at the start of the test. */
    private fun phoneNowWas(): Snapshot = onPhone

    // --- A failed restore whose copy can't be removed ---

    /** A copy that can't be deleted while [stuck] is true, as on a disk that refuses. */
    private inner class StuckCopy : SafetyCopy(safetyDir, dispatcher) {
        var stuck = true
        override suspend fun delete() {
            if (stuck) throw IOException("can't remove") else super.delete()
        }
    }

    @Test fun aFailedRestoreWhoseCopyCantBeRemoved_saysSo_andOffersOnlyToRemoveIt() {
        val copy = StuckCopy()
        val vm = BackupViewModel(backup, games, copy, documents, { NOW }, { LONDON }, "TeamBayes test", dispatcher).also { it.pageOpened() }
        backup.failReplace = true
        vm.restore()
        assertEquals(BackupOutcome.RestoreFailedCopyLeft, vm.state.value.outcome)
        assertTrue(BackupOutcome.RestoreFailedCopyLeft.isProblem)
        assertEquals(R.string.backup_restore_failed_copy_left, (BackupOutcome.RestoreFailedCopyLeft.sentence { "" } as Words.Text).id)
        assertEquals(onPhone.players.toSet(), players.storedNow().toSet())
        assertTrue(vm.state.value.copyKept)
        assertEquals("Not offered as an undo: nothing was restored", SafetyCopy.Kind.NOT_RESTORED, vm.state.value.copyKind)

        vm.keepRestored() // "Remove the copy": still stuck
        assertTrue(vm.state.value.copyKept)
        assertEquals(SafetyCopy.Kind.NOT_RESTORED, vm.state.value.copyKind)

        copy.stuck = false
        vm.keepRestored()
        assertFalse(vm.state.value.copyKept)
        assertNull(safetyCopyText())
    }

    // --- What a kept copy is for survives the app closing ---

    /** The note beside the copy's folder. */
    private val note get() = File(safetyDir.absoluteFile.parentFile, safetyDir.name + SafetyCopy.NOTE_SUFFIX)

    /** As after Android closes the app: a new copy object over the same folder, and a new page. */
    private fun afterProcessDeath(): BackupViewModel {
        sharedSafety = SafetyCopy(safetyDir, dispatcher)
        return viewModel()
    }

    /** Runs [body] with the copy's folder refusing to let files go (or be added). */
    private fun <T> folderStuck(body: () -> T): T {
        try {
            return body()
        } finally {
            safetyDir.setWritable(true)
            temp.root.setWritable(true)
        }
    }

    /** A repository whose replace first runs [before], then fails or goes ahead. */
    private fun replacing(fail: Boolean, before: () -> Unit) = object : BackupRepository by backup {
        override suspend fun replaceAll(snapshot: Snapshot) {
            before()
            if (fail) error("Write failed") else backup.replaceAll(snapshot)
        }
    }

    private fun assertRemoveOnly(vm: BackupViewModel, kind: SafetyCopy.Kind) {
        assertTrue(vm.state.value.copyKept)
        assertEquals(kind, vm.state.value.copyKind)
        vm.askUndo()
        assertNull("Never offered as an undo", vm.state.value.undoQuestion)
        assertNull(vm.state.value.work)
        documents.files["content://blocked"] = fileOf(another)
        vm.restoreFrom("content://blocked")
        assertEquals("Blocked, without a word about undoing", BackupOutcome.RemoveCopyFirst, vm.state.value.outcome)
    }

    @Test fun aFailedRestoresStuckCopy_staysRemoveOnly_afterTheAppIsClosed_andAGameIsFinished() = folderStuck {
        val vm = BackupViewModel(replacing(fail = true) { safetyDir.setWritable(false) }, games, safety(), documents, { NOW }, { LONDON }, "TeamBayes test", dispatcher).also { it.pageOpened() }
        vm.restore()
        assertEquals(BackupOutcome.RestoreFailedCopyLeft, vm.state.value.outcome)
        assertRemoveOnly(vm, SafetyCopy.Kind.NOT_RESTORED)

        val next = afterProcessDeath() // its start-up check can't remove it either
        assertRemoveOnly(next, SafetyCopy.Kind.NOT_RESTORED)
        games.replaceAllFinals(onPhone.games + game("g-new", listOf("p-bramwell"), listOf("p-ottoline"), day = 3))
        assertRemoveOnly(afterProcessDeath(), SafetyCopy.Kind.NOT_RESTORED)

        safetyDir.setWritable(true)
        val last = afterProcessDeath()
        last.keepRestored() // "Remove the copy"
        assertFalse(last.state.value.copyKept)
        assertFalse(note.exists())
    }

    @Test fun anUndosStuckCopy_saysItWasPutBack_andStaysRemoveOnly_afterTheAppIsClosed() = folderStuck {
        val vm = viewModel()
        vm.restore()
        vm.askUndo()
        safetyDir.setWritable(false)
        vm.confirmUndo()
        assertEquals(BackupOutcome.UndoneCopyLeft(2, 1), vm.state.value.outcome)
        assertTrue(BackupOutcome.UndoneCopyLeft(2, 1).isProblem)
        assertEquals(R.string.backup_undone_copy_left, (BackupOutcome.UndoneCopyLeft(2, 1).sentence { "" } as Words.Text).id)
        assertEquals(onPhone.players.toSet(), players.storedNow().toSet())
        assertRemoveOnly(vm, SafetyCopy.Kind.PUT_BACK)

        games.replaceAllFinals(onPhone.games + game("g-new", listOf("p-bramwell"), listOf("p-ottoline"), day = 3))
        assertRemoveOnly(afterProcessDeath(), SafetyCopy.Kind.PUT_BACK)
    }

    @Test fun aNoteThatCantBeWritten_stopsTheRestore_beforeAnythingChanges() {
        note.mkdirs()
        File(note, "in-the-way").writeText("x") // a folder where the note goes: it can't be written
        val vm = viewModel()
        vm.restore()
        assertEquals(BackupOutcome.SafetyCopyFailed, vm.state.value.outcome)
        assertTrue(backup.replaced.isEmpty())
        assertNull(safetyCopyText())
        assertFalse(vm.state.value.copyKept)
    }

    @Test fun aNoteThatCantBeCleared_afterTheRestore_leavesACopyThatsNeverPutBack() = folderStuck {
        // The note's folder stops letting files go just as the restore replaces everything.
        val vm = BackupViewModel(replacing(fail = false) { temp.root.setWritable(false) }, games, safety(), documents, { NOW }, { LONDON }, "TeamBayes test", dispatcher).also { it.pageOpened() }
        vm.restore()
        assertEquals(BackupOutcome.Restored(3, 2), vm.state.value.outcome)
        assertRemoveOnly(vm, SafetyCopy.Kind.UNSURE)
        assertRemoveOnly(afterProcessDeath(), SafetyCopy.Kind.UNSURE)
    }

    @Test fun aNoteWithNoCopy_meansNothing_andTheNextRestoreIsAnUndoAsUsual() {
        note.writeText("not-restored")
        val vm = viewModel()
        assertFalse(vm.state.value.copyKept)
        vm.restore()
        assertEquals(BackupOutcome.Restored(3, 2), vm.state.value.outcome)
        assertEquals(SafetyCopy.Kind.UNDO, vm.state.value.copyKind)
        vm.askUndo()
        assertNotNull(vm.state.value.undoQuestion)
    }

    @Test fun stoppedMidRestore_theCopyIsForgottenIfNothingChanged_andNeverPutBackIfSomethingDid() {
        // Stopped after the copy was written, before the replace: the copy equals the phone.
        val exported = String((BackupCodec.export(onPhone, NOW, LONDON, "TeamBayes test") as ExportResult.Ready).bytes)
        kotlinx.coroutines.test.runTest(dispatcher) { safety().save(exported) }
        assertTrue(note.exists())
        assertFalse(afterProcessDeath().state.value.copyKept)
        assertFalse(note.exists())

        // Stopped after the replace committed, before the copy was marked an undo.
        kotlinx.coroutines.test.runTest(dispatcher) { safety().save(exported) }
        players.replaceAllStored(inFile.players)
        games.replaceAllFinals(inFile.games)
        assertRemoveOnly(afterProcessDeath(), SafetyCopy.Kind.UNSURE)
    }

    // --- An interrupted restore or undo is worked out from fingerprints ---

    /** [vm] offers to undo a restore: a copy is kept, it's an undo, and its time is known. */
    private fun assertUndoOffered(vm: BackupViewModel) {
        assertTrue(vm.state.value.copyKept)
        assertEquals(SafetyCopy.Kind.UNDO, vm.state.value.copyKind)
        assertNotNull(vm.state.value.undoSince)
    }

    private fun fingerprintNow(): String = assertNotNullText(BackupCodec.fingerprint(phoneNow()))

    /** Restores [inFile] fully, so an UNDO copy of [onPhone] is kept; then "Android closes the app". */
    private fun restoredWithUndo() {
        val vm = viewModel()
        vm.restore()
        assertEquals(SafetyCopy.Kind.UNDO, vm.state.value.copyKind)
    }

    private fun suspended(block: suspend () -> Unit) = kotlinx.coroutines.test.runTest(dispatcher) { block() }

    @Test fun anUndoStoppedBeforeItCommitted_isOfferedAgain_andWorks() {
        restoredWithUndo()
        // The undo wrote its note, then the app died inside the replace (which rolled back).
        suspended { SafetyCopy(safetyDir, dispatcher).markUndoing(fingerprintNow()) }
        val next = afterProcessDeath()
        assertEquals("Proven never to have happened", SafetyCopy.Kind.UNDO, next.state.value.copyKind)
        next.askUndo()
        assertNotNull(next.state.value.undoQuestion)
        next.confirmUndo()
        assertEquals(BackupOutcome.Undone(2, 1), next.state.value.outcome)
        assertEquals(onPhone.players.toSet(), players.storedNow().toSet())
        assertFalse(note.exists())
    }

    @Test fun anUndoStoppedBeforeItCommitted_thenAGameFinished_isRemoveOnly() {
        restoredWithUndo()
        suspended { SafetyCopy(safetyDir, dispatcher).markUndoing(fingerprintNow()) }
        games.replaceAllFinals(inFile.games + game("g-new", listOf("p-perpetua"), listOf("p-kazimir"), day = 6))
        assertRemoveOnly(afterProcessDeath(), SafetyCopy.Kind.UNSURE)
    }

    @Test fun anUndoThatCommitted_thenTheAppStoppedBeforeRemovingTheCopy_forgetsIt() {
        restoredWithUndo()
        suspended { SafetyCopy(safetyDir, dispatcher).markUndoing(fingerprintNow()) }
        players.replaceAllStored(onPhone.players) // the undo's replace committed
        games.replaceAllFinals(onPhone.games)
        val next = afterProcessDeath()
        assertFalse(next.state.value.copyKept)
        assertNull(safetyCopyText())
        assertFalse(note.exists())
    }

    @Test fun aRestoreThatCommitted_thenTheAppStoppedBeforeClearingTheNote_isAnUndo() {
        val exported = String((BackupCodec.export(onPhone, NOW, LONDON, "TeamBayes test") as ExportResult.Ready).bytes)
        val restored = decodedInFile()
        suspended { SafetyCopy(safetyDir, dispatcher).save(exported, restoring = BackupCodec.fingerprint(restored)) }
        players.replaceAllStored(restored.players) // the replace committed
        games.replaceAllFinals(restored.games)
        val next = afterProcessDeath()
        assertEquals(SafetyCopy.Kind.UNDO, next.state.value.copyKind)
        next.askUndo()
        assertEquals(2, next.state.value.undoQuestion!!.players)
    }

    @Test fun aRestoreThatCommitted_thenAGameFinished_beforeTheNoteWasCleared_isRemoveOnly() {
        val exported = String((BackupCodec.export(onPhone, NOW, LONDON, "TeamBayes test") as ExportResult.Ready).bytes)
        val restored = decodedInFile()
        suspended { SafetyCopy(safetyDir, dispatcher).save(exported, restoring = BackupCodec.fingerprint(restored)) }
        players.replaceAllStored(restored.players)
        games.replaceAllFinals(restored.games + game("g-new", listOf("p-perpetua"), listOf("p-kazimir"), day = 6))
        assertRemoveOnly(afterProcessDeath(), SafetyCopy.Kind.UNSURE)
    }

    @Test fun aRestoreStoppedBeforeItCommitted_isForgotten() {
        val exported = String((BackupCodec.export(onPhone, NOW, LONDON, "TeamBayes test") as ExportResult.Ready).bytes)
        suspended { SafetyCopy(safetyDir, dispatcher).save(exported, restoring = BackupCodec.fingerprint(decodedInFile())) }
        assertFalse(afterProcessDeath().state.value.copyKept)
        assertNull(safetyCopyText())
        assertFalse(note.exists())
    }

    @Test fun anOldNoteWithNoFingerprint_isNeverResolved() {
        restoredWithUndo()
        note.writeText("undoing")
        assertRemoveOnly(afterProcessDeath(), SafetyCopy.Kind.UNSURE)
    }

    @Test fun theRealRestoreAndUndo_writeTheFingerprintsTheCheckLooksFor() {
        var noteDuringReplace: String? = null
        val watching = object : BackupRepository by backup {
            override suspend fun replaceAll(snapshot: Snapshot) {
                noteDuringReplace = note.takeIf { it.isFile }?.readText()
                backup.replaceAll(snapshot)
            }
        }
        val vm = BackupViewModel(watching, games, safety(), documents, { NOW }, { LONDON }, "TeamBayes test", dispatcher).also { it.pageOpened() }
        vm.restore()
        assertEquals("restoring:" + BackupCodec.fingerprint(decodedInFile()), noteDuringReplace)
        assertEquals("The phone now has that fingerprint", BackupCodec.fingerprint(decodedInFile()), BackupCodec.fingerprint(phoneNow()))

        val before = fingerprintNow()
        vm.askUndo()
        vm.confirmUndo()
        assertEquals("undoing:$before", noteDuringReplace)
        assertEquals(BackupOutcome.Undone(2, 1), vm.state.value.outcome)
    }

    @Test fun theFingerprint_isTheSameForTheSameData_andChangesWithAnyField() {
        val one = BackupCodec.fingerprint(inFile)
        val shuffled = inFile.copy(
            players = inFile.players.reversed(),
            games = inFile.games.reversed().map { it.copy(teamB = it.teamB.reversed()) },
        )
        assertEquals(one, BackupCodec.fingerprint(shuffled))
        assertEquals(one, BackupCodec.fingerprint(inFile))
        val renamed = inFile.copy(players = inFile.players.map { if (it.id == "p-zephyra") it.copy(name = "Zephyrine") else it })
        assertFalse(one == BackupCodec.fingerprint(renamed))
        val oneGoal = inFile.copy(games = inFile.games.map { g -> if (g.id == "g-2") g.copy(teamA = g.teamA.map { it.copy(goals = 1) }) else g })
        assertFalse(one == BackupCodec.fingerprint(oneGoal))
        assertEquals(64, one!!.length)
    }

    /** [inFile] as a restore would put it on the phone: read back from its own file. */
    private fun decodedInFile(): Snapshot = (BackupCodec.decodeBytes(fileOf(inFile), NOW) as DecodeResult.Ok).snapshot

    @Test fun aCopyFromBeforeTheNote_isAnUndo() {
        safetyDir.mkdirs()
        File(safetyDir, SafetyCopy.FILE_NAME).writeBytes(fileOf(another))
        val vm = viewModel()
        assertEquals(SafetyCopy.Kind.UNDO, vm.state.value.copyKind)
        vm.askUndo()
        assertNotNull(vm.state.value.undoQuestion)
    }

    @Test fun anUnreadableNote_neverPutsBack() {
        val vm = viewModel()
        vm.restore()
        vm.askUndo()
        assertNotNull(vm.state.value.undoQuestion)
        note.mkdirs() // the note can't be read now
        vm.confirmUndo()
        assertEquals("Nothing put back", inFile.players.toSet(), players.storedNow().toSet())
        assertRemoveOnly(vm, SafetyCopy.Kind.UNSURE)
    }

    @Test fun removingACopyThatIsntAnUndo_saysRemoving_notKeeping() {
        listOf("not-restored" to BackupWork.REMOVING, null to BackupWork.KEEPING).forEach { (noteText, expected) ->
            safetyDir.mkdirs()
            File(safetyDir, SafetyCopy.FILE_NAME).writeBytes(fileOf(another))
            if (noteText != null) note.writeText(noteText) else note.delete()
            val deleting = CompletableDeferred<Unit>()
            val slow = object : SafetyCopy(safetyDir, dispatcher) {
                override suspend fun delete() {
                    deleting.await()
                    super.delete()
                }
            }
            val vm = BackupViewModel(backup, games, slow, documents, { NOW }, { LONDON }, "TeamBayes test", dispatcher)
            vm.keepRestored()
            assertEquals(expected, vm.state.value.work)
            deleting.complete(Unit)
            assertNull(vm.state.value.work)
            assertFalse(vm.state.value.copyKept)
        }
    }

    @Test fun aFailedRestoreWhoseCopyIsRemoved_saysOnlyThatItFailed() {
        backup.failReplace = true
        val vm = viewModel()
        vm.restore()
        assertEquals(BackupOutcome.RestoreFailed, vm.state.value.outcome)
        assertFalse(vm.state.value.copyKept)
    }

    // --- One answer to "is a copy kept?" ---

    @Test fun aCopyWithNoReadableTime_stillShowsTheOffer_andCanBeKept() = kotlinx.coroutines.test.runTest(dispatcher) {
        safety().save(String((BackupCodec.export(another, NOW, LONDON, "TeamBayes test") as ExportResult.Ready).bytes))
        safety().markUndo() // its restore went ahead
        // Written by a phone whose clock said 1970 (or earlier).
        assertTrue(File(safetyDir, SafetyCopy.FILE_NAME).setLastModified(0))
        val vm = viewModel()
        assertTrue("The offer shows", vm.state.value.copyKept)
        assertNull(vm.state.value.undoSince)
        vm.restore()
        assertEquals(BackupOutcome.UndoFirst, vm.state.value.outcome)
        vm.askUndo()
        assertEquals(2, vm.state.value.undoQuestion!!.players)
        vm.cancelUndo()
        vm.keepRestored()
        assertFalse(vm.state.value.copyKept)
        vm.restore()
        assertEquals(BackupOutcome.Restored(3, 2), vm.state.value.outcome)
    }

    @Test fun aCopyWhoseStateCantBeRead_countsAsKept_forTheOfferAndTheBlockAlike() {
        // Exactly what SafetyCopy.status answers when the disk won't say.
        val unsure = object : SafetyCopy(safetyDir, dispatcher) {
            override fun status() = Status(kept = true, savedAt = null, kind = Kind.UNSURE)
        }
        val vm = BackupViewModel(backup, games, unsure, documents, { NOW }, { LONDON }, "TeamBayes test", dispatcher).also { it.pageOpened() }
        assertTrue(vm.state.value.copyKept)
        assertEquals(SafetyCopy.Kind.UNSURE, vm.state.value.copyKind)
        vm.restore()
        assertEquals(BackupOutcome.RemoveCopyFirst, vm.state.value.outcome)
        assertTrue("Remove first, with the offer on screen", vm.state.value.copyKept)
    }

    // --- Interleaved: each coroutine runs only when the test lets it ---

    /** A ViewModel whose coroutines wait in line on [scheduler], as the real ones can. */
    private fun interleaved(scheduler: kotlinx.coroutines.test.TestCoroutineScheduler): Pair<BackupViewModel, SafetyCopy> {
        // A main dispatcher and a separate io one, as in the app, so every switch to io is a
        // point where another coroutine can run.
        val main = kotlinx.coroutines.test.StandardTestDispatcher(scheduler, "main")
        val io = kotlinx.coroutines.test.StandardTestDispatcher(scheduler, "io")
        Dispatchers.setMain(main)
        val copy = SafetyCopy(safetyDir, io)
        return BackupViewModel(backup, games, copy, documents, { NOW }, { LONDON }, "TeamBayes test", io).also { it.pageOpened() } to copy
    }

    /** The page's offer is what's on disk, and "undo first" never shows without it. */
    private fun assertOfferIsTheTruth(vm: BackupViewModel) {
        val onDisk = File(safetyDir, SafetyCopy.FILE_NAME).exists()
        assertEquals("offer vs disk", onDisk, vm.state.value.copyKept)
        if (vm.state.value.outcome == BackupOutcome.UndoFirst) assertTrue(vm.state.value.copyKept)
        assertFalse(vm.state.value.outcome == BackupOutcome.UndoCopyUnreadable)
    }

    @Test fun interleaved_theStartUpForget_andARestoreTappedAtOnce() = kotlinx.coroutines.test.runTest {
        // A leftover copy identical to the phone (the restore never happened).
        safetyDir.mkdirs()
        File(safetyDir, SafetyCopy.FILE_NAME).writeBytes((BackupCodec.export(phoneNow(), NOW, LONDON, "TeamBayes test") as ExportResult.Ready).bytes)
        // The forget is held while it reads the phone, with the copy still on disk.
        val reading = CompletableDeferred<Unit>()
        backup.gate = reading
        val (vm, _) = interleaved(testScheduler)
        documents.files["content://another"] = fileOf(another)
        vm.restoreFrom("content://another") // tapped while the forget is held
        advanceUntilIdle()
        reading.complete(Unit)
        advanceUntilIdle()
        assertOfferIsTheTruth(vm)
        assertNotNull("The leftover was forgotten, so the restore is asked", vm.state.value.restoreQuestion)
    }

    // --- Stepped: io work runs one task at a time, and the page is checked at every pause ---

    /** A ViewModel on an unconfined main thread whose io work waits until [Stepper.step]. */
    private fun stepped(copy: SafetyCopy? = null): Triple<BackupViewModel, SafetyCopy, Stepper> {
        val io = Stepper()
        val theCopy = copy ?: SafetyCopy(safetyDir, io).also { sharedSafety = it }
        val vm = BackupViewModel(backup, games, theCopy, documents, { NOW }, { LONDON }, "TeamBayes test", io)
        vm.pageOpened()
        return Triple(vm, theCopy, io)
    }

    /** The rules the page must keep at every pause. */
    private fun assertPageTellsTheTruth(vm: BackupViewModel, copy: SafetyCopy) {
        val st = vm.state.value
        // Whenever nobody holds the copy's lock, the offer is what's on disk.
        if (!copy.lock.isLocked) assertEquals("offer vs disk, $st", File(safetyDir, SafetyCopy.FILE_NAME).exists(), st.copyKept)
        if (st.outcome == BackupOutcome.UndoFirst || st.outcome == BackupOutcome.RemoveCopyFirst) assertTrue("\"undo first\" without the offer, $st", st.copyKept)
        if (st.restoreQuestion != null || st.undoQuestion != null) assertNull("a question shows only when idle, $st", st.work)
    }

    /** Runs all io work, one task at a time, checking the page at each pause. */
    private fun Stepper.runChecking(vm: BackupViewModel, copy: SafetyCopy) {
        assertPageTellsTheTruth(vm, copy)
        var steps = 0
        while (step()) {
            assertPageTellsTheTruth(vm, copy)
            check(++steps < 10_000) { "runaway" }
        }
    }

    /** Restores [inFile] over [onPhone] and runs it to the end, so a copy of [onPhone] is kept. */
    private fun keptCopy(vm: BackupViewModel, copy: SafetyCopy, io: Stepper) {
        io.runChecking(vm, copy)
        documents.files["content://picked"] = fileOf(inFile)
        vm.restoreFrom("content://picked")
        io.runChecking(vm, copy)
        vm.confirmRestore()
        io.runChecking(vm, copy)
        assertEquals(BackupOutcome.Restored(3, 2), vm.state.value.outcome)
        assertTrue(vm.state.value.copyKept)
    }

    @Test fun stepped_aRestoreBlockedByACopyMadeElsewhere_saysUndoFirstOnlyBesideTheOffer() {
        val (vm, copy, io) = stepped()
        io.runChecking(vm, copy)
        // A copy written by another SafetyCopy over the same folder, as a process before
        // this one would have: nothing tells this page, so its offer still says none.
        kotlinx.coroutines.test.runTest(dispatcher) {
            SafetyCopy(safetyDir, dispatcher).apply { save(String(fileOf(another))); markUndo() }
        }
        assertFalse("The page hasn't heard", vm.state.value.copyKept)
        documents.files["content://another"] = fileOf(another)
        vm.restoreFrom("content://another")
        io.runChecking(vm, copy)
        assertEquals(BackupOutcome.UndoFirst, vm.state.value.outcome)
        assertTrue(vm.state.value.copyKept)
    }

    @Test fun stepped_aRestoreTappedRightAfterThePagesCheck_seesACopyThatJustAppeared() {
        val (vm, copy, io) = stepped()
        // The page's own check runs and finishes, with no copy.
        while (copy.lock.isLocked) assertTrue(io.step())
        assertFalse(vm.state.value.copyKept)
        // Then a copy appears on disk, unannounced.
        safetyDir.mkdirs()
        File(safetyDir, SafetyCopy.FILE_NAME).writeBytes(fileOf(another))
        assertFalse(vm.state.value.copyKept)
        documents.files["content://picked"] = fileOf(inFile)
        vm.restoreFrom("content://picked")
        io.runChecking(vm, copy)
        assertEquals(BackupOutcome.UndoFirst, vm.state.value.outcome)
        assertTrue(vm.state.value.copyKept)
    }

    @Test fun stepped_askUndo_thenYes_thenLeavingThePage_keepsTheUndoBusyUntilItsDone() {
        val (vm, copy, io) = stepped()
        keptCopy(vm, copy, io)
        vm.askUndo()
        while (vm.state.value.undoQuestion == null) {
            assertTrue("askUndo ended without a question", io.step())
            assertPageTellsTheTruth(vm, copy)
        }
        vm.confirmUndo() // tapped the moment the question shows
        vm.pageClosed() // and the page left at once
        if (vm.state.value.outcome == null) assertEquals("Still undoing", BackupWork.UNDOING, vm.state.value.work)
        while (vm.state.value.work != null) {
            assertTrue(vm.state.value.restoreQuestion == null)
            assertTrue("the undo ended without clearing work", io.step())
            assertPageTellsTheTruth(vm, copy)
        }
        io.runChecking(vm, copy)
        assertEquals(BackupOutcome.Undone(2, 1), vm.state.value.outcome)
        assertEquals(onPhone.players.toSet(), players.storedNow().toSet())
        assertFalse(vm.state.value.copyKept)
    }

    @Test fun stepped_theAppsOwnCheck_racingTheViewModel_leavesTheOfferTrue() {
        // The copy holds the phone as it was before one more game; that game is then deleted
        // on History, so the copy now equals the phone and the app's own check removes it.
        val extra = game("g-extra", listOf("p-bramwell"), listOf("p-ottoline"), day = 3)
        phoneHolds(onPhone.copy(games = onPhone.games + extra))
        safetyDir.mkdirs()
        File(safetyDir, SafetyCopy.FILE_NAME).writeBytes(fileOf(onPhone))
        val (vm, copy, io) = stepped()
        vm.pageOpened()
        io.runChecking(vm, copy)
        assertTrue(vm.state.value.copyKept)
        games.replaceAllFinals(onPhone.games)
        val appCheck = kotlinx.coroutines.CoroutineScope(io).async { copy.forgetLeftover(backup, NOW) }
        io.runChecking(vm, copy)
        assertTrue(appCheck.isCompleted)
        assertNull(safetyCopyText())
        assertFalse("The page heard the copy go", vm.state.value.copyKept)
    }

    @Test fun stepped_keepRestored_holdsThePageBusy_andOtherTapsWait() {
        val (vm, copy, io) = stepped()
        keptCopy(vm, copy, io)
        documents.files["content://another"] = fileOf(another)
        vm.keepRestored()
        io.step() // keep now holds the lock, mid-way
        assertPageTellsTheTruth(vm, copy)
        assertEquals(BackupWork.KEEPING, vm.state.value.work)
        vm.askUndo()
        vm.restoreFrom("content://another")
        vm.confirmRestore()
        assertEquals("Ignored while keeping", BackupWork.KEEPING, vm.state.value.work)
        io.runChecking(vm, copy)
        assertNull(vm.state.value.work)
        assertNull(vm.state.value.undoQuestion)
        assertNull(vm.state.value.restoreQuestion)
        assertFalse(vm.state.value.copyKept)
        assertNull(safetyCopyText())
    }

    @Test fun stepped_aReAskedRestoreQuestion_showsOnlyOnceThePageIsFree() {
        val (vm, copy, io) = stepped()
        io.runChecking(vm, copy)
        documents.files["content://picked"] = fileOf(inFile)
        vm.restoreFrom("content://picked")
        io.runChecking(vm, copy)
        players.replaceAllStored(onPhone.players + person("p-wilhelmina", created = 2))
        vm.confirmRestore()
        io.runChecking(vm, copy)
        assertEquals(3, vm.state.value.restoreQuestion!!.phonePlayers)
        vm.confirmRestore() // an immediate tap isn't ignored
        io.runChecking(vm, copy)
        assertEquals(BackupOutcome.Restored(3, 2), vm.state.value.outcome)
    }

    @Test fun stepped_aReAskedUndoQuestion_showsOnlyOnceThePageIsFree() {
        val (vm, copy, io) = stepped()
        keptCopy(vm, copy, io)
        vm.askUndo()
        io.runChecking(vm, copy)
        // The copy changes under the question (written directly, as another restore would).
        File(safetyDir, SafetyCopy.FILE_NAME).writeBytes(fileOf(another))
        vm.confirmUndo()
        io.runChecking(vm, copy)
        assertEquals(2, vm.state.value.undoQuestion!!.players)
        assertNull(vm.state.value.work)
    }

    // --- A yes that finishes after the page was left ---

    @Test fun aRestoreReAskedAfterThePageWasLeft_dropsTheQuestion() {
        val (vm, copy, io) = stepped()
        io.runChecking(vm, copy)
        documents.files["content://picked"] = fileOf(inFile)
        vm.restoreFrom("content://picked")
        io.runChecking(vm, copy)
        players.replaceAllStored(onPhone.players + person("p-wilhelmina", created = 2))
        vm.confirmRestore()
        vm.pageClosed() // left before the yes got the lock
        io.runChecking(vm, copy)
        assertNull("No question from the last visit", vm.state.value.restoreQuestion)
        assertNull(vm.state.value.work)
        assertTrue(backup.replaced.isEmpty())
        vm.confirmRestore() // nothing to say yes to
        io.runChecking(vm, copy)
        assertTrue(backup.replaced.isEmpty())
    }

    @Test fun anUndoReAskedAfterThePageWasLeft_dropsTheQuestion() {
        val (vm, copy, io) = stepped()
        keptCopy(vm, copy, io)
        vm.askUndo()
        io.runChecking(vm, copy)
        File(safetyDir, SafetyCopy.FILE_NAME).writeBytes(fileOf(another))
        vm.confirmUndo()
        vm.pageClosed()
        io.runChecking(vm, copy)
        assertNull(vm.state.value.undoQuestion)
        assertNull(vm.state.value.work)
        assertEquals("Nothing put back", inFile.players.toSet(), players.storedNow().toSet())
    }

    @Test fun aRestoreThatFinishesAfterThePageWasLeft_stillSaysItWasRestored() {
        val (vm, copy, io) = stepped()
        io.runChecking(vm, copy)
        documents.files["content://picked"] = fileOf(inFile)
        vm.restoreFrom("content://picked")
        io.runChecking(vm, copy)
        vm.confirmRestore()
        vm.pageClosed()
        io.runChecking(vm, copy)
        assertEquals(BackupOutcome.Restored(3, 2), vm.state.value.outcome)
        assertTrue(vm.state.value.copyKept)
    }

    // --- Every visit checks for a leftover, not only the first ---

    @Test fun eachVisit_forgetsACopyThatEqualsThePhone() {
        val stuck = StuckCopy().apply { stuck = false }
        sharedSafety = stuck
        val vm = BackupViewModel(backup, games, stuck, documents, { NOW }, { LONDON }, "TeamBayes test", dispatcher)
        vm.pageOpened()
        vm.restore()
        vm.askUndo()
        stuck.stuck = true // the undo's own delete fails
        vm.confirmUndo()
        assertEquals(BackupOutcome.UndoneCopyLeft(2, 1), vm.state.value.outcome)
        assertEquals("Remove only: it has been put back", SafetyCopy.Kind.PUT_BACK, vm.state.value.copyKind)
        assertNotNull("Left behind, equal to the phone", safetyCopyText())
        stuck.stuck = false
        vm.pageClosed()
        vm.pageOpened() // the next visit, same ViewModel
        assertNull(safetyCopyText())
        assertFalse(vm.state.value.copyKept)
    }

    @Test fun anUndoWhoseDeleteFailsOnce_triesAgainAtOnce() {
        var failures = 1
        val flaky = object : SafetyCopy(safetyDir, dispatcher) {
            override suspend fun delete() {
                if (failures-- > 0) throw IOException("busy") else super.delete()
            }
        }
        val vm = BackupViewModel(backup, games, flaky, documents, { NOW }, { LONDON }, "TeamBayes test", dispatcher).also { it.pageOpened() }
        vm.restore()
        vm.askUndo()
        vm.confirmUndo()
        assertEquals(BackupOutcome.Undone(2, 1), vm.state.value.outcome)
        assertNull(safetyCopyText())
        assertFalse(vm.state.value.copyKept)
    }

    @Test fun rotation_isNotANewVisit() {
        var reads = 0
        val counting = object : SafetyCopy(safetyDir, dispatcher) {
            override suspend fun read(): String? = super.read().also { reads++ }
        }
        val vm = BackupViewModel(backup, games, counting, documents, { NOW }, { LONDON }, "TeamBayes test", dispatcher)
        vm.pageOpened()
        assertEquals("The visit's check ran once", 1, reads)
        vm.pageOpened() // the page composed again after rotation: pageClosed wasn't called
        assertEquals("Rotation adds no check", 1, reads)
        vm.pageClosed()
        vm.pageOpened()
        assertEquals("A real new visit checks again", 2, reads)
    }

    @Test fun backClosesThePageTwice_andTheSecondKeepsAnOutcomeThatArrivedBetween() {
        val replacing = CompletableDeferred<Unit>()
        val slow = object : BackupRepository by backup {
            override suspend fun replaceAll(snapshot: Snapshot) {
                replacing.await()
                backup.replaceAll(snapshot)
            }
        }
        val vm = BackupViewModel(slow, games, safety(), documents, { NOW }, { LONDON }, "TeamBayes test", dispatcher).also { it.pageOpened() }
        vm.restore()
        vm.pageClosed() // Back's own handler
        replacing.complete(Unit) // the restore finishes in between
        assertEquals(BackupOutcome.Restored(3, 2), vm.state.value.outcome)
        vm.pageClosed() // then the page leaves the screen
        assertEquals("Still shown, as on first run it moves the app on", BackupOutcome.Restored(3, 2), vm.state.value.outcome)
    }

    @Test fun aPhoneWhoseDataCantBeExported_isAskedReplaceAnyway_andCanStillRestore() {
        phoneHolds(onPhone.copy(players = onPhone.players.map { if (it.id == "p-bramwell") it.copy(startingMu = Double.NaN) else it }))
        val vm = viewModel()
        documents.files["content://picked"] = fileOf(inFile)
        vm.restoreFrom("content://picked")
        assertNull(vm.state.value.work)
        assertEquals(BackupProblem.BadPlayer(2, "startingMu"), vm.state.value.restoreQuestion!!.noCopy)
        vm.confirmRestore()
        assertEquals(BackupOutcome.Restored(3, 2), vm.state.value.outcome)
        assertFalse("No copy, so no undo", vm.state.value.copyKept)
    }

    // --- Keep that fails says so ---

    @Test fun keepRestored_thatCantRemoveTheCopy_saysSo_andKeepsTheOffer() {
        val stuck = StuckCopy().apply { stuck = false }
        val vm = BackupViewModel(backup, games, stuck, documents, { NOW }, { LONDON }, "TeamBayes test", dispatcher).also { it.pageOpened() }
        vm.restore()
        stuck.stuck = true
        vm.keepRestored()
        assertEquals(BackupOutcome.KeepFailed, vm.state.value.outcome)
        assertEquals(R.string.backup_keep_failed, (BackupOutcome.KeepFailed.sentence { "" } as Words.Text).id)
        assertTrue(BackupOutcome.KeepFailed.isProblem)
        assertTrue(vm.state.value.copyKept)
        assertNull(vm.state.value.work)
    }

    @Test fun keepRestored_whileBusy_isIgnored() {
        val vm = viewModel()
        vm.restore()
        vm.askUndo()
        val gate = CompletableDeferred<Unit>()
        backup.gate = gate
        vm.confirmUndo()
        vm.keepRestored() // during the undo
        gate.complete(Unit)
        assertEquals(BackupOutcome.Undone(2, 1), vm.state.value.outcome)
        assertEquals(onPhone.players.toSet(), players.storedNow().toSet())
    }

    @Test fun aCopyLeftByAppClosingBeforeTheReplace_isForgotten_soNoFalseUndoIsOffered() = kotlinx.coroutines.test.runTest(dispatcher) {
        // The copy was written, then Android closed the app before replaceAll ran.
        safety().save(String((BackupCodec.export(phoneNow(), NOW, LONDON, "TeamBayes test") as ExportResult.Ready).bytes))
        val vm = viewModel()
        assertNull(vm.state.value.undoSince)
        assertNull(safetyCopyText())
    }

    @Test fun theStartUpCheck_forgetsALeftoverCopy_beforeAGameCanMakeItLookReal() = kotlinx.coroutines.test.runTest(dispatcher) {
        // The copy was written, then Android closed the app before replaceAll ran.
        safety().save(String((BackupCodec.export(phoneNow(), NOW, LONDON, "TeamBayes test") as ExportResult.Ready).bytes))
        // The app starts: AppContainer.forgetLeftoverSafetyCopy does exactly this.
        safety().lock.withLock { assertTrue(safety().forgetIfNothingToUndo(backup, NOW)) }
        // Then a game is finished on Match day, before the Backup page is ever opened.
        games.replaceAllFinals(onPhone.games + game("g-new", listOf("p-bramwell"), listOf("p-ottoline"), day = 3))
        val vm = viewModel()
        assertNull("No undo for a restore that never happened", vm.state.value.undoSince)
        assertNull(safetyCopyText())
    }

    @Test fun withoutTheStartUpCheck_aGameFinishedFirst_wouldLeaveAFalseOffer() = kotlinx.coroutines.test.runTest(dispatcher) {
        // Why the check runs at start-up: the page's own check is too late once the data moved on.
        safety().save(String((BackupCodec.export(phoneNow(), NOW, LONDON, "TeamBayes test") as ExportResult.Ready).bytes))
        games.replaceAllFinals(onPhone.games + game("g-new", listOf("p-bramwell"), listOf("p-ottoline"), day = 3))
        assertFalse(safety().lock.withLock { safety().forgetIfNothingToUndo(backup, NOW) })
        assertNotNull(safetyCopyText())
    }

    @Test fun aCopyThatDiffersFromThePhone_isKeptAndOffered() = kotlinx.coroutines.test.runTest(dispatcher) {
        safety().save(String((BackupCodec.export(another, NOW, LONDON, "TeamBayes test") as ExportResult.Ready).bytes))
        safety().markUndo() // its restore went through
        val vm = viewModel()
        assertUndoOffered(vm)
        assertNotNull(safetyCopyText())
    }

    @Test fun aDamagedLeftoverCopy_blocksRestore_untilKept_evenOnAnEmptyPhone() {
        phoneHolds(Snapshot(emptyList(), emptyList()))
        safetyDir.mkdirs()
        File(safetyDir, SafetyCopy.FILE_NAME).writeText("old")
        val vm = viewModel()
        assertUndoOffered(vm)
        vm.restore()
        assertEquals(BackupOutcome.UndoFirst, vm.state.value.outcome)
        vm.keepRestored()
        vm.restore()
        assertEquals(BackupOutcome.Restored(3, 2), vm.state.value.outcome)
    }

    // --- When no copy can be kept ---

    @Test fun restore_whenThePhonesDataCantBeCopied_asksReplaceAnyway_andOnYesRestoresWithNoUndo() {
        phoneHolds(overNinetyNineGoals())
        val vm = viewModel()
        documents.files["content://picked"] = fileOf(inFile)
        vm.restoreFrom("content://picked")
        val question = vm.state.value.restoreQuestion!!
        assertEquals(GameReason.BAD_GOALS, (question.noCopy as BackupProblem.BadGame).reason)

        vm.confirmRestore()
        assertEquals(BackupOutcome.Restored(3, 2), vm.state.value.outcome)
        assertEquals(listOf(inFile), backup.replaced)
        assertNull(safetyCopyText())
        assertNull(vm.state.value.undoSince)
        // And the phone isn't locked out: it can back up and restore again.
        vm.restore(another)
        assertEquals(BackupOutcome.Restored(2, 1), vm.state.value.outcome)
    }

    @Test fun restore_whenThePhonesDataCantBeCopied_cancelChangesNothing() {
        phoneHolds(overNinetyNineGoals())
        val vm = viewModel()
        documents.files["content://picked"] = fileOf(inFile)
        vm.restoreFrom("content://picked")
        vm.cancelRestore()
        vm.confirmRestore()
        assertTrue(backup.replaced.isEmpty())
    }

    @Test fun restore_dataThatBecameUncopyableAfterTheQuestion_asksAgainInsteadOfRestoring() {
        val vm = viewModel()
        documents.files["content://picked"] = fileOf(inFile)
        vm.restoreFrom("content://picked")
        assertNull(vm.state.value.restoreQuestion!!.noCopy)
        // Meanwhile a row no backup can hold appears.
        val bad = overNinetyNineGoals()
        games.replaceAllFinals(bad.games)

        vm.confirmRestore()
        assertTrue("Not restored on the first yes", backup.replaced.isEmpty())
        assertNull(vm.state.value.work)
        assertNotNull(vm.state.value.restoreQuestion!!.noCopy)
        vm.confirmRestore()
        assertEquals(listOf(inFile), backup.replaced)
        assertNull(safetyCopyText())
    }

    @Test fun aSecondViewModelStartingMidRestore_waitsForTheLock_andKeepsTheCopy() {
        // The first ViewModel has written its copy and is inside replaceAll.
        val replacing = CompletableDeferred<Unit>()
        val slow = object : BackupRepository by backup {
            override suspend fun replaceAll(snapshot: Snapshot) {
                replacing.await()
                backup.replaceAll(snapshot)
            }
        }
        val first = BackupViewModel(slow, games, safety(), documents, { NOW }, { LONDON }, "TeamBayes test", dispatcher).also { it.pageOpened() }
        first.restore()
        assertNotNull(safetyCopyText())
        // Right now the copy equals the phone. Another ViewModel starting here must not take
        // it for a leftover: it waits for the lock, so for the restore to finish.
        val second = viewModel()
        replacing.complete(Unit)
        assertEquals(BackupOutcome.Restored(3, 2), first.state.value.outcome)
        assertNotNull(safetyCopyText())
        assertUndoOffered(second)
    }

    @Test fun restore_no_changesNothing() {
        val vm = viewModel()
        documents.files["content://picked"] = fileOf(inFile)
        vm.restoreFrom("content://picked")
        vm.cancelRestore()
        assertNull(vm.state.value.restoreQuestion)
        vm.confirmRestore() // a late tap on the gone dialog
        assertTrue(backup.replaced.isEmpty())
        assertNull(safetyCopyText())
    }

    @Test fun restore_aFileThatIsntABackup_isRefused_withItsReason() {
        val vm = viewModel()
        documents.files["content://picked"] = "{ not a backup".toByteArray()
        vm.restoreFrom("content://picked")
        assertEquals(BackupProblem.NotJson, vm.state.value.refusal)
        assertNull(vm.state.value.restoreQuestion)
        assertNull(vm.state.value.work)
        vm.dismissRefusal()
        assertNull(vm.state.value.refusal)
        assertTrue(backup.replaced.isEmpty())
    }

    @Test fun restore_eachKindOfRefusal_comesThrough() {
        val cases = mapOf(
            """{"format":"something-else","version":1}""" to BackupProblem.NotABackup,
            """{"format":"teambayes-backup","version":99}""" to BackupProblem.NewerVersion(99),
            String(fileOf(inFile)).replace("\"Kazimir\"", "\"perpetua\"") to BackupProblem.DuplicateName("perpetua"),
        )
        cases.forEach { (text, problem) ->
            val vm = viewModel()
            documents.files["content://picked"] = text.toByteArray()
            vm.restoreFrom("content://picked")
            assertEquals(problem, vm.state.value.refusal)
        }
        val vm = viewModel()
        documents.tooBig = true
        vm.restoreFrom("content://picked")
        assertEquals(BackupProblem.TooBig, vm.state.value.refusal)
        assertTrue(backup.replaced.isEmpty())
    }

    @Test fun restore_aFileThatCantBeOpened_saysSo() {
        listOf(SecurityException("no"), FileNotFoundException("gone"), IOException("broken pipe")).forEach { failure ->
            documents.failRead = failure
            val vm = viewModel()
            vm.restoreFrom("content://picked")
            assertEquals(BackupOutcome.ReadFailed, vm.state.value.outcome)
            assertNull(vm.state.value.refusal)
            assertNull(vm.state.value.work)
        }
        assertTrue(backup.replaced.isEmpty())
    }

    @Test fun restore_whenThePhonesDataCantBeRead_saysSo() {
        val vm = viewModel()
        documents.files["content://picked"] = fileOf(inFile)
        backup.failSnapshot = true
        vm.restoreFrom("content://picked")
        assertEquals(BackupOutcome.RestoreFailed, vm.state.value.outcome)
        assertNull(vm.state.value.restoreQuestion)
    }

    @Test fun restore_aPendingGameBlocksIt_andIsShownUpFront() {
        games.seedPending(PendingGame("g-pending", at(10), at(10), Selection.GENERATED, listOf(PlayerGoals("p-ottoline", 0)), listOf(PlayerGoals("p-bramwell", 0)), null))
        val vm = viewModel()
        assertTrue(vm.state.value.pendingGame)

        vm.restore()
        assertEquals(BackupOutcome.PendingGame, vm.state.value.outcome)
        assertTrue(backup.replaced.isEmpty())
        assertNull(safetyCopyText())
        assertEquals(onPhone.players.toSet(), players.storedNow().toSet())
    }

    @Test fun restore_refusedByStorageForAPendingGame_dropsTheCopyItJustMade() {
        backup.pendingGameBlocks = true // the pending game appeared after the check
        val vm = viewModel()
        vm.restore()
        assertEquals(BackupOutcome.PendingGame, vm.state.value.outcome)
        assertNull(safetyCopyText())
        assertNull(vm.state.value.undoSince)
    }

    @Test fun restore_aFailedReplace_leavesTheDataAndSaysSo() {
        backup.failReplace = true
        val vm = viewModel()
        vm.restore()
        assertEquals(BackupOutcome.RestoreFailed, vm.state.value.outcome)
        assertEquals(onPhone.players.toSet(), players.storedNow().toSet())
        assertEquals(onPhone.games, games.finalGames.value)
        // Nothing to undo: the phone still holds what the copy held.
        assertNull(safetyCopyText())
        assertNull(vm.state.value.undoSince)
    }

    @Test fun restore_whenTheCopyCantBeWritten_stopsBeforeReplacing() {
        // A file where the folder should be: the copy can't be made.
        safetyDir.writeText("in the way")
        val vm = viewModel()
        vm.restore()
        assertEquals(BackupOutcome.SafetyCopyFailed, vm.state.value.outcome)
        assertTrue(backup.replaced.isEmpty())
        assertEquals(onPhone.players.toSet(), players.storedNow().toSet())
    }

    @Test fun restore_whileTheReplaceRuns_isBusy() {
        val vm = viewModel()
        documents.files["content://picked"] = fileOf(inFile)
        vm.restoreFrom("content://picked")
        val gate = CompletableDeferred<Unit>()
        backup.gate = gate
        vm.confirmRestore()
        assertEquals(BackupWork.RESTORING, vm.state.value.work)
        assertTrue(vm.state.value.busy)
        vm.confirmRestore() // a second tap: nothing waiting any more
        gate.complete(Unit)
        assertEquals(1, backup.replaced.size)
        assertNull(vm.state.value.work)
    }

    // --- Undo ---

    @Test fun undo_asksWithTheCopysCounts_thenPutsItBack() {
        val vm = viewModel()
        vm.restore()
        vm.askUndo()
        val question = vm.state.value.undoQuestion!!
        assertEquals(2, question.players)
        assertEquals(1, question.games)

        vm.confirmUndo()
        assertEquals(BackupOutcome.Undone(players = 2, games = 1), vm.state.value.outcome)
        assertEquals(onPhone.players.toSet(), players.storedNow().toSet())
        assertEquals(onPhone.games, games.finalGames.value)
        assertNull(safetyCopyText())
        assertNull(vm.state.value.undoSince)
        assertNull(vm.state.value.undoQuestion)
    }

    @Test fun undo_offerSurvivesTheAppBeingClosed() {
        viewModel().restore()
        // A new ViewModel, as after process death, finds the copy on disk.
        val later = viewModel()
        assertUndoOffered(later)
        later.askUndo()
        later.confirmUndo()
        assertEquals(BackupOutcome.Undone(2, 1), later.state.value.outcome)
    }

    @Test fun undo_cancelled_keepsTheOffer() {
        val vm = viewModel()
        vm.restore()
        vm.askUndo()
        vm.cancelUndo()
        assertNull(vm.state.value.undoQuestion)
        vm.confirmUndo()
        assertEquals(1, backup.replaced.size)
        assertUndoOffered(vm)
    }

    @Test fun keepRestored_deletesTheCopy_andTheOffer() {
        val vm = viewModel()
        vm.restore()
        vm.keepRestored()
        assertNull(safetyCopyText())
        assertNull(vm.state.value.undoSince)
        vm.askUndo()
        assertNull(vm.state.value.undoQuestion)
    }

    @Test fun undo_aDamagedCopy_saysSo() {
        val vm = viewModel()
        vm.restore()
        File(safetyDir, SafetyCopy.FILE_NAME).writeText("{ damaged")
        vm.askUndo()
        assertEquals(BackupOutcome.UndoCopyUnreadable, vm.state.value.outcome)
        assertNull(vm.state.value.undoQuestion)
    }

    @Test fun undo_aFailedReplace_keepsTheRestoredDataAndTheOffer() {
        val vm = viewModel()
        vm.restore()
        vm.askUndo()
        backup.failReplace = true
        vm.confirmUndo()
        assertEquals(BackupOutcome.UndoFailed, vm.state.value.outcome)
        assertEquals(inFile.players.toSet(), players.storedNow().toSet())
        assertNotNull(safetyCopyText())
        assertEquals("Still an undo", SafetyCopy.Kind.UNDO, vm.state.value.copyKind)
        backup.failReplace = false
        vm.askUndo()
        assertNotNull("And offered as one", vm.state.value.undoQuestion)
    }

    @Test fun undo_whoseNoteCantBeWritten_changesNothing_andStaysOnOffer() = folderStuck {
        val vm = viewModel()
        vm.restore()
        vm.askUndo()
        temp.root.setWritable(false) // the note, beside the copy's folder, can't be written
        vm.confirmUndo()
        assertEquals(BackupOutcome.UndoFailed, vm.state.value.outcome)
        assertEquals("Nothing put back", inFile.players.toSet(), players.storedNow().toSet())
        assertEquals(SafetyCopy.Kind.UNDO, vm.state.value.copyKind)
        temp.root.setWritable(true)
        vm.askUndo()
        assertNotNull(vm.state.value.undoQuestion)
        vm.confirmUndo()
        assertEquals(BackupOutcome.Undone(2, 1), vm.state.value.outcome)
    }

    @Test fun undo_aPendingGameBlocksIt() {
        val vm = viewModel()
        vm.restore()
        vm.askUndo()
        games.seedPending(PendingGame("g-pending", at(10), at(10), Selection.GENERATED, listOf(PlayerGoals("p-perpetua", 0)), listOf(PlayerGoals("p-kazimir", 0)), null))
        vm.confirmUndo()
        assertEquals(BackupOutcome.PendingGame, vm.state.value.outcome)
        assertEquals(inFile.players.toSet(), players.storedNow().toSet())
        assertNotNull(safetyCopyText())
    }

    @Test fun leavingThePageWhileABackupIsGettingReady_neverOpensThePickerLater() {
        val gate = CompletableDeferred<Unit>()
        backup.gate = gate
        val vm = viewModel()
        vm.prepareBackUp()
        assertEquals(BackupWork.SAVING, vm.state.value.work)
        vm.pageClosed() // back, another tab, or the Players tab tapped again
        assertNull(vm.state.value.work)
        gate.complete(Unit)
        assertNull("No picker opens on its own", vm.state.value.savePickerName)
        assertNull(vm.state.value.outcome)

        // Back on the page, a tap works as usual, with data read now.
        backup.gate = null
        vm.prepareBackUp()
        assertNotNull(vm.state.value.savePickerName)
    }

    @Test fun leavingThePageWithThePickerAskedFor_forgetsIt_andItsBytes() {
        val vm = viewModel()
        vm.prepareBackUp()
        assertNotNull(vm.state.value.savePickerName)
        vm.pageClosed()
        assertNull(vm.state.value.savePickerName)
        // Another game is recorded meanwhile. A late answer from a picker writes what's
        // there now, not the bytes made before the page was left.
        games.replaceAllFinals(onPhone.games + game("g-new", listOf("p-bramwell"), listOf("p-ottoline"), day = 3))
        vm.backUpTo("content://out")
        assertEquals(BackupOutcome.Saved(2, 2), vm.state.value.outcome)
    }

    @Test fun leavingThePage_forgetsTheLastOutcome_butNotTheUndoOffer() {
        val vm = viewModel()
        vm.restore()
        vm.pageClosed()
        assertNull(vm.state.value.outcome)
        assertUndoOffered(vm)
    }

    private fun assertNotNullText(text: String?): String {
        assertNotNull("expected a safety copy", text)
        return text!!
    }
}
