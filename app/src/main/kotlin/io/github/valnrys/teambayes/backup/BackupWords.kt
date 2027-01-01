package io.github.valnrys.teambayes.backup

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import io.github.valnrys.teambayes.R
import io.github.valnrys.teambayes.data.backup.BackupProblem
import io.github.valnrys.teambayes.data.backup.GameReason
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Words to show, not yet looked up: a string resource and what fills it. An argument may
 * itself be [Words] ("Game 13 (14 May 2026)" inside a sentence about that game).
 *
 * Kept as plain values so the mapping from a problem to its sentence is tested on the
 * laptop, without Android's resources.
 */
sealed interface Words {
    /** A string resource, with its arguments. */
    data class Text(@param:StringRes val id: Int, val args: List<Any> = emptyList()) : Words

    /** A plural resource for [count], which is also its `%1$d`. */
    data class Count(@param:PluralsRes val id: Int, val count: Int) : Words
}

/** Looks up [Words], filling nested ones first. */
@Composable
fun Words.resolve(): String = when (this) {
    is Words.Text -> {
        val filled = args.map { if (it is Words) it.resolve() else it }
        if (filled.isEmpty()) stringResource(id) else stringResource(id, *filled.toTypedArray())
    }
    is Words.Count -> pluralStringResource(id, count, count)
}

/** A day as the rest of the app shows one: "14 May 2026" (in the phone's language). */
internal fun Instant.asDay(zone: ZoneId): String =
    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(atZone(zone).toLocalDate())

/** A moment with its time: "1 Jan 2027, 18:30". */
internal fun Instant.asDayAndTime(zone: ZoneId): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).format(atZone(zone))

internal fun players(count: Int) = Words.Count(R.plurals.backup_players, count)

internal fun games(count: Int) = Words.Count(R.plurals.backup_games, count)

/**
 * The one sentence saying why a file can't be restored, as agreed for each problem. The
 * dialog adds the title "Can't restore this file" and "Nothing on this phone was changed."
 *
 * Every branch is listed with no `else`, so a new kind of problem doesn't compile until
 * it has words.
 *
 * @param day how to show a game's date, such as "14 May 2026".
 */
fun BackupProblem.sentence(day: (Instant) -> String): Words = when (this) {
    BackupProblem.TooBig -> Words.Text(R.string.backup_problem_too_big)
    BackupProblem.NotJson -> Words.Text(R.string.backup_problem_not_json)
    BackupProblem.NotABackup -> Words.Text(R.string.backup_problem_not_a_backup)
    is BackupProblem.NewerVersion -> Words.Text(R.string.backup_problem_newer_version)
    is BackupProblem.BadField -> Words.Text(R.string.backup_problem_bad_field, listOf(field))
    BackupProblem.NoPlayers -> Words.Text(R.string.backup_problem_no_players)
    is BackupProblem.DuplicateName -> Words.Text(R.string.backup_problem_duplicate_name, listOf(name))
    is BackupProblem.BadPlayer -> when (field) {
        "name" -> Words.Text(R.string.backup_problem_player_name, listOf(index))
        "startingMu" -> Words.Text(R.string.backup_problem_player_mu, listOf(index))
        "createdAt" -> Words.Text(R.string.backup_problem_player_date, listOf(index))
        else -> Words.Text(R.string.backup_problem_player_other, listOf(index, field))
    }
    is BackupProblem.DuplicateId -> Words.Text(R.string.backup_problem_duplicate_id)
    is BackupProblem.BadGame -> gameSentence(day)
}

private fun BackupProblem.BadGame.gameSentence(day: (Instant) -> String): Words {
    val game = playedAt?.let { Words.Text(R.string.backup_game_dated, listOf(index, day(it))) }
        ?: Words.Text(R.string.backup_game, listOf(index))
    fun about(@StringRes id: Int) = Words.Text(id, listOf(game))
    fun aboutPlayer(@StringRes named: Int, @StringRes unnamed: Int) =
        playerName?.let { Words.Text(named, listOf(game, it)) } ?: about(unnamed)
    return when (reason) {
        GameReason.UNKNOWN_PLAYER -> about(R.string.backup_problem_game_unknown_player)
        GameReason.PLAYER_TWICE -> aboutPlayer(R.string.backup_problem_game_player_twice, R.string.backup_problem_game_a_player_twice)
        GameReason.EMPTY_SIDE -> about(R.string.backup_problem_game_empty_side)
        GameReason.TOO_MANY_PLAYERS -> about(R.string.backup_problem_game_too_many)
        GameReason.BAD_GOALS -> aboutPlayer(R.string.backup_problem_game_goals, R.string.backup_problem_game_a_player_goals)
        GameReason.BAD_SCORE -> about(R.string.backup_problem_game_score)
        GameReason.BAD_WINNER -> about(R.string.backup_problem_game_winner)
        GameReason.SCORE_NOT_WINNER -> about(R.string.backup_problem_game_score_not_winner)
        GameReason.BAD_SELECTION -> about(R.string.backup_problem_game_selection)
        GameReason.FUTURE_DATE -> about(R.string.backup_problem_game_future)
        GameReason.BAD_DATE -> about(R.string.backup_problem_game_bad_date)
        GameReason.BAD_FIELD -> field?.let { Words.Text(R.string.backup_problem_game_field, listOf(game, it)) }
            ?: about(R.string.backup_problem_game_damaged)
    }
}

/**
 * The line saying how the last request ended. Every branch listed, no `else`.
 *
 * @param day how to show a game's date, for a backup refused because of one game.
 */
fun BackupOutcome.sentence(day: (Instant) -> String): Words = when (this) {
    is BackupOutcome.Saved -> Words.Text(
        if (unfinishedLeftOut) R.string.backup_saved_unfinished else R.string.backup_saved,
        listOf(players(players), games(games)),
    )
    BackupOutcome.SaveFailed -> Words.Text(R.string.backup_save_failed)
    BackupOutcome.SaveFailedFileLeft -> Words.Text(R.string.backup_save_failed_file_left)
    BackupOutcome.SaveNotOpened -> Words.Text(R.string.backup_save_not_opened)
    is BackupOutcome.CantBackUp ->
        Words.Text(if (fileLeft) R.string.backup_cant_back_up_file_left else R.string.backup_cant_back_up, listOf(problem.sentence(day)))
    BackupOutcome.ReadFailed -> Words.Text(R.string.backup_read_failed)
    BackupOutcome.NoFilePicker -> Words.Text(R.string.backup_no_file_picker)
    is BackupOutcome.Restored -> Words.Text(R.string.backup_restored, listOf(players(players), games(games)))
    BackupOutcome.RestoreFailed -> Words.Text(R.string.backup_restore_failed)
    BackupOutcome.RestoreFailedCopyLeft -> Words.Text(R.string.backup_restore_failed_copy_left)
    BackupOutcome.KeepFailed -> Words.Text(R.string.backup_keep_failed)
    BackupOutcome.SafetyCopyFailed -> Words.Text(R.string.backup_safety_copy_failed)
    BackupOutcome.PendingGame -> Words.Text(R.string.backup_pending_game)
    is BackupOutcome.Undone -> Words.Text(R.string.backup_undone, listOf(players(players), games(games)))
    is BackupOutcome.UndoneCopyLeft -> Words.Text(R.string.backup_undone_copy_left, listOf(players(players), games(games)))
    BackupOutcome.UndoFailed -> Words.Text(R.string.backup_undo_failed)
    BackupOutcome.UndoCopyUnreadable -> Words.Text(R.string.backup_undo_unreadable)
    BackupOutcome.UndoFirst -> Words.Text(R.string.backup_undo_first)
    BackupOutcome.RemoveCopyFirst -> Words.Text(R.string.backup_remove_copy_first)
}

/** True for outcomes that are a problem, drawn with a warning (as well as their words). */
val BackupOutcome.isProblem: Boolean
    get() = when (this) {
        is BackupOutcome.Saved, is BackupOutcome.Restored, is BackupOutcome.Undone -> false
        BackupOutcome.SaveFailed, BackupOutcome.SaveFailedFileLeft, BackupOutcome.SaveNotOpened, is BackupOutcome.CantBackUp, BackupOutcome.ReadFailed, BackupOutcome.NoFilePicker, BackupOutcome.RestoreFailed, BackupOutcome.RestoreFailedCopyLeft, BackupOutcome.KeepFailed,
        BackupOutcome.SafetyCopyFailed, BackupOutcome.PendingGame, BackupOutcome.UndoFailed,
        BackupOutcome.UndoCopyUnreadable, BackupOutcome.UndoFirst, BackupOutcome.RemoveCopyFirst, is BackupOutcome.UndoneCopyLeft,
        -> true
    }

/**
 * The confirmation's lines, in order: what the backup holds, when it was saved, how
 * many games lack a score (if any), and what happens to this phone's data. When no copy
 * can be kept ([RestoreQuestion.noCopy]), the last lines say why and ask "Replace anyway?".
 *
 * @param day how to show a game's date, in the reason no copy can be kept.
 */
fun RestoreQuestion.lines(zone: ZoneId, day: (Instant) -> String = { it.asDay(zone) }): List<Words> = buildList {
    val first = summary.firstPlayed
    val last = summary.lastPlayed
    val who = players(summary.players)
    val what = games(summary.games)
    add(
        when {
            first == null || last == null || summary.games == 0 -> Words.Text(R.string.backup_summary_no_games, listOf(who))
            first.asDay(zone) == last.asDay(zone) -> Words.Text(R.string.backup_summary_one_day, listOf(who, what, first.asDay(zone)))
            else -> Words.Text(R.string.backup_summary_range, listOf(who, what, first.asDay(zone), last.asDay(zone)))
        },
    )
    // Only "saved on" a date that has happened by this phone's clock. A later one is a clock
    // that was wrong (the file's or this phone's): say what the file says, and no more.
    val now = askedAt
    val datedAhead = now != null && summary.exportedAt.isAfter(now)
    add(Words.Text(if (datedAhead) R.string.backup_summary_file_dated else R.string.backup_summary_exported, listOf(summary.exportedAt.asDayAndTime(zone))))
    if (now != null && last != null && last.isAfter(now.plus(Duration.ofDays(1)))) add(Words.Text(R.string.backup_summary_games_ahead))
    if (summary.gamesWithoutScore > 0) add(Words.Count(R.plurals.backup_summary_unscored, summary.gamesWithoutScore))
    val noCopy = noCopy
    when {
        !replacesData -> add(Words.Text(R.string.backup_confirm_nothing_to_replace))
        noCopy == null -> add(Words.Text(R.string.backup_confirm_replaces, listOf(players(phonePlayers), games(phoneGames))))
        else -> {
            add(Words.Text(R.string.backup_confirm_replaces_no_copy, listOf(players(phonePlayers), games(phoneGames))))
            add(Words.Text(R.string.backup_no_copy_reason, listOf(noCopy.sentence(day))))
            add(Words.Text(R.string.backup_no_copy_question))
        }
    }
}
