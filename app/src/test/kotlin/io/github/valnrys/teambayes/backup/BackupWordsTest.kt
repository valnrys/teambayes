package io.github.valnrys.teambayes.backup

import io.github.valnrys.teambayes.R
import io.github.valnrys.teambayes.data.backup.BackupProblem
import io.github.valnrys.teambayes.data.backup.BackupSummary
import io.github.valnrys.teambayes.data.backup.GameReason
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every problem and outcome has its own words; a new one fails to compile until it does. */
class BackupWordsTest {

    private val may14: Instant = Instant.parse("2026-05-14T11:00:00Z")
    private fun day(instant: Instant) = if (instant == may14) "14 May 2026" else "some day"

    /** One of every kind of problem. */
    private val everyProblem: List<BackupProblem> = listOf(
        BackupProblem.TooBig,
        BackupProblem.NotJson,
        BackupProblem.NotABackup,
        BackupProblem.NewerVersion(2),
        BackupProblem.BadField("players"),
        BackupProblem.NoPlayers,
        BackupProblem.DuplicateName("Ottoline"),
        BackupProblem.BadPlayer(3, "name"),
        BackupProblem.DuplicateId("p-bramwell"),
        BackupProblem.BadGame(13, may14, GameReason.UNKNOWN_PLAYER),
    )

    /**
     * Names each kind. No `else`: a new kind of problem stops this test compiling, and
     * [everyKindIsCovered] then fails until [everyProblem] has one.
     */
    private fun kind(problem: BackupProblem): String = when (problem) {
        BackupProblem.TooBig -> "TooBig"
        BackupProblem.NotJson -> "NotJson"
        BackupProblem.NotABackup -> "NotABackup"
        is BackupProblem.NewerVersion -> "NewerVersion"
        is BackupProblem.BadField -> "BadField"
        BackupProblem.NoPlayers -> "NoPlayers"
        is BackupProblem.DuplicateName -> "DuplicateName"
        is BackupProblem.BadPlayer -> "BadPlayer"
        is BackupProblem.DuplicateId -> "DuplicateId"
        is BackupProblem.BadGame -> "BadGame"
    }

    @Test fun everyKindIsCovered() {
        assertEquals(10, everyProblem.map(::kind).toSet().size)
    }

    @Test fun topLevelProblems_haveTheAgreedSentences() {
        val expected = mapOf(
            BackupProblem.TooBig to Words.Text(R.string.backup_problem_too_big),
            BackupProblem.NotJson to Words.Text(R.string.backup_problem_not_json),
            BackupProblem.NotABackup to Words.Text(R.string.backup_problem_not_a_backup),
            BackupProblem.NewerVersion(2) to Words.Text(R.string.backup_problem_newer_version),
            BackupProblem.BadField("players") to Words.Text(R.string.backup_problem_bad_field, listOf("players")),
            BackupProblem.NoPlayers to Words.Text(R.string.backup_problem_no_players),
            BackupProblem.DuplicateName("Ottoline") to Words.Text(R.string.backup_problem_duplicate_name, listOf("Ottoline")),
            BackupProblem.DuplicateId("p-bramwell") to Words.Text(R.string.backup_problem_duplicate_id),
        )
        expected.forEach { (problem, words) -> assertEquals(problem.toString(), words, problem.sentence(::day)) }
    }

    @Test fun playerProblems_sayWhichField() {
        assertEquals(Words.Text(R.string.backup_problem_player_name, listOf(3)), BackupProblem.BadPlayer(3, "name").sentence(::day))
        assertEquals(Words.Text(R.string.backup_problem_player_mu, listOf(3)), BackupProblem.BadPlayer(3, "startingMu").sentence(::day))
        assertEquals(Words.Text(R.string.backup_problem_player_date, listOf(3)), BackupProblem.BadPlayer(3, "createdAt").sentence(::day))
        assertEquals(Words.Text(R.string.backup_problem_player_other, listOf(3, "active")), BackupProblem.BadPlayer(3, "active").sentence(::day))
    }

    @Test fun everyGameReason_hasASentence_namingTheGameAndItsDate() {
        val game = Words.Text(R.string.backup_game_dated, listOf(13, "14 May 2026"))
        GameReason.entries.forEach { reason ->
            val words = BackupProblem.BadGame(13, may14, reason, playerName = "Bramwell", field = "source").sentence(::day)
            val expected = when (reason) {
                GameReason.UNKNOWN_PLAYER -> Words.Text(R.string.backup_problem_game_unknown_player, listOf(game))
                GameReason.PLAYER_TWICE -> Words.Text(R.string.backup_problem_game_player_twice, listOf(game, "Bramwell"))
                GameReason.EMPTY_SIDE -> Words.Text(R.string.backup_problem_game_empty_side, listOf(game))
                GameReason.TOO_MANY_PLAYERS -> Words.Text(R.string.backup_problem_game_too_many, listOf(game))
                GameReason.BAD_GOALS -> Words.Text(R.string.backup_problem_game_goals, listOf(game, "Bramwell"))
                GameReason.BAD_SCORE -> Words.Text(R.string.backup_problem_game_score, listOf(game))
                GameReason.SCORE_NOT_WINNER -> Words.Text(R.string.backup_problem_game_score_not_winner, listOf(game))
                GameReason.BAD_WINNER -> Words.Text(R.string.backup_problem_game_winner, listOf(game))
                GameReason.BAD_SELECTION -> Words.Text(R.string.backup_problem_game_selection, listOf(game))
                GameReason.FUTURE_DATE -> Words.Text(R.string.backup_problem_game_future, listOf(game))
                GameReason.BAD_DATE -> Words.Text(R.string.backup_problem_game_bad_date, listOf(game))
                GameReason.BAD_FIELD -> Words.Text(R.string.backup_problem_game_field, listOf(game, "source"))
            }
            assertEquals(reason.name, expected, words)
        }
    }

    @Test fun gameProblems_withoutADateOrName_stillReadWell() {
        val game = Words.Text(R.string.backup_game, listOf(4))
        val sentences = GameReason.entries.associateWith { BackupProblem.BadGame(4, null, it).sentence(::day) }
        sentences.values.forEach { words ->
            words as Words.Text
            assertEquals(listOf(game), words.args)
        }
        assertEquals(R.string.backup_problem_game_a_player_twice, (sentences.getValue(GameReason.PLAYER_TWICE) as Words.Text).id)
        assertEquals(R.string.backup_problem_game_a_player_goals, (sentences.getValue(GameReason.BAD_GOALS) as Words.Text).id)
        assertEquals(R.string.backup_problem_game_damaged, (sentences.getValue(GameReason.BAD_FIELD) as Words.Text).id)
    }

    @Test fun outcomes_successAndProblems() {
        // Every case of the sealed type, read from the class itself, so a new outcome can't be
        // left out: objects are used as they are, and each data class needs a sample here.
        val samples = mapOf<Class<*>, BackupOutcome>(
            BackupOutcome.Saved::class.java to BackupOutcome.Saved(12, 34),
            BackupOutcome.CantBackUp::class.java to BackupOutcome.CantBackUp(BackupProblem.NoPlayers),
            BackupOutcome.Restored::class.java to BackupOutcome.Restored(17, 26),
            BackupOutcome.Undone::class.java to BackupOutcome.Undone(2, 1),
            BackupOutcome.UndoneCopyLeft::class.java to BackupOutcome.UndoneCopyLeft(2, 1),
        )
        val all = BackupOutcome::class.java.permittedSubclasses.map { case ->
            samples[case] ?: (runCatching { case.getField("INSTANCE").get(null) }.getOrNull() as? BackupOutcome)
                ?: throw AssertionError("Add a sample of ${case.simpleName} to this test")
        }
        assertTrue("Read the cases", all.size >= 17)
        assertTrue(BackupOutcome.SaveNotOpened in all)
        assertEquals(all.size, all.map { it.sentence(::day) }.toSet().size)
        assertEquals(
            Words.Text(R.string.backup_saved, listOf(Words.Count(R.plurals.backup_players, 12), Words.Count(R.plurals.backup_games, 34))),
            BackupOutcome.Saved(12, 34).sentence(::day),
        )
        assertEquals(
            Words.Text(R.string.backup_saved_unfinished, listOf(Words.Count(R.plurals.backup_players, 12), Words.Count(R.plurals.backup_games, 34))),
            BackupOutcome.Saved(12, 34, unfinishedLeftOut = true).sentence(::day),
        )
        assertFalse(BackupOutcome.Saved(12, 34, unfinishedLeftOut = true).isProblem)
        assertEquals(setOf(BackupOutcome.Saved(12, 34), BackupOutcome.Restored(17, 26), BackupOutcome.Undone(2, 1)), all.filterNot { it.isProblem }.toSet())
    }

    @Test fun confirmation_neverSaysSavedOnADateStillToCome_andFlagsGamesAhead() {
        val zone = ZoneId.of("Europe/London")
        val summary = BackupSummary(
            players = 2,
            games = 1,
            firstPlayed = Instant.parse("2027-03-01T11:00:00Z"),
            lastPlayed = Instant.parse("2027-03-01T11:00:00Z"),
            exportedAt = Instant.parse("2027-03-01T12:00:00Z"),
            gamesWithoutScore = 0,
        )
        // Made on a phone whose clock ran two months ahead, opened on 1 January.
        val ahead = RestoreQuestion(summary, 0, 0, askedAt = Instant.parse("2027-01-01T12:00:00Z")).lines(zone)
        assertEquals(R.string.backup_summary_file_dated, (ahead[1] as Words.Text).id)
        assertEquals(Words.Text(R.string.backup_summary_games_ahead), ahead[2])

        // Opened in March: all as normal.
        val inTime = RestoreQuestion(summary, 0, 0, askedAt = Instant.parse("2027-03-01T12:00:05Z")).lines(zone)
        assertEquals(R.string.backup_summary_exported, (inTime[1] as Words.Text).id)
        assertFalse(Words.Text(R.string.backup_summary_games_ahead) in inTime)

        // A game less than a day ahead (time zones, a slightly fast clock) isn't flagged.
        val slightly = RestoreQuestion(summary, 0, 0, askedAt = Instant.parse("2027-03-01T00:00:00Z")).lines(zone)
        assertEquals(R.string.backup_summary_file_dated, (slightly[1] as Words.Text).id)
        assertFalse(Words.Text(R.string.backup_summary_games_ahead) in slightly)
    }

    @Test fun confirmation_listsTheSummary_andWhatIsReplaced() {
        val zone = ZoneId.of("Europe/London")
        val summary = BackupSummary(
            players = 17,
            games = 26,
            firstPlayed = Instant.parse("2026-05-14T11:00:00Z"),
            lastPlayed = Instant.parse("2026-12-09T12:00:00Z"),
            exportedAt = Instant.parse("2027-01-01T18:30:05Z"),
            gamesWithoutScore = 5,
        )
        val lines = RestoreQuestion(summary, phonePlayers = 12, phoneGames = 40).lines(zone)
        assertEquals(4, lines.size)
        assertEquals(R.string.backup_summary_range, (lines[0] as Words.Text).id)
        assertEquals(R.string.backup_summary_exported, (lines[1] as Words.Text).id)
        assertEquals(Words.Count(R.plurals.backup_summary_unscored, 5), lines[2])
        assertEquals(
            Words.Text(R.string.backup_confirm_replaces, listOf(Words.Count(R.plurals.backup_players, 12), Words.Count(R.plurals.backup_games, 40))),
            lines[3],
        )

        val fresh = RestoreQuestion(summary.copy(gamesWithoutScore = 0), phonePlayers = 0, phoneGames = 0).lines(zone)
        assertEquals(3, fresh.size)
        assertEquals(Words.Text(R.string.backup_confirm_nothing_to_replace), fresh.last())

        val noGames = RestoreQuestion(summary.copy(games = 0, firstPlayed = null, lastPlayed = null, gamesWithoutScore = 0), 0, 0).lines(zone)
        assertEquals(R.string.backup_summary_no_games, (noGames[0] as Words.Text).id)

        val oneDay = RestoreQuestion(summary.copy(lastPlayed = summary.firstPlayed), 0, 0).lines(zone)
        assertEquals(R.string.backup_summary_one_day, (oneDay[0] as Words.Text).id)
        assertTrue((oneDay[0] as Words.Text).args.size == 3)

        // No copy can be kept: it says what's replaced, why no copy, and asks "Replace anyway?".
        val noCopy = RestoreQuestion(summary, 12, 40, noCopy = BackupProblem.NoPlayers).lines(zone)
        assertEquals(
            listOf(
                Words.Text(R.string.backup_confirm_replaces_no_copy, listOf(Words.Count(R.plurals.backup_players, 12), Words.Count(R.plurals.backup_games, 40))),
                Words.Text(R.string.backup_no_copy_reason, listOf(Words.Text(R.string.backup_problem_no_players))),
                Words.Text(R.string.backup_no_copy_question),
            ),
            noCopy.takeLast(3),
        )
    }
}
