package io.github.valnrys.teambayes.data

import androidx.room3.withReadTransaction
import androidx.room3.withWriteTransaction
import io.github.valnrys.teambayes.data.db.GameDao
import io.github.valnrys.teambayes.data.db.PlayerDao
import io.github.valnrys.teambayes.data.db.TeamBayesDatabase

/**
 * Everything a backup holds: every player and every final game, as one consistent pair
 * (every player a game names is in [players]).
 *
 * Not in it: the pending game (a backup is of finished history) and ratings (never stored;
 * they are replayed from these games).
 *
 * @property players every player, active or not, in no particular order.
 * @property games every final game, in replay order when read from storage.
 */
data class Snapshot(val players: List<StoredPlayer>, val games: List<FinalGame>)

/** Thrown by [BackupRepository.replaceAll] while a game is pending: it would be lost. */
class PendingGameBlocksRestoreException : IllegalStateException("Finish or discard the pending game first")

/** Reads all the stored history at once, and replaces it all at once: for backups. */
interface BackupRepository {
    /** Every player and final game, read in one transaction. */
    suspend fun snapshot(): Snapshot

    /**
     * Replaces all players and games with [snapshot] in one write transaction, keeping its
     * ids, times, selections, sources, winners and scores (a missing score stays missing).
     * Either all of it happens or none of it does: on any failure the old data is untouched.
     *
     * The caller checks [snapshot] first (the backup file's validator); the database's
     * constraints (unique ids and names, games naming only players in the snapshot) are
     * the last line of defence, and make it fail as a whole.
     *
     * @throws PendingGameBlocksRestoreException if a game is pending. Nothing is changed.
     */
    suspend fun replaceAll(snapshot: Snapshot)
}

/** [BackupRepository] backed by the Room database. */
class RoomBackupRepository(private val database: TeamBayesDatabase) : BackupRepository {

    private val players: PlayerDao = database.playerDao()
    private val games: GameDao = database.gameDao()

    override suspend fun snapshot(): Snapshot = database.withReadTransaction {
        Snapshot(
            players = players.getAll().map { it.toStoredPlayer() },
            games = games.getAllFinal().map { it.toFinalGame() },
        )
    }

    override suspend fun replaceAll(snapshot: Snapshot) {
        database.withWriteTransaction {
            if (games.getPending() != null) throw PendingGameBlocksRestoreException()
            // Games first: the cascade takes every appearance with them, which frees the
            // players for deletion (their foreign key protects anyone who has played).
            games.deleteAll()
            players.deleteAll()
            players.insertAll(snapshot.players.map { it.toEntity() })
            games.insertGames(snapshot.games.map { it.toEntity() })
            games.insertAppearances(snapshot.games.flatMap { it.toAppearanceEntities() })
        }
    }
}
