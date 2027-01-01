package io.github.valnrys.teambayes.players

import androidx.annotation.DrawableRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.valnrys.teambayes.R
import io.github.valnrys.teambayes.backup.BackupEntryRow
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
internal fun PlayerList(state: PlayersUiState, actions: PlayersActions, contentPadding: PaddingValues, onOpenBackup: (() -> Unit)? = null) {
    val visible = state.visiblePlayers
    // Which field to focus next: a player's id for a rename, or NEW_PLAYER_FIELD. Set
    // only by a tap, and deliberately not saved, so coming back to the tab, rotating or
    // scrolling the field back into view never pops the keyboard by itself.
    var focusNext by remember { mutableStateOf<String?>(null) }
    val focusManager = LocalFocusManager.current
    // Leaving the tab (or opening a player) drops focus, so the keyboard goes with it.
    DisposableEffect(Unit) { onDispose { focusManager.clearFocus(force = true) } }
    val rowFocus = RowFocus(
        next = focusNext,
        request = { key ->
            // Let go of whichever field has focus (say the new-player name) first, so
            // the keyboard's typing can't keep going into it.
            focusManager.clearFocus(force = true)
            focusNext = key
        },
        done = { focusNext = null },
    )
    LazyColumn(
        // Every inset is padding outside the list, not inside it: at the top so rows
        // scroll out of sight below the clock rather than behind it, at the sides for a
        // camera cutout in landscape, and at the bottom so the keyboard shrinks the list
        // and the focused field is kept in view above it.
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .testTag(PLAYERS_LIST_TAG),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 8.dp,
            bottom = 16.dp,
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
            PlayerRow(player, state, actions, rowFocus)
        }
        if (!state.failed && visible.isEmpty()) {
            item(key = "empty") { HintText(stringResource(R.string.players_none_found)) }
        }
        item(key = "new-player") { NewPlayerSection(state, actions, rowFocus) }
        if (onOpenBackup != null) item(key = "backup") { BackupEntryRow(onClick = onOpenBackup) }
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
private fun PlayerRow(player: StoredPlayer, state: PlayersUiState, actions: PlayersActions, rowFocus: RowFocus) {
    Surface(shape = TeamBayesShapes.card, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        val renaming = state.renaming?.takeIf { it.id == player.id }
        if (renaming != null) {
            RenameRow(player, renaming, actions, rowFocus)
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
                    rowFocus.request(player.id)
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
                        tint = MaterialTheme.teamBayesColors.red,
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
private fun RenameRow(player: StoredPlayer, renaming: Renaming, actions: PlayersActions, rowFocus: RowFocus) {
    val focus = remember { FocusRequester() }
    rowFocus.FocusWhenAsked(player.id, focus)
    // The field's text and cursor. The ViewModel keeps the text; the cursor lives here,
    // and starts at the end of the name, so typing adds to it rather than going in front.
    var field by remember(player.id) { mutableStateOf(TextFieldValue(renaming.text, TextRange(renaming.text.length))) }
    // If the ViewModel's text differs (it shortened a long paste, say), show its text.
    val shown = if (field.text == renaming.text) field else TextFieldValue(renaming.text, TextRange(renaming.text.length))
    BesideOrBelow(
        actionsWidth = MinTouchTarget * 2,
        minMainWidth = 160.dp,
        alignment = Alignment.Top,
        modifier = Modifier
            .keepInViewWhileFocused()
            .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        main = { mainModifier ->
            OutlinedTextField(
                value = shown,
                onValueChange = {
                    field = it
                    actions.setRenameText(it.text)
                },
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
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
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
private fun NewPlayerSection(state: PlayersUiState, actions: PlayersActions, rowFocus: RowFocus) {
    if (!state.adding) {
        GhostButton(
            text = stringResource(R.string.new_player),
            onClick = {
                rowFocus.request(NEW_PLAYER_FIELD)
                actions.startAdding()
            },
            modifier = Modifier.fillMaxWidth(),
        )
        return
    }
    val keyboard = LocalSoftwareKeyboardController.current
    val duplicate = state.duplicateName
    val focus = remember { FocusRequester() }
    rowFocus.FocusWhenAsked(NEW_PLAYER_FIELD, focus)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.keepInViewWhileFocused()) {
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

/** [RowFocus] key for the new-player name field. Player ids are UUIDs, so it can't clash. */
private const val NEW_PLAYER_FIELD = "new-player"

/**
 * A one-off "focus this field" asked for by a tap (the pencil, or "+ New player"), and
 * done once the field appears. Fields never focus themselves on appearing: that used to
 * pop the keyboard on every return to the tab.
 */
private class RowFocus(val next: String?, val request: (String) -> Unit, val done: () -> Unit) {
    @Composable
    fun FocusWhenAsked(key: String, focus: FocusRequester) {
        val asked = next == key
        LaunchedEffect(asked) {
            if (asked) {
                focus.requestFocus()
                done()
            }
        }
    }
}

/**
 * Scrolls the whole of this (a field and its buttons) into view when a field inside
 * gains focus, and again while it has focus whenever the keyboard grows (it opens over
 * several frames) or this grows (a "name taken" message appears under the field). A
 * focused text field only brings itself into view, which left Cancel and Add hidden
 * behind the keyboard.
 *
 * Nothing happens when either shrinks: closing the keyboard leaves the field focused,
 * and someone who has scrolled up the list shouldn't be pulled back down to it.
 */
@OptIn(ExperimentalFoundationApi::class) // bringIntoViewRequester, on older Compose
@Composable
private fun Modifier.keepInViewWhileFocused(): Modifier {
    val requester = remember { BringIntoViewRequester() }
    var focused by remember { mutableStateOf(false) }
    var height by remember { mutableIntStateOf(0) }
    val keyboardHeight = WindowInsets.ime.getBottom(LocalDensity.current)
    val last = remember { KeptInView() }
    LaunchedEffect(focused, keyboardHeight, height) {
        val grew = shouldBringIntoView(last, focused, keyboardHeight, height)
        last.focused = focused
        last.keyboardHeight = keyboardHeight
        last.height = height
        if (grew) requester.bringIntoView()
    }
    return bringIntoViewRequester(requester)
        .onFocusChanged { focused = it.hasFocus }
        .onSizeChanged { height = it.height }
}

/**
 * Whether [keepInViewWhileFocused] should scroll: focus just arrived, or, while focused,
 * the keyboard or the group got taller. Never for shrinking.
 */
internal fun shouldBringIntoView(last: KeptInView, focused: Boolean, keyboardHeight: Int, height: Int): Boolean =
    focused && (!last.focused || keyboardHeight > last.keyboardHeight || height > last.height)

/** What [keepInViewWhileFocused] last saw, to tell growing from shrinking. Not state: changing it redraws nothing. */
internal class KeptInView(var focused: Boolean = false, var keyboardHeight: Int = 0, var height: Int = 0)
