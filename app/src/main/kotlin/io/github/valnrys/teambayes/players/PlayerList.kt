package io.github.valnrys.teambayes.players

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import io.github.valnrys.teambayes.R
import io.github.valnrys.teambayes.data.StoredPlayer
import io.github.valnrys.teambayes.matchday.Badge
import io.github.valnrys.teambayes.matchday.GhostButton
import io.github.valnrys.teambayes.matchday.HintText
import io.github.valnrys.teambayes.matchday.MinTouchTarget
import io.github.valnrys.teambayes.matchday.StepHeading
import io.github.valnrys.teambayes.ui.theme.TeamBayesShapes
import io.github.valnrys.teambayes.ui.theme.TeamBayesTheme
import io.github.valnrys.teambayes.ui.theme.teamBayesColors

/** Lets tests find the players list. */
internal const val PLAYERS_LIST_TAG = "players-list"

/**
 * The list page: heading and "Show inactive", search, one row per player, "+ New player".
 *
 * One scrolling list, so at large font sizes or with the keyboard open nothing is pinned
 * and nothing is cut off.
 */
@Composable
internal fun PlayerList(state: PlayersUiState, actions: PlayersActions, contentPadding: PaddingValues) {
    val visible = state.visiblePlayers
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag(PLAYERS_LIST_TAG),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 16.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "header") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                StepHeading(stringResource(R.string.players_title), modifier = Modifier.weight(1f))
                ShowInactiveToggle(state.showInactive, actions::setShowInactive)
            }
        }
        item(key = "search") {
            OutlinedTextField(
                value = state.search,
                onValueChange = actions::setSearch,
                label = { Text(stringResource(R.string.search_players)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        items(visible, key = { it.id }) { player ->
            PlayerRow(player, state, actions)
        }
        if (visible.isEmpty()) {
            item(key = "empty") { HintText(stringResource(R.string.players_none_found)) }
        }
        item(key = "new-player") { NewPlayerSection(state, actions) }
    }
}

@Composable
private fun ShowInactiveToggle(checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .heightIn(min = MinTouchTarget)
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(
            text = stringResource(R.string.players_show_inactive),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

/**
 * One player: their name (opens their page), an Inactive badge, and the row's buttons:
 * rename, deactivate or reactivate, and delete only for someone in no game.
 *
 * While their name is being edited the row swaps to a text field with a save and a
 * cancel button.
 */
@Composable
private fun PlayerRow(player: StoredPlayer, state: PlayersUiState, actions: PlayersActions) {
    Surface(shape = TeamBayesShapes.card, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        val renaming = state.renaming?.takeIf { it.id == player.id }
        if (renaming != null) {
            RenameRow(player, renaming, actions)
            return@Surface
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp, end = 4.dp)) {
            val openLabel = stringResource(R.string.players_open_record, player.name)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 56.dp)
                    .clickable(onClickLabel = openLabel, role = Role.Button) { actions.openDetail(player.id) }
                    .padding(horizontal = 12.dp),
            ) {
                Text(
                    text = player.name,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (!player.active) Badge(stringResource(R.string.players_inactive), MaterialTheme.colorScheme.onSurfaceVariant)
            }
            GlyphButton("✎", stringResource(R.string.players_rename_action, player.name)) { actions.startRename(player.id) }
            if (player.active) {
                GlyphButton("⏸", stringResource(R.string.players_deactivate_action, player.name)) { actions.toggleActive(player.id) }
            } else {
                GlyphButton("↺", stringResource(R.string.players_reactivate_action, player.name)) { actions.toggleActive(player.id) }
            }
            if (state.canDelete(player.id)) {
                GlyphButton("🗑", stringResource(R.string.players_delete_action, player.name), MaterialTheme.teamBayesColors.red) {
                    actions.requestDelete(player.id)
                }
            }
        }
    }
}

/**
 * The name field of a row being renamed. It saves on the keyboard's Done, on the tick,
 * and when the field loses focus (as the web version saves on blur); the cross abandons.
 * A name that's blank or unchanged just closes. A taken name stays open with a message.
 */
@Composable
private fun RenameRow(player: StoredPlayer, renaming: Renaming, actions: PlayersActions) {
    val focus = remember { FocusRequester() }
    var hadFocus by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Row(
        verticalAlignment = Alignment.Top,
        modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
    ) {
        OutlinedTextField(
            value = renaming.text,
            onValueChange = actions::setRenameText,
            label = { Text(stringResource(R.string.players_rename_label)) },
            singleLine = true,
            isError = renaming.duplicate != null,
            supportingText = renaming.duplicate?.let { { Text(stringResource(R.string.player_already_exists, it)) } },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { actions.commitRename(player.id) }),
            modifier = Modifier
                .weight(1f)
                .focusRequester(focus)
                .onFocusChanged {
                    if (it.isFocused) {
                        hadFocus = true
                    } else if (hadFocus) {
                        hadFocus = false
                        actions.commitRename(player.id)
                    }
                },
        )
        GlyphButton("✓", stringResource(R.string.players_rename_save, player.name), modifier = Modifier.padding(top = 4.dp)) {
            actions.commitRename(player.id)
        }
        GlyphButton("✕", stringResource(R.string.players_rename_cancel, player.name), modifier = Modifier.padding(top = 4.dp)) {
            actions.cancelRename()
        }
    }
}

/**
 * A text glyph as a 48dp button (the web version's ✎ ⏸ ↺), with a spoken name for
 * TalkBack, which couldn't say anything useful about the glyph itself.
 */
@Composable
private fun GlyphButton(
    glyph: String,
    description: String,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(MinTouchTarget)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
    ) {
        Text(
            text = glyph,
            style = MaterialTheme.typography.titleMedium,
            color = color,
            modifier = Modifier.clearAndSetSemantics { },
        )
    }
}

/** "+ New player", which turns into a name field with Add and Cancel. Add opens "Where do they fit?". */
@Composable
private fun NewPlayerSection(state: PlayersUiState, actions: PlayersActions) {
    if (!state.adding) {
        GhostButton(
            text = stringResource(R.string.new_player),
            onClick = actions::startAdding,
            modifier = Modifier.fillMaxWidth(),
        )
        return
    }
    val keyboard = LocalSoftwareKeyboardController.current
    val duplicate = state.duplicateName
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
        OutlinedTextField(
            value = state.newPlayerName,
            onValueChange = actions::setNewPlayerName,
            label = { Text(stringResource(R.string.new_player)) },
            singleLine = true,
            isError = duplicate != null,
            supportingText = duplicate?.let { { Text(stringResource(R.string.player_already_exists, it)) } },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(
                onDone = { if (state.newPlayerName.isBlank()) keyboard?.hide() else actions.addPlayer() },
            ),
            modifier = Modifier
                .weight(1f)
                .focusRequester(focus),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 8.dp)) {
            GhostButton(
                text = stringResource(R.string.add),
                onClick = actions::addPlayer,
                enabled = state.newPlayerName.isNotBlank(),
                modifier = Modifier.widthIn(min = 72.dp),
            )
            TextButton(onClick = actions::cancelAdding, modifier = Modifier.heightIn(min = MinTouchTarget).padding(top = 2.dp)) {
                Text(stringResource(R.string.cancel))
            }
        }
    }
}

/**
 * "Delete Ottoline?", or, if storage says she's in a game after all, why she can't be
 * and an offer to deactivate instead. Standard Material dialog, so TalkBack announces it
 * and back or a tap outside counts as Cancel.
 */
@Composable
internal fun DeleteDialog(prompt: DeletePrompt, actions: PlayersActions) {
    if (prompt.refused) {
        AlertDialog(
            onDismissRequest = actions::dismissDelete,
            title = { Text(stringResource(R.string.players_delete_refused_title, prompt.name), modifier = Modifier.semantics { heading() }) },
            text = { Text(stringResource(R.string.players_delete_refused_body), style = MaterialTheme.typography.bodyLarge) },
            dismissButton = { TextButton(onClick = actions::dismissDelete) { Text(stringResource(R.string.ok)) } },
            confirmButton = { TextButton(onClick = actions::deactivateInstead) { Text(stringResource(R.string.players_deactivate_confirm)) } },
        )
    } else {
        AlertDialog(
            onDismissRequest = actions::dismissDelete,
            title = { Text(stringResource(R.string.players_delete_title, prompt.name), modifier = Modifier.semantics { heading() }) },
            text = { Text(stringResource(R.string.players_delete_body), style = MaterialTheme.typography.bodyLarge) },
            dismissButton = { TextButton(onClick = actions::dismissDelete) { Text(stringResource(R.string.cancel)) } },
            confirmButton = {
                TextButton(onClick = actions::confirmDelete, enabled = !prompt.working) {
                    Text(stringResource(R.string.players_delete_confirm), color = MaterialTheme.teamBayesColors.red)
                }
            },
        )
    }
}

@Preview(showBackground = true, name = "Players list")
@Composable
private fun PlayerListPreview() {
    val players = listOf("Augustina", "Bramwell", "Kazimir", "Ottoline", "Zephyra").mapIndexed { i, name ->
        StoredPlayer(id = "p$i", name = name, active = name != "Kazimir", startingMu = 25.0, createdAt = 0)
    }
    TeamBayesTheme {
        PlayersScreen(
            state = PlayersUiState(loading = false, players = players, playedIds = setOf("p0", "p1"), showInactive = true),
            actions = NoPlayersActions,
        )
    }
}
