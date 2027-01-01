package io.github.valnrys.teambayes.history

import androidx.annotation.StringRes
import io.github.valnrys.teambayes.R
import io.github.valnrys.teambayes.data.FinalGame
import io.github.valnrys.teambayes.data.FinalGameEdit
import io.github.valnrys.teambayes.data.PlayerGoals
import io.github.valnrys.teambayes.data.Score
import io.github.valnrys.teambayes.data.Team
import io.github.valnrys.teambayes.matchday.MAX_SCORE_DIGITS
import io.github.valnrys.teambayes.matchday.MatchResult
import io.github.valnrys.teambayes.matchday.canFinalise
import io.github.valnrys.teambayes.matchday.deriveResult
import io.github.valnrys.teambayes.matchday.sumGoals
import io.github.valnrys.teambayes.matchday.winnerFromScores
import io.github.valnrys.teambayes.engine.Outcome
import io.github.valnrys.teambayes.matchday.toPlayedAt
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

// ---------------------------------------------------------------------------------------
// Editing a finished game: the rules, as pure functions.
//
// A [GameDraft] is the edit in progress: the day, who is on which side, each player's
// goals, and the score. It knows nothing about Android or storage, so it's tested on the
// laptop, and it's small enough (ids, numbers, a date) to keep across process death.
//
// The score and winner follow the same rules as match day's record step: the score is the
// sum of the goals unless "Adjust score" is on, and the winner always follows the score.
// The winner is never picked on its own.
// ---------------------------------------------------------------------------------------

/**
 * A game as it is being edited.
 *
 * @property gameId the stored game this edit is for.
 * @property date the day it was played.
 * @property teamA the Bibs' player ids, in the order shown.
 * @property teamB the Non-bibs' player ids.
 * @property goals goals by player id. Anyone missing has none.
 * @property adjusted "Adjust score" is on: [typedA] and [typedB] are the score, not the goal tally.
 * @property typedA the Bibs' score box as typed (kept as text so a cleared box stays blank).
 * @property typedB the Non-bibs' score box as typed.
 * @property playedAt the game's stored moment, kept so that an edit which doesn't change the
 *   day doesn't move the game in replay order (see [toEdit]).
 * @property keptWinner a stored winner that disagrees with the stored score (an imported
 *   game with a winner but no score, say). It's carried through unrelated edits so they
 *   can't quietly change who won; the first change to a goal or a score drops it and the
 *   winner follows the score as usual.
 */
data class GameDraft(
    val gameId: String,
    val date: LocalDate,
    val teamA: List<String>,
    val teamB: List<String>,
    val goals: Map<String, Int> = emptyMap(),
    val adjusted: Boolean = false,
    val typedA: String = "",
    val typedB: String = "",
    val playedAt: Long? = null,
    val keptWinner: Outcome? = null,
) {
    /** Everyone in the game, Bibs first. */
    val everyone: List<String> get() = teamA + teamB

    /** The score and winner in effect (see [deriveResult]). */
    val result: MatchResult
        get() = deriveResult(goals, teamA, teamB, adjusted, typedA, typedB).let { derived ->
            if (keptWinner == null) derived else derived.copy(winner = keptWinner)
        }
}

/** Why a draft can't be saved yet. Each is shown as plain words under the form. */
enum class EditProblem(@param:StringRes val message: Int) {
    NO_BIBS(R.string.history_problem_no_bibs),
    NO_NON_BIBS(R.string.history_problem_no_non_bibs),
    FUTURE_DATE(R.string.history_problem_future_date),

    /** 0–0 with no goal tallied and the score not adjusted: an untouched form, not a result. */
    NO_RESULT(R.string.history_problem_no_result),
}

/**
 * The draft a stored game starts as.
 *
 * If the stored score isn't simply the sum of the goals (an own goal, an unknown scorer,
 * or a game with no goals recorded at all, such as a 0–0), "Adjust score" starts on with
 * the stored score typed in, so opening and saving a game never quietly changes its score.
 */
fun FinalGame.toDraft(zone: ZoneId): GameDraft {
    val goals = (teamA + teamB).associate { it.playerId to it.goals }
    val ids = { team: List<PlayerGoals> -> team.map { it.playerId } }
    val a = ids(teamA)
    val b = ids(teamB)
    val tally = sumGoals(goals, a) to sumGoals(goals, b)
    // TODO(P4): score not recorded. Opened as a typed 0–0 for now, so saving writes 0–0.
    val scoreA = score?.a ?: 0
    val scoreB = score?.b ?: 0
    val adjusted = (scoreA to scoreB) != tally || tally == 0 to 0
    return GameDraft(
        gameId = id,
        date = Instant.ofEpochMilli(playedAt).atZone(zone).toLocalDate(),
        teamA = a,
        teamB = b,
        goals = goals,
        adjusted = adjusted,
        typedA = if (adjusted) scoreA.toString() else "",
        typedB = if (adjusted) scoreB.toString() else "",
        playedAt = playedAt,
        keptWinner = outcome.takeIf { it != winnerFromScores(scoreA, scoreB) },
    )
}

/** What's stopping a save, or `null` if it can go ahead. */
fun GameDraft.problem(today: LocalDate): EditProblem? = when {
    teamA.isEmpty() -> EditProblem.NO_BIBS
    teamB.isEmpty() -> EditProblem.NO_NON_BIBS
    date.isAfter(today) -> EditProblem.FUTURE_DATE
    !canFinalise(goals, teamA, teamB, adjusted) -> EditProblem.NO_RESULT
    else -> null
}

/**
 * The change to hand to storage. Call only when [problem] is `null`.
 *
 * The stored moment is kept unless the day was changed: a game that wasn't saved at local
 * noon (the phone changed time zone, or it was imported) would otherwise move in replay
 * order, and shift everyone's ratings, just because a goal was corrected.
 */
fun GameDraft.toEdit(zone: ZoneId): FinalGameEdit {
    val result = result
    return FinalGameEdit(
        id = gameId,
        playedAt = playedAt.takeIf { it != null && date == Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
            ?: date.toPlayedAt(zone),
        teamA = teamA.map { PlayerGoals(it, goalsOf(it)) },
        teamB = teamB.map { PlayerGoals(it, goalsOf(it)) },
        // TODO(P4): score not recorded. Always saves a score for now (see toDraft).
        score = Score(result.scoreA, result.scoreB),
        outcome = result.winner,
    )
}

/** [playerId]'s goals, never below 0. */
fun GameDraft.goalsOf(playerId: String): Int = goals[playerId]?.coerceAtLeast(0) ?: 0

/** Which side [playerId] is on, or `null` if they aren't in the game. */
fun GameDraft.sideOf(playerId: String): Team? = when (playerId) {
    in teamA -> Team.A
    in teamB -> Team.B
    else -> null
}

/** The draft with a new day. */
fun GameDraft.withDate(date: LocalDate) = copy(date = date)

/** [playerId] changes sides. A stranger leaves the draft as it was. */
fun GameDraft.moved(playerId: String): GameDraft = when (playerId) {
    in teamA -> copy(teamA = teamA - playerId, teamB = teamB + playerId).scoreChecked(this)
    in teamB -> copy(teamB = teamB - playerId, teamA = teamA + playerId).scoreChecked(this)
    else -> this
}

/** [playerId] leaves the game, taking their goals with them. */
fun GameDraft.removed(playerId: String): GameDraft =
    if (sideOf(playerId) == null) this
    else copy(teamA = teamA - playerId, teamB = teamB - playerId, goals = goals - playerId).scoreChecked(this)

/** [playerId] joins [team]. Someone already in the game stays where they are. */
fun GameDraft.added(playerId: String, team: Team): GameDraft = when {
    sideOf(playerId) != null -> this
    team == Team.A -> copy(teamA = teamA + playerId)
    else -> copy(teamB = teamB + playerId)
}

/** [playerId]'s goals moved by [change], never below 0 and never for a stranger. */
fun GameDraft.withGoalChange(playerId: String, change: Int): GameDraft {
    if (sideOf(playerId) == null) return this
    val updated = (goalsOf(playerId) + change).coerceAtLeast(0)
    return if (updated == goalsOf(playerId)) this else copy(goals = goals + (playerId to updated), keptWinner = null)
}

/**
 * "Adjust score" flipped. Turning it on starts from the tally, so the boxes open with the
 * score people were just looking at; turning it off goes back to the tally.
 */
fun GameDraft.adjustToggled(): GameDraft =
    if (adjusted) copy(adjusted = false, typedA = "", typedB = "", keptWinner = null)
    else {
        val tally = deriveResult(goals, teamA, teamB)
        copy(adjusted = true, typedA = tally.scoreA.toString(), typedB = tally.scoreB.toString(), keptWinner = null)
    }

/**
 * Typing in a score box. Only the digits 0 to 9 are kept (so no minus sign and no other
 * alphabet's digits), at most [MAX_SCORE_DIGITS] of them. Ignored unless "Adjust score" is on.
 */
fun GameDraft.withTypedScore(team: Team, text: String): GameDraft {
    if (!adjusted) return this
    val digits = text.filter { it in '0'..'9' }.take(MAX_SCORE_DIGITS)
    val typed = if (team == Team.A) typedA else typedB
    if (digits == typed) return this
    return if (team == Team.A) copy(typedA = digits, keptWinner = null) else copy(typedB = digits, keptWinner = null)
}

/** The draft after a change to the line-ups, dropping [GameDraft.keptWinner] if the score moved. */
internal fun GameDraft.scoreChecked(before: GameDraft): GameDraft {
    val a = before.result
    val b = result
    return if (a.scoreA == b.scoreA && a.scoreB == b.scoreB) this else copy(keptWinner = null)
}

/**
 * Would saving [this] leave the game exactly as [other] has it? Plain `==` would say no
 * after moving a player across and back (the list order differs) or removing and re-adding
 * a player with no goals (a zero entry comes and goes), so this compares what gets saved:
 * the day, who is on each side, each player's goals, and the result (score and winner).
 */
fun GameDraft.sameAs(other: GameDraft): Boolean =
    date == other.date &&
        teamA.toSet() == other.teamA.toSet() &&
        teamB.toSet() == other.teamB.toSet() &&
        everyone.all { goalsOf(it) == other.goalsOf(it) } &&
        result == other.result
