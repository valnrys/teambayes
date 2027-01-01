package io.github.valnrys.teambayes

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import io.github.valnrys.teambayes.ui.theme.TeamBayesTheme

/**
 * The app's only activity. Every screen is a Compose function shown inside it.
 *
 * It takes the shared [AppContainer] from [TeamBayesApplication], which built it before
 * any screen, and hands it to [TeamBayesApp].
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = (application as TeamBayesApplication).container
        // Coming back to the app after Back closed it (same process): check again for a
        // safety copy left by a restore that never happened.
        if (savedInstanceState == null) container.forgetLeftoverSafetyCopySoon()
        // Draw behind the status and navigation bars; screens apply the insets they need.
        enableEdgeToEdge()
        setContent {
            TeamBayesTheme {
                TeamBayesApp(container)
            }
        }
    }
}
