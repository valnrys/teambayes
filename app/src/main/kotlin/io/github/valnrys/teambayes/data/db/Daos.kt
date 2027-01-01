package io.github.valnrys.teambayes.data.db

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.Query
import androidx.room3.Transaction
import kotlinx.coroutines.flow.Flow

/** Database access for players. Used through [io.github.valnrys.teambayes.data.PlayerRepository]. */
@Dao
interface PlayerDao {
    @Query("SELECT * FROM players ORDER BY name COLLATE NOCASE, id")
    fun observeAll(): Flow<List<PlayerEntity>>

    @Query("SELECT * FROM players")
    suspend fun getAll(): List<PlayerEntity>

    /** Only for replacing everything from a backup; fails on a foreign key while any appearance remains. */
    @Query("DELETE FROM players")
    suspend fun deleteAll()

    @Query("SELECT id FROM players WHERE id IN (:ids)")
    suspend fun existingIds(ids: List<String>): List<String>

    /** Fails with a constraint error if a name is already taken. */
    @Insert
    suspend fun insertAll(players: List<PlayerEntity>)

    @Query("UPDATE players SET name = :name WHERE id = :id")
    suspend fun rename(id: String, name: String)

    /** Returns how many rows changed: 0 if there is no such player. */
    @Query("UPDATE players SET active = :active WHERE id = :id")
    suspend fun setActive(id: String, active: Boolean): Int

    /** How many games, pending or final, the player appears in. */
    @Query("SELECT COUNT(*) FROM appearances WHERE player_id = :id")
    suspend fun appearanceCount(id: String): Int

    @Query("SELECT DISTINCT player_id FROM appearances")
    fun observeIdsWithAppearances(): Flow<List<String>>

    /** Fails with a foreign-key error if the player has any appearance, which protects history. */
    @Query("DELETE FROM players WHERE id = :id")
    suspend fun delete(id: String)
}

/** Database access for games and their appearances. Used through [io.github.valnrys.teambayes.data.GameRepository]. */
@Dao
interface GameDao {
    @Transaction
    @Query("SELECT * FROM games WHERE status = 'pending' LIMIT 1")
    fun observePending(): Flow<GameWithAppearances?>

    @Transaction
    @Query("SELECT * FROM games WHERE status = 'final' ORDER BY played_at, created_at, id")
    fun observeFinal(): Flow<List<GameWithAppearances>>

    @Query("SELECT * FROM games WHERE status = 'pending' LIMIT 1")
    suspend fun getPending(): GameEntity?

    @Transaction
    @Query("SELECT * FROM games WHERE id = :gameId AND status = 'final'")
    suspend fun getFinal(gameId: String): GameWithAppearances?

    /**
     * Rewrites a final game's own row. Returns how many rows changed: 0 if [gameId] isn't
     * a final game, so a pending game can never be edited this way.
     */
    @Query(
        "UPDATE games SET played_at = :playedAt, winner = :winner, score_a = :scoreA, score_b = :scoreB, " +
            "selection = :selection WHERE id = :gameId AND status = 'final'",
    )
    suspend fun updateFinal(gameId: String, playedAt: Long, winner: String, scoreA: Int?, scoreB: Int?, selection: String): Int

    @Query("DELETE FROM appearances WHERE game_id = :gameId")
    suspend fun deleteAppearances(gameId: String)

    @Insert
    suspend fun insertGame(game: GameEntity)

    /** Fails with a constraint error on a repeated id. */
    @Insert
    suspend fun insertGames(games: List<GameEntity>)

    /** Every final game with its appearances, in replay order: a one-off read of [observeFinal]. */
    @Transaction
    @Query("SELECT * FROM games WHERE status = 'final' ORDER BY played_at, created_at, id")
    suspend fun getAllFinal(): List<GameWithAppearances>

    /**
     * Only for replacing everything from a backup. Deletes every game, pending or final, and
     * by the cascade every appearance. [io.github.valnrys.teambayes.data.RoomBackupRepository]
     * refuses first if a game is pending.
     */
    @Query("DELETE FROM games")
    suspend fun deleteAll()

    @Insert
    suspend fun insertAppearances(appearances: List<AppearanceEntity>)

    /** Returns how many rows changed: 0 if that player isn't in that game. */
    @Query("UPDATE appearances SET goals = :goals WHERE game_id = :gameId AND player_id = :playerId")
    suspend fun setGoals(gameId: String, playerId: String, goals: Int): Int

    @Query("UPDATE games SET score_a = :scoreA, score_b = :scoreB WHERE id = :gameId")
    suspend fun setScore(gameId: String, scoreA: Int?, scoreB: Int?)

    /** Turns a pending game final, and frees the one-pending slot. */
    @Query(
        "UPDATE games SET status = 'final', pending_slot = NULL, winner = :winner, " +
            "score_a = :scoreA, score_b = :scoreB WHERE id = :gameId AND status = 'pending'",
    )
    suspend fun finalise(gameId: String, winner: String, scoreA: Int, scoreB: Int)

    /**
     * Appearances are deleted too, by the foreign key's cascade. Only a *pending* game can
     * be deleted this way, so a mistake can never erase finished history.
     */
    @Query("DELETE FROM games WHERE id = :gameId AND status = 'pending'")
    suspend fun deletePendingGame(gameId: String)

    /**
     * Deletes a *final* game and, by the cascade, its appearances. Returns how many rows
     * went: 0 if [gameId] isn't a final game. Kept apart from [deletePendingGame] so each
     * call says which kind of game it means to delete.
     */
    @Query("DELETE FROM games WHERE id = :gameId AND status = 'final'")
    suspend fun deleteFinalGame(gameId: String): Int
}
