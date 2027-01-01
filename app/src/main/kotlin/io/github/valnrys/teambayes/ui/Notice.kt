package io.github.valnrys.teambayes.ui

import androidx.annotation.StringRes
import androidx.activity.compose.LocalActivity
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.res.stringResource
import java.util.concurrent.atomic.AtomicLong

private val nextNoticeId = AtomicLong()

/**
 * A one-off message for a screen's snackbar, such as "Ottoline added".
 *
 * Every notice gets its own [id], so the same message twice in a row ("Couldn't save that
 * change", twice) is two notices, and each is shown. Compare [message] (and [argument]) in
 * tests, not the whole notice.
 *
 * @property argument fills the `%1$s` in [message], if it has one.
 * @property action a button on the snackbar, such as "Undo", or `null` for none.
 * @property target what [action] acts on, such as a player's id.
 */
data class Notice(
    @param:StringRes val message: Int,
    val argument: String? = null,
    @param:StringRes val action: Int? = null,
    val target: String? = null,
    val id: Long = nextNoticeId.getAndIncrement(),
)

/**
 * Shows [notice] in [host], then reports it shown with [onShown] and its id. If the
 * notice has an action and it's tapped, [onAction] is called first.
 *
 * **Shown counts as shown, however it ends.** [onShown] runs in a `finally`, so it runs
 * when the snackbar times out, when it's swiped away, and also when this effect is
 * cancelled: the organiser switches tab mid-message, or a newer notice replaces it. Without
 * that, the tab's ViewModel (which outlives the trip to another tab) would still hold the
 * notice, and it would pop up again on return.
 *
 * **Except on rotation.** Rotating disposes this effect too, but the same screen comes
 * straight back, so the notice is kept and shown again from the start: otherwise "Ottoline
 * deactivated · Undo" would lose its Undo on a turn of the phone.
 *
 * The ViewModel must clear only the notice with that id (`if (it.notice?.id == id)`), so a
 * newer notice that arrived meanwhile isn't wiped by the old one's `finally`.
 *
 * A notice with an action stays up longer ([SnackbarDuration.Long]), so there's time to
 * reach for "Undo".
 */
@Composable
fun NoticeEffect(
    notice: Notice?,
    host: SnackbarHostState,
    onShown: (id: Long) -> Unit,
    onAction: (Notice) -> Unit = {},
) {
    val text = notice?.let { if (it.argument != null) stringResource(it.message, it.argument) else stringResource(it.message) }
    val actionLabel = notice?.action?.let { stringResource(it) }
    val activity = LocalActivity.current
    LaunchedEffect(notice) {
        if (notice == null || text == null) return@LaunchedEffect
        var finished = false
        try {
            val result = host.showSnackbar(
                message = text,
                actionLabel = actionLabel,
                duration = if (actionLabel != null) SnackbarDuration.Long else SnackbarDuration.Short,
            )
            finished = true // shown in full, swiped away or acted on: done, whatever happens next
            if (result == SnackbarResult.ActionPerformed) onAction(notice)
        } finally {
            if (finished || activity?.isChangingConfigurations != true) onShown(notice.id)
        }
    }
}
