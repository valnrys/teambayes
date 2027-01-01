package io.github.valnrys.teambayes.data

import io.github.valnrys.teambayes.engine.EngineConfig
import io.github.valnrys.teambayes.engine.Game
import io.github.valnrys.teambayes.engine.Rating
import io.github.valnrys.teambayes.engine.replay
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** A stored player with their current rating. */
data class RatedPlayer(val stored: StoredPlayer, val rating: Rating)

/**
 * Current ratings, worked out on demand.
 *
 * Ratings are **never stored**. They are recomputed by replaying every finalised game, in
 * order, from each player's starting rating (see the engine's `replay`). So editing,
 * deleting or back-dating a game can't leave a stale rating behind.
 *
 * The replay runs on [dispatcher] (a background thread by default), never the main thread.
 */
class RatingsRepository(
    private val playerRepository: PlayerRepository,
    private val gameRepository: GameRepository,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    /**
     * Players and final games, **as a pair that fits together**: every player a game names
     * is in the list. Everything below is worked out from this.
     *
     * **Why the check.** Players and games are two separate database queries, each re-run
     * when its own tables change, so one can report a change before the other has caught
     * up. Remove someone from their last game and then delete them, and for a moment the
     * new player list (without them) can meet the old games (with them). Replaying that
     * would fail: a game names a player who isn't there. Such a pair is skipped; the
     * matching one arrives a moment later, when the other query catches up. The database's
     * foreign keys guarantee the two always agree once both have reported.
     */
    private val snapshots: Flow<Snapshot> =
        combine(playerRepository.players, gameRepository.finalGames, ::Snapshot).filter { it.fitsTogether() }

    /**
     * Every player with their current rating, alphabetical by name. This is the one flow
     * screens should collect: it watches players and games once and replays once per
     * change, so a screen needn't combine the player list with ratings itself. Emits again
     * whenever a player or a final game is added, changed or deleted.
     */
    val roster: Flow<List<RatedPlayer>> =
        snapshots.map { rosterOf(it.players, it.games) }.flowOn(dispatcher)

    /** The same ratings as [roster], as a map by player id. */
    val ratings: Flow<Map<String, Rating>> =
        roster.map { players -> players.associate { it.stored.id to it.rating } }

    /**
     * Every player's line for the Rankings table (Skill, W-D-L, goals, form, provisional
     * or not), highest Skill first. Inactive players and players with no games are
     * included; the screen chooses whom to show. One replay per change of players or
     * final games, on [dispatcher]. See [PlayerStanding].
     */
    val standings: Flow<List<PlayerStanding>> =
        snapshots.map { standingsOf(it.players, it.games) }.flowOn(dispatcher)

    /**
     * Player [playerId]'s rating after each of their final games, for the chart on their
     * detail page. Emits again whenever players or final games change (an edited or
     * deleted game redraws the chart), and `null` if the player doesn't exist, for
     * example once deleted.
     */
    fun ratingHistory(playerId: String): Flow<PlayerRatingHistory?> =
        snapshots.map { ratingHistoryOf(it.players, it.games, playerId) }.distinctUntilChanged().flowOn(dispatcher)

    /**
     * What game [gameId] did to each of its players: their rating just **before** it and
     * just **after** it, in replay order. Later games (and back-dated games played after
     * this one) have no effect on either number, so this is right even when the game was
     * entered late. The done screen shows the difference.
     *
     * The map holds only the players who took part.
     *
     * @throws IllegalArgumentException if there is no finalised game with that id.
     */
    suspend fun ratingChange(gameId: String): Map<String, Pair<Rating, Rating>> {
        val now = snapshots.first()
        return withContext(dispatcher) { ratingChange(now.players, now.games, gameId) }
    }

    /**
     * Ratings as they were just before game [gameId]: every game earlier in replay order
     * has been played, [gameId] and later ones have not. Includes every player, at their
     * starting rating if they had no earlier game.
     *
     * @throws IllegalArgumentException if there is no finalised game with that id.
     */
    suspend fun ratingsBefore(gameId: String): Map<String, Rating> {
        val now = snapshots.first()
        return withContext(dispatcher) { ratingsBefore(now.players, now.games, gameId) }
    }

    /** One reading of both tables. */
    private class Snapshot(val players: List<StoredPlayer>, val games: List<FinalGame>) {
        fun fitsTogether(): Boolean = gamesFitPlayers(players, games)
    }
}

// The pure parts, kept apart from Flows and threads so plain JVM tests can check them.

/**
 * True if every player named in [games] is in [players]: the only pair replay can work
 * on. See `RatingsRepository.snapshots` for how a pair that doesn't fit can briefly occur.
 */
internal fun gamesFitPlayers(players: List<StoredPlayer>, games: List<FinalGame>): Boolean {
    val known = players.mapTo(HashSet()) { it.id }
    return games.all { game -> game.teamA.all { it.playerId in known } && game.teamB.all { it.playerId in known } }
}

/** Each player's rating before any game: their stored mu, and the engine's starting sigma. */
internal fun startingRatings(players: List<StoredPlayer>): Map<String, Rating> =
    players.associate { it.id to Rating(it.startingMu, EngineConfig.SIGMA0) }

/** The engine's view of a finalised game. */
internal fun FinalGame.toEngineGame() = Game(
    id = id,
    playedAt = playedAt,
    createdAt = createdAt,
    teamA = teamA.map { it.playerId },
    teamB = teamB.map { it.playerId },
    outcome = outcome,
)

/** Replays all [games] from the players' starting ratings. */
internal fun currentRatings(players: List<StoredPlayer>, games: List<FinalGame>): Map<String, Rating> =
    replay(startingRatings(players), games.map { it.toEngineGame() }).ratings

/** Every player with their rating after replaying all [games], in [players]' order. */
internal fun rosterOf(players: List<StoredPlayer>, games: List<FinalGame>): List<RatedPlayer> {
    val ratings = currentRatings(players, games)
    return players.map { RatedPlayer(it, ratings.getValue(it.id)) }
}

/**
 * Replays only the games that come before [gameId] in replay order.
 *
 * @throws IllegalArgumentException if [gameId] isn't among [games].
 */
internal fun ratingsBefore(
    players: List<StoredPlayer>,
    games: List<FinalGame>,
    gameId: String,
): Map<String, Rating> {
    val target = requireNotNull(games.firstOrNull { it.id == gameId }) { "No finalised game '$gameId'" }
    val earlier = games.filter { replayOrder.compare(it, target) < 0 }
    return currentRatings(players, earlier)
}

/**
 * For each player in game [gameId]: (rating before it, rating after it), read from the
 * engine's replay history so only games up to and including [gameId] matter.
 *
 * @throws IllegalArgumentException if [gameId] isn't among [games].
 */
internal fun ratingChange(
    players: List<StoredPlayer>,
    games: List<FinalGame>,
    gameId: String,
): Map<String, Pair<Rating, Rating>> {
    val target = requireNotNull(games.firstOrNull { it.id == gameId }) { "No finalised game '$gameId'" }
    val starting = startingRatings(players)
    val history = replay(starting, games.map { it.toEngineGame() }).history
    return (target.teamA + target.teamB).associate { (playerId) ->
        val points = history.getValue(playerId)
        val index = points.indexOfFirst { it.gameId == gameId }
        val before = if (index > 0) points[index - 1].rating else starting.getValue(playerId)
        playerId to (before to points[index].rating)
    }
}
