package io.github.valnrys.teambayes.data

import io.github.valnrys.teambayes.data.db.PlayerDao
import io.github.valnrys.teambayes.data.db.PlayerEntity
import io.github.valnrys.teambayes.data.db.TeamBayesDatabase
import io.github.valnrys.teambayes.engine.Prior
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.room3.withWriteTransaction

/**
 * A player as the app stores them.
 *
 * Skill is deliberately not stored: only the [startingMu] the player was given when they
 * joined is. Their current rating is worked out by replaying games (see [RatingsRepository]).
 *
 * @property id unique id, a UUID string.
 * @property name unique among players, ignoring upper/lower case.
 * @property active whether the player appears on the match-day roster.
 * @property startingMu skill estimate before any game; sigma always starts at
 *   [io.github.valnrys.teambayes.engine.EngineConfig.SIGMA0].
 * @property createdAt when the player was added, in epoch milliseconds.
 */
data class StoredPlayer(
    val id: String,
    val name: String,
    val active: Boolean,
    val startingMu: Double,
    val createdAt: Long,
)

/**
 * Where the app's players live.
 *
 * Every write is a single database transaction: it fully happens or not at all.
 */
interface PlayerRepository {
    /** All players, active and inactive, alphabetical by name. */
    val players: Flow<List<StoredPlayer>>

    /**
     * The ids of every player who appears in at least one game, pending or final. These
     * are the players [deletePlayer] refuses; the Players screen uses it to offer Delete
     * only where it will work. Updates whenever a game is saved, changed or deleted.
     */
    val playerIdsInGames: Flow<Set<String>>

    /** First run: names best-to-worst; starting mu from Prior.fromRankOrder. Rejects duplicates (case-insensitive) with DuplicateNameException. */
    suspend fun addPlayersInOrder(namesBestToWorst: List<String>)

    /** Later add, with a starting mu chosen by the caller (Prior.insertBetween). Returns the new id. */
    suspend fun addPlayer(name: String, startingMu: Double): String

    /**
     * Gives player [id] a new name, cleaned as when adding (see [normaliseName]).
     *
     * The same duplicate rule as adding: no two players may share a name, ignoring case,
     * and that includes letters beyond A-Z ("Émile" and "émile"). Inactive players count.
     * A player may be renamed to their own name in a different case ("ottoline" to
     * "Ottoline"). Renaming to exactly the current name does nothing.
     *
     * @throws DuplicateNameException if another player already has the name.
     * @throws NoSuchPlayerException if there is no player [id].
     * @throws IllegalArgumentException if the name is blank.
     */
    suspend fun renamePlayer(id: String, newName: String)

    /**
     * Marks player [id] active (on the match-day roster) or inactive (hidden from it, but
     * kept with all their games, ratings and name). This is how a player leaves the group:
     * their history still counts.
     *
     * @throws NoSuchPlayerException if there is no player [id].
     */
    suspend fun setActive(id: String, active: Boolean)

    /**
     * Deletes player [id] for good. Only allowed for a player who has never appeared in
     * any game, pending or final (say, a typo added by mistake), because deleting anyone
     * else would rewrite every rating they played against. For everyone else, deactivate
     * with [setActive] instead.
     *
     * @throws PlayerHasGamesException if the player appears in any game.
     * @throws NoSuchPlayerException if there is no player [id].
     */
    suspend fun deletePlayer(id: String)
}

/** Thrown when a player's [name] is already taken, ignoring upper/lower case. */
class DuplicateNameException(val name: String) : IllegalArgumentException("Player '$name' already exists")

/** Thrown when there is no player with the given [id], for example one just deleted. */
class NoSuchPlayerException(val id: String) : NoSuchElementException("No player '$id'")

/**
 * Thrown by [PlayerRepository.deletePlayer] for a player who appears in a game. Deactivate
 * them instead.
 */
class PlayerHasGamesException(val id: String) :
    IllegalStateException("Player '$id' has played, so can only be deactivated")

/**
 * [PlayerRepository] backed by the Room database.
 *
 * @param now the clock, in epoch milliseconds; replaced in tests.
 * @param newId makes a fresh player id; replaced in tests.
 */
class RoomPlayerRepository(
    private val database: TeamBayesDatabase,
    private val now: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : PlayerRepository {

    private val dao: PlayerDao = database.playerDao()

    override val players: Flow<List<StoredPlayer>> =
        dao.observeAll().map { rows -> rows.map { it.toStoredPlayer() } }

    override val playerIdsInGames: Flow<Set<String>> =
        // Goal taps rewrite `appearances` too; only pass on a change in who has played.
        dao.observeIdsWithAppearances().map { it.toSet() }.distinctUntilChanged()

    override suspend fun addPlayersInOrder(namesBestToWorst: List<String>) {
        val names = namesBestToWorst.map(::cleanName)
        val mus = Prior.fromRankOrder(names.size)
        insertAll(names.zip(mus) { name, mu -> NewPlayer(newId(), name, mu) })
    }

    override suspend fun addPlayer(name: String, startingMu: Double): String {
        require(startingMu.isFinite()) { "startingMu must be finite, was $startingMu" }
        val player = NewPlayer(newId(), cleanName(name), startingMu)
        insertAll(listOf(player))
        return player.id
    }

    override suspend fun renamePlayer(id: String, newName: String) {
        val name = cleanName(newName)
        database.withWriteTransaction {
            val all = dao.getAll()
            val current = all.firstOrNull { it.id == id } ?: throw NoSuchPlayerException(id)
            if (current.name == name) return@withWriteTransaction
            // Compared in Kotlin, not just by the NOCASE index, so "Émile" and "émile" clash too.
            if (all.any { it.id != id && it.name.lowercase() == name.lowercase() }) throw DuplicateNameException(name)
            dao.rename(id, name)
        }
    }

    override suspend fun setActive(id: String, active: Boolean) {
        database.withWriteTransaction {
            if (dao.setActive(id, active) == 0) throw NoSuchPlayerException(id)
        }
    }

    override suspend fun deletePlayer(id: String) {
        database.withWriteTransaction {
            if (dao.existingIds(listOf(id)).isEmpty()) throw NoSuchPlayerException(id)
            // The foreign key would refuse too, but with a raw constraint error; this says why.
            if (dao.appearanceCount(id) > 0) throw PlayerHasGamesException(id)
            dao.delete(id)
        }
    }

    /** A player about to be added. */
    private class NewPlayer(val id: String, val name: String, val startingMu: Double)

    /** Adds all [players] or none: one transaction. */
    private suspend fun insertAll(players: List<NewPlayer>) {
        if (players.isEmpty()) return
        database.withWriteTransaction {
            // SQLite's NOCASE only folds A-Z, so also compare in Kotlin to catch "Émile" and "émile".
            val taken = dao.getAll().map { it.name.lowercase() }.toMutableSet()
            val createdAt = now()
            val rows = players.map { player ->
                if (!taken.add(player.name.lowercase())) throw DuplicateNameException(player.name)
                PlayerEntity(
                    id = player.id,
                    name = player.name,
                    active = true,
                    startingMu = player.startingMu,
                    createdAt = createdAt,
                )
            }
            dao.insertAll(rows)
        }
    }

    private fun cleanName(name: String): String =
        normaliseName(name).also { require(it.isNotEmpty()) { "A player's name can't be blank" } }
}
