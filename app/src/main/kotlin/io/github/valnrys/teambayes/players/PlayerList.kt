package io.github.valnrys.teambayes.players

import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.valnrys.teambayes.R
import io.github.valnrys.teambayes.data.StoredPlayer
import io.github.valnrys.teambayes.matchday.Badge
import io.github.valnrys.teambayes.matchday.GhostButton
import io.github.valnrys.teambayes.matchday.HintText
import io.github.valnrys.teambayes.matchday.MinTouchTarget
import io.github.valnrys.teambayes.matchday.ProblemText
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
        // The status bar's inset is padding outside the list, not inside it, so rows
        // scroll out of sight below the clock rather than behind it.
        modifier = Modifier
            .fillMaxSize()
            .padding(
                top = contentPadding.calculateTopPadding(),
                // The sides too: a camera cutout in landscape.
                start = contentPadding.calculateStartPadding(LocalLayoutDirection.current),
                end = contentPadding.calculateEndPadding(LocalLayoutDirection.current),
            )
            .testTag(PLAYERS_LIST_TAG),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 8.dp,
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
        // Above the rows, so it's seen (and read by TalkBack) with a full squad below.
        // A failed read isn't "no players": say what's wrong instead, until a read works.
        if (state.failed) {
            item(key = "failed") { ProblemText(R.string.players_load_failed) }
        }
        items(visible, key = { it.id }) { player ->
            PlayerRow(player, state, actions)
        }
        if (!state.failed && visible.isEmpty()) {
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
 *
 * With large text on a narrow phone, the buttons move to a line of their own under the
 * name rather than squeezing it to a letter or two (see [BesideOrBelow]).
 */
@Composable
private fun PlayerRow(player: StoredPlayer, state: PlayersUiState, actions: PlayersActions) {
    Surface(shape = TeamBayesShapes.card, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        val renaming = state.renaming?.takeIf { it.id == player.id }
        if (renaming != null) {
            RenameRow(player, renaming, actions)
            return@Surface
        }
        val canDelete = state.canDelete(player.id)
        BesideOrBelow(
            actionsWidth = MinTouchTarget * (if (canDelete) 3 else 2),
            modifier = Modifier.padding(horizontal = 4.dp),
            main = { mainModifier ->
                val openLabel = stringResource(R.string.players_open_record, player.name)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = mainModifier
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
            },
            actions = {
                RowIconButton(R.drawable.ic_players_rename, stringResource(R.string.players_rename_action, player.name)) {
                    actions.startRename(player.id)
                }
                if (player.active) {
                    RowIconButton(R.drawable.ic_players_deactivate, stringResource(R.string.players_deactivate_action, player.name)) {
                        actions.toggleActive(player.id)
                    }
                } else {
                    RowIconButton(R.drawable.ic_players_reactivate, stringResource(R.string.players_reactivate_action, player.name)) {
                        actions.toggleActive(player.id)
                    }
                }
                if (canDelete) {
                    RowIconButton(
                        R.drawable.ic_players_delete,
                        stringResource(R.string.players_delete_action, player.name),
                        MaterialTheme.teamBayesColors.red,
                    ) { actions.requestDelete(player.id) }
                }
            },
        )
    }
}

/**
 * The name field of a row being renamed. Only the keyboard's Done and the tick save; the
 * cross, and the system back gesture (handled by the Route), abandon the change. A name
 * that's blank or unchanged just closes. A taken name stays open with a message.
 *
 * The web version also saves when the field loses focus. This deliberately doesn't: on a
 * phone, focus moves for reasons that aren't "I'm done" (TalkBack stepping to the cross,
 * rotating, switching tab), and a half-typed name would be saved.
 */
@Composable
private fun RenameRow(player: StoredPlayer, renaming: Renaming, actions: PlayersActions) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    BesideOrBelow(
        actionsWidth = MinTouchTarget * 2,
        minMainWidth = 160.dp,
        alignment = Alignment.Top,
        modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        main = { mainModifier ->
            OutlinedTextField(
                value = renaming.text,
                onValueChange = actions::setRenameText,
                label = { Text(stringResource(R.string.players_rename_label)) },
                singleLine = true,
                isError = renaming.duplicate != null,
                supportingText = renaming.duplicate?.let { { Text(stringResource(R.string.player_already_exists, it)) } },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { actions.commitRename(player.id) }),
                modifier = mainModifier.focusRequester(focus),
            )
        },
        actions = {
            RowIconButton(R.drawable.ic_players_save, stringResource(R.string.players_rename_save, player.name), modifier = Modifier.padding(top = 4.dp)) {
                actions.commitRename(player.id)
            }
            RowIconButton(R.drawable.ic_players_cancel, stringResource(R.string.players_rename_cancel, player.name), modifier = Modifier.padding(top = 4.dp)) {
                actions.cancelRename()
            }
        },
    )
}

/**
 * [main] with a row of [actions] beside it at its end, or, when that would leave [main]
 * narrower than [minMainWidth] (large text on a narrow phone), with the actions on a line
 * of their own below, at the end. [minMainWidth] grows with the font size, so the switch
 * happens when the text would otherwise be squeezed, whatever the screen.
 *
 * @param actionsWidth how wide the actions are together.
 * @param main draws the main part; apply the modifier it's given, which sizes it.
 */
@Composable
private fun BesideOrBelow(
    actionsWidth: Dp,
    modifier: Modifier = Modifier,
    minMainWidth: Dp = 120.dp,
    alignment: Alignment.Vertical = Alignment.CenterVertically,
    main: @Composable (Modifier) -> Unit,
    actions: @Composable RowScope.() -> Unit,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier.fillMaxWidth()) {
        if (maxWidth - actionsWidth >= minMainWidth * fontScale) {
            Row(verticalAlignment = alignment) {
                main(Modifier.weight(1f))
                actions()
            }
        } else {
            Column {
                main(Modifier.fillMaxWidth())
                Row(modifier = Modifier.align(Alignment.End), content = actions)
            }
        }
    }
}

/**
 * One of the row's icon buttons: a 48dp target, a one-colour icon tinted like the tab
 * icons (so it follows light and dark themes), and a spoken name for TalkBack.
 */
@Composable
private fun RowIconButton(
    @DrawableRes icon: Int,
    description: String,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    IconButton(onClick = onClick, modifier = modifier.size(MinTouchTarget)) {
        Icon(painterResource(icon), contentDescription = description, tint = tint)
    }
}

/**
 * "+ New player", which turns into a name field with Add and Cancel. Add opens "Where do
 * they fit?". The buttons sit under the field, so the field keeps the full width for a
 * long name at any text size.
 */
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
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
                .fillMaxWidth()
                .focusRequester(focus),
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            TextButton(onClick = actions::cancelAdding, modifier = Modifier.heightIn(min = MinTouchTarget)) {
                Text(stringResource(R.string.cancel))
            }
            GhostButton(
                text = stringResource(R.string.add),
                onClick = actions::addPlayer,
                enabled = state.newPlayerName.isNotBlank(),
                modifier = Modifier.widthIn(min = 96.dp),
            )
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
