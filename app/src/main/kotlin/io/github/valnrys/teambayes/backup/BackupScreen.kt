package io.github.valnrys.teambayes.backup

import android.content.ActivityNotFoundException
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.valnrys.teambayes.AppContainer
import io.github.valnrys.teambayes.R
import io.github.valnrys.teambayes.matchday.ButtonRow
import io.github.valnrys.teambayes.matchday.GhostButton
import io.github.valnrys.teambayes.matchday.HintText
import io.github.valnrys.teambayes.matchday.MinTouchTarget
import io.github.valnrys.teambayes.matchday.PrimaryButton
import io.github.valnrys.teambayes.matchday.StepHeading
import io.github.valnrys.teambayes.ui.theme.SectionLabel
import io.github.valnrys.teambayes.ui.theme.TeamBayesShapes
import io.github.valnrys.teambayes.ui.theme.TeamBayesTheme
import io.github.valnrys.teambayes.ui.theme.teamBayesColors
import java.time.Instant
import java.time.ZoneId

/** Lets tests find the page. */
internal const val BACKUP_PAGE_TAG = "backup-page"

/** Lets tests find the line saying how the last request ended. */
internal const val BACKUP_OUTCOME_TAG = "backup-outcome"

/** The MIME type a backup file is saved as. */
private const val BACKUP_MIME = "application/json"

/**
 * File managers often label a backup as plain text or "unknown", so the open picker shows
 * every file; the backup's own check says whether it's one.
 */
private val OPEN_MIME_TYPES = arrayOf(BACKUP_MIME, "*/*")

/**
 * The Back up & restore page, from the Players list or from first run.
 *
 * The files are chosen in the system file picker, which needs no permission: it hands
 * the app that one file for as long as it's open, and nothing is kept afterwards. What
 * was picked goes straight to the [BackupViewModel], which does the reading, checking and
 * writing off the main thread.
 *
 * Back (the gesture or the page's button) leaves the page. Whatever is running carries on
 * and its result shows the next time the page opens.
 *
 * @param firstRun true when opened from first run: only Restore shows, and the back button
 *   says it goes back to adding players. After a restore, [onClose] moves the app on.
 * @param onClose leaves the page.
 */
@Composable
fun BackupRoute(
    container: AppContainer,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    firstRun: Boolean = false,
    viewModel: BackupViewModel = viewModel(factory = BackupViewModel.factory(container, LocalContext.current)),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val close = {
        viewModel.pageClosed()
        onClose()
    }
    // Newer than the shell's and first run's handlers, so it wins while the page shows.
    BackHandler(onBack = close)
    // The picker's result arrives before the page resumes. Either way, the picker is closed now.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.pickerClosed() }
    // Leaving the page any way (another tab, the Players tab tapped again) forgets a backup
    // being got ready, so the picker can't open later on its own. Rotation isn't leaving.
    val activity = LocalActivity.current
    DisposableEffect(viewModel) {
        // Each visit checks for a leftover safety copy; coming back from rotation doesn't count.
        viewModel.pageOpened()
        onDispose { if (activity?.isChangingConfigurations != true) viewModel.pageClosed() }
    }

    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(BACKUP_MIME)) { uri ->
        viewModel.backUpTo(uri?.toString())
    }
    val openLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        viewModel.restoreFrom(uri?.toString())
    }
    state.savePickerName?.let { name ->
        LaunchedEffect(name) {
            viewModel.savePickerOpened()
            try {
                saveLauncher.launch(name)
            } catch (_: ActivityNotFoundException) {
                viewModel.pickerUnavailable()
            }
        }
    }
    BackupScreen(
        state = state,
        actions = viewModel,
        firstRun = firstRun,
        onBack = close,
        // Checks the backup first; the picker opens below once it's ready.
        onBackUp = viewModel::prepareBackUp,
        onRestore = {
            if (viewModel.beginPick()) {
                try {
                    openLauncher.launch(OPEN_MIME_TYPES)
                } catch (_: ActivityNotFoundException) {
                    viewModel.pickerUnavailable()
                }
            }
        },
        modifier = modifier,
    )
}

/**
 * The page itself, drawn from [state]. Stateless, so tests and previews drive it with
 * plain values.
 *
 * @param onBackUp opens the "save a file" picker.
 * @param onRestore opens the "open a file" picker.
 * @param zone the time zone dates are shown in.
 */
@Composable
internal fun BackupScreen(
    state: BackupUiState,
    actions: BackupActions,
    firstRun: Boolean,
    onBack: () -> Unit,
    onBackUp: () -> Unit,
    onRestore: () -> Unit,
    modifier: Modifier = Modifier,
    zone: ZoneId = ZoneId.systemDefault(),
) {
    Scaffold(modifier = modifier, contentWindowInsets = WindowInsets.safeDrawing) { innerPadding ->
        PageContent(state, actions, firstRun, onBack, onBackUp, onRestore, innerPadding, zone)
    }
    state.restoreQuestion?.let { RestoreDialog(it, actions, zone) }
    state.refusal?.let { problem ->
        RefusalDialog(problem.sentence { it.asDay(zone) }.resolve(), actions::dismissRefusal)
    }
    state.undoQuestion?.let { UndoDialog(it, actions) }
}

@Composable
private fun PageContent(
    state: BackupUiState,
    actions: BackupActions,
    firstRun: Boolean,
    onBack: () -> Unit,
    onBackUp: () -> Unit,
    onRestore: () -> Unit,
    contentPadding: PaddingValues,
    zone: ZoneId,
) {
    val idle = !state.busy
    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag(BACKUP_PAGE_TAG)
            // Insets outside the scroll, so the page never scrolls behind the status bar.
            .padding(contentPadding)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TextButton(onClick = onBack, modifier = Modifier.heightIn(min = MinTouchTarget)) {
            Text(
                stringResource(if (firstRun) R.string.backup_back_to_first_run else R.string.backup_back_to_players),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        StepHeading(stringResource(if (firstRun) R.string.backup_first_run_title else R.string.backup_title))

        state.work?.let { Progress(it) }
        state.outcome?.let { OutcomeLine(it, zone) }
        if (firstRun && state.outcome is BackupOutcome.Restored) {
            PrimaryButton(stringResource(R.string.backup_continue), onClick = onBack, modifier = Modifier.fillMaxWidth())
        }

        // Shown on first run too, should a copy somehow be kept there: the organiser has to
        // be able to decide about it, since it blocks restoring.
        if (state.copyKept && state.copyKind != SafetyCopy.Kind.UNDO) {
            LeftCopyOffer(state.copyKind, idle, actions)
        } else if (state.copyKept) {
            UndoOffer(state.undoSince, idle, actions, zone)
        }
        if (!firstRun) {
            Body(stringResource(R.string.backup_explainer))

            SectionLabel(stringResource(R.string.backup_section_back_up), modifier = Modifier.padding(top = 8.dp).semantics { heading() })
            Body(stringResource(R.string.backup_back_up_body))
            Body(stringResource(R.string.backup_privacy))
            PrimaryButton(stringResource(R.string.backup_back_up_button), onClick = onBackUp, enabled = idle, modifier = Modifier.fillMaxWidth())

            SectionLabel(stringResource(R.string.backup_section_restore), modifier = Modifier.padding(top = 8.dp).semantics { heading() })
            Body(stringResource(R.string.backup_restore_body))
        } else {
            Body(stringResource(R.string.backup_first_run_body))
        }
        if (state.pendingGame) {
            Text(
                text = stringResource(R.string.backup_pending_blocks),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        val undoOnOffer = state.copyKept
        if (undoOnOffer) {
            Text(
                text = stringResource(if (state.copyKind != SafetyCopy.Kind.UNDO) R.string.backup_remove_copy_first else R.string.backup_undo_first),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        GhostButton(
            stringResource(R.string.backup_restore_button),
            onClick = onRestore,
            enabled = idle && !state.pendingGame && !undoOnOffer,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun Body(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** A bar and a line saying what's happening, read out by TalkBack when it starts. */
@Composable
private fun Progress(work: BackupWork) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        Text(
            text = stringResource(
                when (work) {
                    BackupWork.SAVING -> R.string.backup_work_saving
                    BackupWork.READING -> R.string.backup_work_reading
                    BackupWork.RESTORING -> R.string.backup_work_restoring
                    BackupWork.UNDOING -> R.string.backup_work_undoing
                    BackupWork.KEEPING -> R.string.backup_work_keeping
                    BackupWork.REMOVING -> R.string.backup_work_removing
                },
            ),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/**
 * How the last request ended, on a card that stays until the next one (or the page is
 * left). A problem is in the error colour, but its words say it's a problem too.
 */
@Composable
private fun OutcomeLine(outcome: BackupOutcome, zone: ZoneId) {
    Surface(shape = TeamBayesShapes.card, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Text(
            text = outcome.sentence { it.asDay(zone) }.resolve(),
            style = MaterialTheme.typography.bodyLarge,
            color = if (outcome.isProblem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .padding(16.dp)
                .testTag(BACKUP_OUTCOME_TAG)
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/** "A backup was restored on …", with Undo restore and Keep restored data. */
@Composable
private fun UndoOffer(since: Instant?, enabled: Boolean, actions: BackupActions, zone: ZoneId) {
    Surface(shape = TeamBayesShapes.card, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                // Without a readable time (a clock at or before 1970, say) it still offers both.
                if (since != null) stringResource(R.string.backup_undo_offer, since.asDayAndTime(zone)) else stringResource(R.string.backup_undo_offer_no_date),
                style = MaterialTheme.typography.bodyMedium,
            )
            ButtonRow {
                GhostButton(stringResource(R.string.backup_keep_button), onClick = actions::keepRestored, enabled = enabled)
                PrimaryButton(stringResource(R.string.backup_undo_button), onClick = actions::askUndo, enabled = enabled)
            }
        }
    }
}

/**
 * A kept copy that can't be put back: its restore failed, its undo is done, or this app
 * can't tell ([SafetyCopy.Kind]). Worded for which, and offered only for removing (the same
 * action as "Keep restored data").
 */
@Composable
private fun LeftCopyOffer(kind: SafetyCopy.Kind, enabled: Boolean, actions: BackupActions) {
    Surface(shape = TeamBayesShapes.card, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                stringResource(
                    when (kind) {
                        SafetyCopy.Kind.NOT_RESTORED -> R.string.backup_left_copy_offer
                        SafetyCopy.Kind.PUT_BACK -> R.string.backup_left_copy_offer_put_back
                        // True whichever it is: this app can't vouch for it, so it's never put back.
                        SafetyCopy.Kind.UNSURE, SafetyCopy.Kind.UNDO -> R.string.backup_left_copy_offer_unsure
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            ButtonRow {
                PrimaryButton(stringResource(R.string.backup_remove_copy_button), onClick = actions::keepRestored, enabled = enabled)
            }
        }
    }
}

/** "Replace everything on this phone?" with the backup's summary. Back or a tap outside cancels. */
@Composable
private fun RestoreDialog(question: RestoreQuestion, actions: BackupActions, zone: ZoneId) {
    AlertDialog(
        onDismissRequest = actions::cancelRestore,
        title = {
            Text(
                stringResource(if (question.replacesData) R.string.backup_confirm_title else R.string.backup_confirm_title_empty),
                modifier = Modifier.semantics { heading() },
            )
        },
        text = {
            // Scrolls, so the buttons stay reachable at a large font size in landscape.
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                question.lines(zone).forEach { Text(it.resolve(), style = MaterialTheme.typography.bodyLarge) }
            }
        },
        dismissButton = { TextButton(onClick = actions::cancelRestore) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(onClick = actions::confirmRestore) {
                if (question.noCopy != null && question.replacesData) {
                    Text(stringResource(R.string.backup_confirm_replace_anyway), color = MaterialTheme.teamBayesColors.red)
                } else if (question.replacesData) {
                    Text(stringResource(R.string.backup_confirm_replace), color = MaterialTheme.teamBayesColors.red)
                } else {
                    Text(stringResource(R.string.backup_confirm_restore))
                }
            }
        },
    )
}

/** "Can't restore this file", the reason, and that nothing changed. */
@Composable
private fun RefusalDialog(reason: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.backup_refused_title), modifier = Modifier.semantics { heading() }) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(reason, style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(R.string.backup_refused_nothing_changed), style = MaterialTheme.typography.bodyLarge)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
    )
}

/** "Undo the restore?": it replaces everything again, so it asks. */
@Composable
private fun UndoDialog(question: UndoQuestion, actions: BackupActions) {
    AlertDialog(
        onDismissRequest = actions::cancelUndo,
        title = { Text(stringResource(R.string.backup_undo_title), modifier = Modifier.semantics { heading() }) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    Words.Text(R.string.backup_undo_body, listOf(players(question.players), games(question.games))).resolve(),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        },
        dismissButton = { TextButton(onClick = actions::cancelUndo) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(onClick = actions::confirmUndo) {
                Text(stringResource(R.string.backup_undo_confirm), color = MaterialTheme.teamBayesColors.red)
            }
        },
    )
}

/** A [BackupActions] that does nothing, for previews and tests. */
internal open class NoBackupActions : BackupActions {
    override fun beginPick() = true
    override fun pickerClosed() = Unit
    override fun pickerUnavailable() = Unit
    override fun backUpTo(document: String?) = Unit
    override fun restoreFrom(document: String?) = Unit
    override fun confirmRestore() = Unit
    override fun cancelRestore() = Unit
    override fun dismissRefusal() = Unit
    override fun askUndo() = Unit
    override fun confirmUndo() = Unit
    override fun cancelUndo() = Unit
    override fun keepRestored() = Unit
    override fun pageClosed() = Unit
}

@Preview(showBackground = true, name = "Back up & restore")
@Composable
private fun BackupScreenPreview() {
    TeamBayesTheme {
        BackupScreen(
            state = BackupUiState(
                outcome = BackupOutcome.Saved(12, 34),
                copyKept = true,
                undoSince = Instant.parse("2027-01-01T18:30:00Z"),
            ),
            actions = NoBackupActions(),
            firstRun = false,
            onBack = {},
            onBackUp = {},
            onRestore = {},
        )
    }
}
