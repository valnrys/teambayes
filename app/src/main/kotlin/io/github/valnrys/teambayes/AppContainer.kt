package io.github.valnrys.teambayes

import android.content.Context
import io.github.valnrys.teambayes.backup.SafetyCopy
import io.github.valnrys.teambayes.data.BackupRepository
import io.github.valnrys.teambayes.data.GameRepository
import io.github.valnrys.teambayes.data.PlayerRepository
import io.github.valnrys.teambayes.data.RatingsRepository
import io.github.valnrys.teambayes.data.RoomBackupRepository
import io.github.valnrys.teambayes.data.RoomGameRepository
import io.github.valnrys.teambayes.data.RoomPlayerRepository
import io.github.valnrys.teambayes.data.db.TeamBayesDatabase
import java.io.File

/**
 * Holds the things the whole app shares: the database and the repositories on top of it.
 *
 * It is built once, by [TeamBayesApplication], and reached from anywhere with a [Context]
 * through `(context.applicationContext as TeamBayesApplication).container`. We wire it by
 * hand instead of using a dependency-injection library: there are only a handful of objects.
 *
 * @property database the database everything is stored in. The app uses the file on the
 *   phone; tests pass an in-memory one, so each starts empty and leaves nothing behind.
 * @property safetyCopy the copy kept before a restore, so it can be undone. The process's
 *   only instance, so its lock is shared by everything that touches the copy.
 */
class AppContainer(val database: TeamBayesDatabase, val safetyCopy: SafetyCopy) {

    /** The app's own container, on the phone's database file. Room opens it on first use, not here. */
    constructor(context: Context) : this(
        TeamBayesDatabase.create(context),
        SafetyCopy(File(context.filesDir, SafetyCopy.DIR_NAME)),
    )

    val playerRepository: PlayerRepository = RoomPlayerRepository(database)
    val gameRepository: GameRepository = RoomGameRepository(database)
    val ratingsRepository = RatingsRepository(playerRepository, gameRepository)
    val backupRepository: BackupRepository = RoomBackupRepository(database)
}
