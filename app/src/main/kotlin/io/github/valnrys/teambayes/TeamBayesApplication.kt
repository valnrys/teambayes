package io.github.valnrys.teambayes

import android.app.Application
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The app's `Application`: Android creates it once, before any screen. It builds the
 * [AppContainer] so every screen shares the same database. Registered in the manifest.
 *
 * It's `open` for one reason: the instrumented tests run the app with their own subclass,
 * which overrides [createContainer] to use an in-memory database, so a test can never
 * touch the real one on the phone (see `TeamBayesTestRunner` in `src/androidTest`).
 */
open class TeamBayesApplication : Application() {

    /** The app's shared database and repositories. A test subclass may replace it between tests. */
    lateinit var container: AppContainer
        protected set

    override fun onCreate() {
        super.onCreate()
        container = createContainer()
        // A safety copy left by a restore that never happened is forgotten now, before any
        // screen can finish a game on top of it. Off the main thread; the database opens here.
        val starting = container
        startUpScope.launch {
            try {
                starting.forgetLeftoverSafetyCopy()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The Backup page checks again when it opens.
            }
        }
    }

    /** Work the app starts on its own, once, as the process begins. Lives as long as the process. */
    private val startUpScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Builds the container. The app uses the database file on the phone. */
    protected open fun createContainer(): AppContainer = AppContainer(this)
}
