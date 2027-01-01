package io.github.valnrys.teambayes.data

import androidx.room3.withWriteTransaction
import io.github.valnrys.teambayes.data.db.AppearanceEntity
import io.github.valnrys.teambayes.data.db.GameDao
import io.github.valnrys.teambayes.data.db.PlayerDao
import io.github.valnrys.teambayes.data.db.TeamBayesDatabase
import io.github.valnrys.teambayes.engine.Outcome
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** How the teams of a game were chosen. */
enum class Selection {
    /** Picked by the balancer and not touched. */
    GENERATED,

    /** Picked by the balancer, then changed by the organiser. */
    EDITED,

    /** Picked by hand, without the balancer. */
    MANUAL,

    /** Not recorded: the game came from the original web version, which didn't always say. */
    UNKNOWN,
}

/** Where a final game was first entered. */
enum class GameSource {
    /** Recorded on this app (on this phone, or on one whose backup was restored here). */
    APP,

    /** Brought across from the original web version. */
    IMPORT,
}

/** The two sides of a game. */
enum class Team { A, B }

/** A final or running score. */
data class Score(val a: Int, val b: Int)

/** One player's goals in one game. */
data class PlayerGoals(val playerId: String, val goals: Int)

/**
 * The game being played now, or just finished and not yet confirmed.
 *
 * @property playedAt when the game was played, epoch milliseconds.
 * @property createdAt when the game was entered into the app, epoch milliseconds.
 * @property teamA the players on team A with their goals so far (no meaningful order).
 * @property teamB the players on team B with their goals so far.
 * @property scoreOverride the score the organiser typed in "adjust score" mode, or `null`
 *   if the score is just the sum of the goals.
 */
data class PendingGame(
    val id: String,
    val playedAt: Long,
    val createdAt: Long,
    val selection: Selection,
    val teamA: List<PlayerGoals>,
    val teamB: List<PlayerGoals>,
    val scoreOverride: Score?,
)

/**
 * A finished game, which counts towards ratings.
 *
 * @property source where the game was first entered.
 * @property outcome who won, using the engine's own type.
 * @property score the final score (may differ from the sum of the goals), or `null` if it
 *   was never recorded. Only an imported game can lack one: a game finished on the app
 *   always has a score, and History can add a missing score but never take one away.
 *   [outcome] is known either way, so ratings don't need the score.
 * @property teamA team A's players with their goals (in player-id order when read from storage).
 * @property teamB team B's players with their goals.
 */
data class FinalGame(
    val id: String,
    val playedAt: Long,
    val createdAt: Long,
    val selection: Selection,
    val source: GameSource,
    val outcome: Outcome,
    val score: Score?,
    val teamA: List<PlayerGoals>,
    val teamB: List<PlayerGoals>,
)

/** Thrown by [GameRepository.savePending] when a pending game already exists. */
class PendingGameExistsException : IllegalStateException("A pending game already exists")

/** Thrown when an operation needs a pending game and there is none. */
class NoPendingGameException : IllegalStateException("There is no pending game")

/** Thrown when there is no *final* game with the given [id]: it was deleted, or is still pending. */
class NoSuchGameException(val id: String) : NoSuchElementException("No final game '$id'")

/**
 * A corrected version of a final game, for [GameRepository.updateFinalGame]. Everything
 * the organiser can fix after the night: the day, who played on which side, each
 * player's goals, the score and the winner.
 *
 * @property playedAt when the game was played, epoch milliseconds (local noon on the day;
 *   see `toPlayedAt`).
 * @property teamA team A's players with their goals. Order doesn't matter.
 * @property teamB team B's players with their goals.
 * @property score the corrected score, or `null` to leave a score that was never recorded
 *   still unrecorded. `null` is refused for a game that has a score: an edit can add a
 *   missing score, but never take a known one away.
 * @property outcome who won. As with [GameRepository.finalise] it is not forced to agree
 *   with the score; the screen decides it.
 */
data class FinalGameEdit(
    val id: String,
    val playedAt: Long,
    val teamA: List<PlayerGoals>,
    val teamB: List<PlayerGoals>,
    val score: Score?,
    val outcome: Outcome,
)

/** The edit that leaves [this] game exactly as it is: a starting point for an edit screen. */
fun FinalGame.toEdit() = FinalGameEdit(
    id = id,
    playedAt = playedAt,
    teamA = teamA,
    teamB = teamB,
    score = score,
    outcome = outcome,
)

/**
 * Where games live. A game is first *pending* (teams chosen, goals being counted) and
 * becomes *final* once the organiser confirms the result. Only final games count towards
 * ratings. There is at most one pending game at a time.
 *
 * Every write is a single database transaction: it fully happens or not at all.
 */
interface GameRepository {
    /** The pending game, or `null` if there is none. Updates whenever it changes. */
    val pendingGame: Flow<PendingGame?>

    /** Every finalised game, oldest first (by played time, then entry time, then id). */
    val finalGames: Flow<List<FinalGame>>

    /**
     * Saves the chosen teams as the pending game, every player on 0 goals, and returns its id.
     *
     * @param playedAt when the game is played, epoch milliseconds.
     * @throws PendingGameExistsException if there already is a pending game.
     * @throws IllegalArgumentException if a team is empty, a player is listed twice, or a
     *   player is unknown.
     */
    suspend fun savePending(
        playedAt: Long,
        teamA: List<String>,
        teamB: List<String>,
        selection: Selection,
    ): String

    /**
     * Sets how many goals [playerId] scored in the pending game.
     *
     * @throws NoPendingGameException if there is no pending game.
     * @throws IllegalArgumentException if [goals] is negative or the player is not in the game.
     */
    suspend fun setGoals(playerId: String, goals: Int)

    /**
     * Stores the score typed in "adjust score" mode, or clears it with `null`. Goals are
     * stored per player, so a score that differs from their sum needs its own place.
     *
     * @throws NoPendingGameException if there is no pending game.
     * @throws IllegalArgumentException if a score is negative.
     */
    suspend fun setScoreOverride(score: Score?)

    /**
     * Confirms the pending game: it becomes final and counts towards ratings. Returns its id.
     * The winner is whatever the caller says; it is not forced to agree with the score.
     *
     * @throws NoPendingGameException if there is no pending game.
     * @throws IllegalArgumentException if a score is negative.
     */
    suspend fun finalise(winner: Outcome, scoreA: Int, scoreB: Int): String

    /** Throws the pending game away, with its goals. Does nothing if there is none. */
    suspend fun discardPending()

    /** The final game [id], or `null` if there is none (deleted, or still pending). */
    suspend fun getFinalGame(id: String): FinalGame?

    /**
     * Replaces a final game's day, line-ups, goals, score and winner with [edit]. Ratings
     * follow by themselves, because they are replayed from the games (never stored).
     *
     * The game keeps its id, entry time and [FinalGame.source], so among games on the same
     * day it keeps its place. If a balancer-picked game's line-ups change, its selection
     * becomes [Selection.EDITED], so it no longer claims to be the balancer's split.
     *
     * @throws NoSuchGameException if there is no final game [FinalGameEdit.id]. A pending
     *   game can't be edited this way.
     * @throws IllegalArgumentException if a team is empty, a player is listed twice or is
     *   unknown, goals or a score are negative, or [FinalGameEdit.score] is `null` for a
     *   game whose score is known.
     */
    suspend fun updateFinalGame(edit: FinalGameEdit)

    /**
     * Deletes final game [id] and its goals, for good. Ratings are replayed without it.
     *
     * @throws NoSuchGameException if there is no final game [id]. The pending game is
     *   thrown away with [discardPending] instead.
     */
    suspend fun deleteFinalGame(id: String)
}

/**
 * [GameRepository] backed by the Room database.
 *
 * @param now the clock, in epoch milliseconds; replaced in tests.
 * @param newId makes a fresh game id; replaced in tests.
 */
class RoomGameRepository(
    private val database: TeamBayesDatabase,
    private val now: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : GameRepository {

    private val games: GameDao = database.gameDao()
    private val players: PlayerDao = database.playerDao()

    override val pendingGame: Flow<PendingGame?> =
        games.observePending().map { it?.toPendingGame() }

    override val finalGames: Flow<List<FinalGame>> =
        games.observeFinal()
            .map { rows -> rows.map { it.toFinalGame() } }
            // Goal taps change `appearances`, which re-runs this query. The final games are
            // the same, so drop the repeat and spare the ratings a pointless replay.
            .distinctUntilChanged()

    override suspend fun savePending(
        playedAt: Long,
        teamA: List<String>,
        teamB: List<String>,
        selection: Selection,
    ): String {
        require(teamA.isNotEmpty() && teamB.isNotEmpty()) { "Both teams need at least one player" }
        val everyone = teamA + teamB
        require(everyone.toSet().size == everyone.size) { "A player can only be in a game once" }

        return database.withWriteTransaction {
            if (games.getPending() != null) throw PendingGameExistsException()
            val known = players.existingIds(everyone).toSet()
            val unknown = everyone.filter { it !in known }
            require(unknown.isEmpty()) { "Unknown player(s): ${unknown.joinToString()}" }

            val id = newId()
            games.insertGame(newGameRow(id, playedAt, selection, createdAt = now()))
            games.insertAppearances(
                teamA.map { AppearanceEntity(id, it, Team.A.toCode(), goals = 0) } +
                    teamB.map { AppearanceEntity(id, it, Team.B.toCode(), goals = 0) },
            )
            id
        }
    }

    override suspend fun setGoals(playerId: String, goals: Int) {
        require(goals >= 0) { "Goals can't be negative, was $goals" }
        database.withWriteTransaction {
            val pending = games.getPending() ?: throw NoPendingGameException()
            val updated = games.setGoals(pending.id, playerId, goals)
            require(updated == 1) { "Player $playerId is not in the pending game" }
        }
    }

    override suspend fun setScoreOverride(score: Score?) {
        require(score == null || (score.a >= 0 && score.b >= 0)) { "A score can't be negative" }
        database.withWriteTransaction {
            val pending = games.getPending() ?: throw NoPendingGameException()
            games.setScore(pending.id, score?.a, score?.b)
        }
    }

    override suspend fun finalise(winner: Outcome, scoreA: Int, scoreB: Int): String {
        require(scoreA >= 0 && scoreB >= 0) { "A score can't be negative" }
        return database.withWriteTransaction {
            val pending = games.getPending() ?: throw NoPendingGameException()
            games.finalise(pending.id, winner.toCode(), scoreA, scoreB)
            pending.id
        }
    }

    override suspend fun discardPending() {
        database.withWriteTransaction {
            // The appearances go with it: the foreign key cascades the delete.
            games.getPending()?.let { games.deletePendingGame(it.id) }
        }
    }

    override suspend fun getFinalGame(id: String): FinalGame? = games.getFinal(id)?.toFinalGame()

    override suspend fun updateFinalGame(edit: FinalGameEdit) {
        validateEdit(edit)
        val everyone = (edit.teamA + edit.teamB).map { it.playerId }
        database.withWriteTransaction {
            val existing = games.getFinal(edit.id)?.toFinalGame() ?: throw NoSuchGameException(edit.id)
            val known = players.existingIds(everyone).toSet()
            val unknown = everyone.filter { it !in known }
            require(unknown.isEmpty()) { "Unknown player(s): ${unknown.joinToString()}" }

            requireScoreKept(existing, edit)

            val selection = selectionAfterEdit(existing, edit)
            // Checked above too; the row count confirms it (SQLite counts rows matched, changed or not).
            val updated = games.updateFinal(
                edit.id, edit.playedAt, edit.outcome.toCode(), edit.score?.a, edit.score?.b, selection.toCode(),
            )
            if (updated == 0) {
                throw NoSuchGameException(edit.id)
            }
            // Simplest correct way to change who played: replace every appearance.
            games.deleteAppearances(edit.id)
            games.insertAppearances(
                edit.teamA.map { AppearanceEntity(edit.id, it.playerId, Team.A.toCode(), it.goals) } +
                    edit.teamB.map { AppearanceEntity(edit.id, it.playerId, Team.B.toCode(), it.goals) },
            )
        }
    }

    override suspend fun deleteFinalGame(id: String) {
        database.withWriteTransaction {
            // The appearances go with it: the foreign key cascades the delete.
            if (games.deleteFinalGame(id) == 0) throw NoSuchGameException(id)
        }
    }
}

/**
 * The checks [GameRepository.updateFinalGame] makes before touching storage: the same as
 * [GameRepository.savePending] and [GameRepository.finalise] make for a new game.
 *
 * @throws IllegalArgumentException on the first broken rule.
 */
internal fun validateEdit(edit: FinalGameEdit) {
    require(edit.teamA.isNotEmpty() && edit.teamB.isNotEmpty()) { "Both teams need at least one player" }
    val everyone = (edit.teamA + edit.teamB).map { it.playerId }
    require(everyone.toSet().size == everyone.size) { "A player can only be in a game once" }
    require((edit.teamA + edit.teamB).all { it.goals >= 0 }) { "Goals can't be negative" }
    require(edit.score == null || (edit.score.a >= 0 && edit.score.b >= 0)) { "A score can't be negative" }
}

/**
 * An edit may add a score that was never recorded, or keep it unrecorded, but never turn a
 * known score into an unknown one: only an import creates a game without a score.
 *
 * @throws IllegalArgumentException if [edit] has no score and [existing] has one.
 */
internal fun requireScoreKept(existing: FinalGame, edit: FinalGameEdit) {
    require(edit.score != null || existing.score == null) { "A recorded score can't be removed" }
}

/**
 * How a game's teams count as chosen after [edit]. A balancer-picked game whose line-ups
 * change becomes [Selection.EDITED]; goals, score, winner or date alone don't change it,
 * and EDITED, MANUAL and UNKNOWN games stay as they are (nobody knows how an UNKNOWN game's
 * teams were first chosen, so an edit can't say either).
 */
internal fun selectionAfterEdit(existing: FinalGame, edit: FinalGameEdit): Selection {
    fun List<PlayerGoals>.ids() = map { it.playerId }.toSet()
    val sameTeams = existing.teamA.ids() == edit.teamA.ids() && existing.teamB.ids() == edit.teamB.ids()
    return if (existing.selection == Selection.GENERATED && !sameTeams) Selection.EDITED else existing.selection
}
