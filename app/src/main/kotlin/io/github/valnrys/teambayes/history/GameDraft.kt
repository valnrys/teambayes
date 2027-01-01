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
//
// One exception: a game imported from the web version whose score was never recorded.
// There the winner is all that's known, so it is chosen directly (Bibs won / Draw /
// Non-bibs won) and goals count for scorers only. "Add the final score" turns it into an
// ordinary game, after which the winner follows the score again.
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
 * @property keptWinner a stored winner that disagrees with a stored score. Neither a screen
 *   nor a backup file can store one (the reader refuses it), so this is only a guard for a
 *   row stored some other way: unrelated edits can't quietly change who won, and the first
 *   change to a goal or a score drops it and the winner follows the score as usual. Always
 *   `null` while [unrecordedWinner] is set.
 * @property unrecordedWinner non-null means "the score was never recorded, and this is who
 *   won". The winner is then chosen, not worked out, goals count for scorers only, and
 *   saving stores no score. `null` for every game with a score.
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
    val unrecordedWinner: Outcome? = null,
) {
    /** Everyone in the game, Bibs first. */
    val everyone: List<String> get() = teamA + teamB

    /** Does this game have a score? False only for an imported game whose score was never recorded. */
    val scoreRecorded: Boolean get() = unrecordedWinner == null

    /**
     * The score and winner in effect (see [deriveResult]). With the score not recorded, the
     * "score" here is only the goal tally, never shown or saved as a score, and the winner
     * is [unrecordedWinner].
     */
    val result: MatchResult
        get() = deriveResult(goals, teamA, teamB, adjusted, typedA, typedB).let { derived ->
            when {
                unrecordedWinner != null -> derived.copy(winner = unrecordedWinner)
                keptWinner != null -> derived.copy(winner = keptWinner)
                else -> derived
            }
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
 *
 * A game with no score opens with its winner as [GameDraft.unrecordedWinner] and
 * "Adjust score" off, so opening and saving it stores no score and the same winner.
 */
fun FinalGame.toDraft(zone: ZoneId): GameDraft {
    val goals = (teamA + teamB).associate { it.playerId to it.goals }
    val ids = { team: List<PlayerGoals> -> team.map { it.playerId } }
    val a = ids(teamA)
    val b = ids(teamB)
    val opened = GameDraft(
        gameId = id,
        date = Instant.ofEpochMilli(playedAt).atZone(zone).toLocalDate(),
        teamA = a,
        teamB = b,
        goals = goals,
        playedAt = playedAt,
    )
    val stored = score ?: return opened.copy(unrecordedWinner = outcome)
    val tally = sumGoals(goals, a) to sumGoals(goals, b)
    val adjusted = (stored.a to stored.b) != tally || tally == 0 to 0
    return opened.copy(
        adjusted = adjusted,
        typedA = if (adjusted) stored.a.toString() else "",
        typedB = if (adjusted) stored.b.toString() else "",
        keptWinner = outcome.takeIf { it != winnerFromScores(stored.a, stored.b) },
    )
}

/** What's stopping a save, or `null` if it can go ahead. */
fun GameDraft.problem(today: LocalDate): EditProblem? = when {
    teamA.isEmpty() -> EditProblem.NO_BIBS
    teamB.isEmpty() -> EditProblem.NO_NON_BIBS
    date.isAfter(today) -> EditProblem.FUTURE_DATE
    // With the score not recorded the winner is chosen, so no goals at all is fine.
    scoreRecorded && !canFinalise(goals, teamA, teamB, adjusted) -> EditProblem.NO_RESULT
    else -> null
}

/**
 * The change to hand to storage. Call only when [problem] is `null`.
 *
 * The stored moment is kept unless the day was changed: a game that wasn't saved at local
 * noon (the phone changed time zone, or it was imported) would otherwise move in replay
 * order, and shift everyone's ratings, just because a goal was corrected.
 *
 * With the score not recorded it stores no score and [GameDraft.unrecordedWinner]. Storage
 * refuses that for a game that has a score, which a draft can't reach: only [toDraft] of
 * an unscored game sets it.
 */
fun GameDraft.toEdit(zone: ZoneId): FinalGameEdit {
    val result = result
    return FinalGameEdit(
        id = gameId,
        playedAt = playedAt.takeIf { it != null && date == Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
            ?: date.toPlayedAt(zone),
        teamA = teamA.map { PlayerGoals(it, goalsOf(it)) },
        teamB = teamB.map { PlayerGoals(it, goalsOf(it)) },
        score = if (scoreRecorded) Score(result.scoreA, result.scoreB) else null,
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
 * score people were just looking at; turning it off goes back to the tally. Ignored while
 * the score isn't recorded: there's no score to adjust (see [scoreAdded]).
 */
fun GameDraft.adjustToggled(): GameDraft =
    if (!scoreRecorded) this
    else if (adjusted) copy(adjusted = false, typedA = "", typedB = "", keptWinner = null)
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

/**
 * A new winner for a game whose score wasn't recorded. Ignored for a game with a score,
 * whose winner always follows the score.
 */
fun GameDraft.withUnrecordedWinner(winner: Outcome): GameDraft =
    if (scoreRecorded || unrecordedWinner == winner) this else copy(unrecordedWinner = winner)

/**
 * "Add the final score": the game gets a score, starting from the goal tally, typed in as
 * with "Adjust score" on so it can be corrected. From here on the winner follows the
 * score, as for any other game. Ignored if the game already has a score.
 */
fun GameDraft.scoreAdded(): GameDraft {
    if (scoreRecorded) return this
    val tally = deriveResult(goals, teamA, teamB)
    return copy(
        unrecordedWinner = null,
        keptWinner = null,
        adjusted = true,
        typedA = tally.scoreA.toString(),
        typedB = tally.scoreB.toString(),
    )
}

/**
 * Undoes "Add the final score" before it's saved: back to "score not recorded", keeping
 * the goals and, as the winner, whoever the score on screen says won, so nothing visible
 * changes but the score going away. Only for a game stored without a score (see
 * [EditSession.canRemoveScore]); storage would refuse it for any other.
 */
fun GameDraft.scoreRemoved(): GameDraft =
    if (!scoreRecorded) this
    else copy(unrecordedWinner = result.winner, keptWinner = null, adjusted = false, typedA = "", typedB = "")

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
 * the day, who is on each side, each player's goals, whether there is a score, and the
 * result (score and winner).
 */
fun GameDraft.sameAs(other: GameDraft): Boolean =
    date == other.date &&
        teamA.toSet() == other.teamA.toSet() &&
        teamB.toSet() == other.teamB.toSet() &&
        everyone.all { goalsOf(it) == other.goalsOf(it) } &&
        unrecordedWinner == other.unrecordedWinner &&
        result == other.result
