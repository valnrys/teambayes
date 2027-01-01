package io.github.valnrys.teambayes.backup

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.valnrys.teambayes.AppNavigation
import io.github.valnrys.teambayes.R
import io.github.valnrys.teambayes.matchday.MinTouchTarget
import io.github.valnrys.teambayes.ui.theme.TeamBayesShapes

/** Lets tests find the row on the Players list. */
internal const val BACKUP_ENTRY_TAG = "backup-entry"

/**
 * Whether the Back up & restore page covers the Players tab.
 *
 * It is the Players tab's second inner page (beside a player's detail), opened from the
 * row at the foot of the list. Back, or its "← Players" button, closes it. It's kept in
 * the shell rather than the Players ViewModel so the Players screen needs no more than a
 * callback to open it. Saved through rotation and process death by [rememberBackupPage].
 */
@Stable
class BackupPage(open: Boolean = false) {
    /** True while the page shows in place of the Players tab. */
    var isOpen by mutableStateOf(open)
        private set

    fun open() {
        isOpen = true
    }

    fun close() {
        isOpen = false
    }

    companion object {
        val Saver: Saver<BackupPage, Boolean> = Saver(save = { it.isOpen }, restore = { BackupPage(it) })
    }
}

/**
 * A [BackupPage] that survives rotation and process death. It closes itself when the
 * Players tab is asked to show something of its own: the tab tapped again (its list), or
 * a player opened from Rankings or History (their page).
 */
@Composable
fun rememberBackupPage(navigation: AppNavigation): BackupPage {
    val page = rememberSaveable(saver = BackupPage.Saver) { BackupPage() }
    val playersAsked = navigation.showPlayerListRequest || navigation.openPlayerRequest != null
    LaunchedEffect(playersAsked) { if (playersAsked) page.close() }
    return page
}

/**
 * "Back up & restore", the last row of the Players list: a card like a player's row, with
 * a line saying what it's for. One 56dp target, announced as a button.
 */
@Composable
fun BackupEntryRow(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        shape = TeamBayesShapes.card,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .testTag(BACKUP_ENTRY_TAG),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onClick)
                .heightIn(min = 56.dp)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(stringResource(R.string.backup_entry_row), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(R.string.backup_entry_row_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * "Restore from a backup", the link on first run's first step, for a group that already
 * has a backup file (from another phone, or converted from the web version).
 */
@Composable
fun RestoreFromBackupLink(onClick: () -> Unit, modifier: Modifier = Modifier) {
    TextButton(onClick = onClick, modifier = modifier.heightIn(min = MinTouchTarget).padding(top = 4.dp)) {
        Text(stringResource(R.string.backup_first_run_link))
    }
}
