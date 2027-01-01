package io.github.valnrys.teambayes

import android.content.Context
import io.github.valnrys.teambayes.backup.SafetyCopy
import io.github.valnrys.teambayes.backup.forgetLeftover
import io.github.valnrys.teambayes.data.BackupRepository
import io.github.valnrys.teambayes.data.GameRepository
import io.github.valnrys.teambayes.data.PhoneClock
import io.github.valnrys.teambayes.data.PlayerRepository
import io.github.valnrys.teambayes.data.RatingsRepository
import io.github.valnrys.teambayes.data.RoomBackupRepository
import io.github.valnrys.teambayes.data.RoomGameRepository
import io.github.valnrys.teambayes.data.RoomPlayerRepository
import io.github.valnrys.teambayes.data.db.TeamBayesDatabase
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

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

    /** Work that belongs to the app, not to one screen. Lives as long as the process. */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Forgets a safety copy left by a restore that never happened (Android closed the app
     * between writing the copy and replacing), before a game can be finished on top of the
     * leftover data and make the copy look like a real "before". It also works out where an
     * interrupted restore or undo got to, from the fingerprint in the copy's note
     * ([io.github.valnrys.teambayes.backup.forgetIfNothingToUndo]).
     */
    suspend fun forgetLeftoverSafetyCopy() {
        safetyCopy.forgetLeftover(backupRepository, PhoneClock.instant())
    }

    /**
     * Runs [forgetLeftoverSafetyCopy] in the background, ignoring failures (the Backup page
     * checks again). Called as the process starts and each time the activity is made, so a
     * return to the app checks too. Backup work in flight holds the copy's lock, so this
     * waits for it to finish. The app doesn't wait for the returned job; tests join it.
     */
    fun forgetLeftoverSafetyCopySoon(): Job =
        appScope.launch {
            try {
                forgetLeftoverSafetyCopy()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The Backup page checks again on every visit.
            }
        }
}
