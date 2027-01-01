package io.github.valnrys.teambayes.data

import io.github.valnrys.teambayes.engine.Outcome
import io.github.valnrys.teambayes.engine.Rating
import io.github.valnrys.teambayes.engine.replay

// What the Rankings table and a player's detail page show, worked out by replaying the
// final games. Pure functions: RatingsRepository wraps them in flows, and plain JVM tests
// check them directly.

/**
 * How many final games a player needs before they are ranked, as in the original web
 * version. Until then they are *provisional*: the Rankings screen lists them apart,
 * "unranked until 3 games".
 */
const val GAMES_TO_RANK = 3

/** How many recent results the form strip shows, as in the original web version. */
const val FORM_LENGTH = 5

/** One result in a player's form strip. */
enum class FormResult { WIN, DRAW, LOSS }

/**
 * One player's line in the Rankings table, from every final game.
 *
 * @property player the player as stored, active or not.
 * @property rating their current rating after replaying every final game.
 * @property skill the number shown as Skill: [skillOf] of [rating].
 * @property gamesPlayed final games they appeared in.
 * @property wins games their side won; likewise [draws] and [losses].
 * @property goals the goals recorded against their name across all final games. (A typed
 *   score that differs from the goal tally, say for an own goal, credits nobody.)
 * @property form their last [FORM_LENGTH] results, **oldest first**, so the newest is on
 *   the right as in the original web version. Shorter if they've played fewer games.
 */
data class PlayerStanding(
    val player: StoredPlayer,
    val rating: Rating,
    val skill: Int,
    val gamesPlayed: Int,
    val wins: Int,
    val draws: Int,
    val losses: Int,
    val goals: Int,
    val form: List<FormResult>,
) {
    /** Fewer than [GAMES_TO_RANK] final games, so not ranked yet. */
    val provisional: Boolean get() = gamesPlayed < GAMES_TO_RANK

    /** Games still needed to be ranked: 0 once ranked. */
    val gamesToRank: Int get() = (GAMES_TO_RANK - gamesPlayed).coerceAtLeast(0)
}

/**
 * One point on a player's rating chart: their rating straight after one game.
 *
 * @property playedAt when that game was played, epoch milliseconds. Games saved by the app
 *   are dated at local noon, but don't rely on the time of day: an edited or imported game
 *   keeps the time it came with. Use only its date.
 */
data class RatingHistoryPoint(val gameId: String, val playedAt: Long, val rating: Rating) {
    /** The Skill number at this point, as the chart plots it. */
    val skill: Int get() = skillOf(rating)
}

/**
 * A player's rating over time, for the chart on their detail page.
 *
 * @property starting their rating before any game: the starting mu they joined with
 *   (from the first-run ranking or "Where do they fit?") and the engine's starting sigma.
 *   The original web version's chart has no such point, since everyone started equal
 *   there; a screen may plot it as the first point or leave it out.
 * @property points one per final game they played, oldest first (in replay order).
 */
data class PlayerRatingHistory(
    val playerId: String,
    val starting: Rating,
    val points: List<RatingHistoryPoint>,
)

/** The order `replay` applies games in: played time, then entry time, then id. */
internal val replayOrder: Comparator<FinalGame> = compareBy({ it.playedAt }, { it.createdAt }, { it.id })

/**
 * Every player's standing, highest [PlayerStanding.skill] first (ties by name, ignoring
 * case, then id, so the order never jumps about).
 *
 * Everyone in [players] is included: inactive players, and players with no games (with
 * their starting rating and zero games, so provisional). The screen decides whom to show.
 */
internal fun standingsOf(players: List<StoredPlayer>, games: List<FinalGame>): List<PlayerStanding> {
    val ratings = currentRatings(players, games)

    class Tally {
        var wins = 0
        var draws = 0
        var losses = 0
        var goals = 0
        val results = mutableListOf<FormResult>()
    }
    val tallies = players.associate { it.id to Tally() }

    for (game in games.sortedWith(replayOrder)) {
        fun record(side: List<PlayerGoals>, result: FormResult) = side.forEach { (playerId, goals) ->
            val tally = tallies[playerId] ?: return@forEach
            when (result) {
                FormResult.WIN -> tally.wins++
                FormResult.DRAW -> tally.draws++
                FormResult.LOSS -> tally.losses++
            }
            tally.goals += goals
            tally.results += result
        }
        val (resultA, resultB) = when (game.outcome) {
            Outcome.A_WINS -> FormResult.WIN to FormResult.LOSS
            Outcome.B_WINS -> FormResult.LOSS to FormResult.WIN
            Outcome.DRAW -> FormResult.DRAW to FormResult.DRAW
        }
        record(game.teamA, resultA)
        record(game.teamB, resultB)
    }

    return players.map { player ->
        val tally = tallies.getValue(player.id)
        val rating = ratings.getValue(player.id)
        PlayerStanding(
            player = player,
            rating = rating,
            skill = skillOf(rating),
            gamesPlayed = tally.results.size,
            wins = tally.wins,
            draws = tally.draws,
            losses = tally.losses,
            goals = tally.goals,
            form = tally.results.takeLast(FORM_LENGTH),
        )
    }.sortedWith(
        compareByDescending<PlayerStanding> { it.skill }
            .thenBy { it.player.name.lowercase() }
            .thenBy { it.player.id },
    )
}

/**
 * Player [playerId]'s rating after each final game they played, from the same replay as
 * the current ratings, so the last point always equals their current rating.
 *
 * @return `null` if there is no such player (for example, just deleted).
 */
internal fun ratingHistoryOf(
    players: List<StoredPlayer>,
    games: List<FinalGame>,
    playerId: String,
): PlayerRatingHistory? {
    if (players.none { it.id == playerId }) return null
    val starting = startingRatings(players)
    val history = replay(starting, games.map { it.toEngineGame() }).history
    return PlayerRatingHistory(
        playerId = playerId,
        starting = starting.getValue(playerId),
        points = history[playerId].orEmpty().map { RatingHistoryPoint(it.gameId, it.playedAt, it.rating) },
    )
}
