package io.github.valnrys.teambayes.data

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen

/** The first wait before watching storage again after a failure. */
internal const val FIRST_RETRY_DELAY_MS = 1_000L

/** The longest wait between tries, so a screen never gives up but never spins either. */
internal const val MAX_RETRY_DELAY_MS = 30_000L

/**
 * How long to wait before the next try, after [failedTries] failures in a row (0 for the
 * first): [FIRST_RETRY_DELAY_MS], doubling each time, at most [MAX_RETRY_DELAY_MS].
 */
internal fun retryDelayMs(failedTries: Long): Long =
    (FIRST_RETRY_DELAY_MS shl failedTries.coerceAtMost(5).toInt()).coerceAtMost(MAX_RETRY_DELAY_MS)

/**
 * Keeps watching this flow after a failure instead of stopping for good.
 *
 * A screen's ViewModel watches storage for as long as the app runs. Without this, one
 * failed read (or one bad emission) ends the collection, and the screen stays on its
 * error or its old data until the app is restarted. With it, [onFailure] is told the
 * cause and how many tries have failed in a row (0 the first time, so a screen can show
 * "Couldn't load…" once rather than on every try). Then the flow is collected again
 * after a pause that doubles each time, from [FIRST_RETRY_DELAY_MS] up to
 * [MAX_RETRY_DELAY_MS]. A good value resets the count, so the next failure starts afresh.
 *
 * Only failures upstream are retried: an exception thrown by the collector itself still
 * ends the collection, as Flow's rules require. Cancellation is never retried: the screen
 * has gone.
 */
fun <T> Flow<T>.keepWatching(onFailure: (cause: Throwable, failedTries: Long) -> Unit): Flow<T> = flow {
    var failedTries = 0L
    emitAll(
        onEach { failedTries = 0 }.retryWhen { cause, _ ->
            if (cause is CancellationException) return@retryWhen false
            onFailure(cause, failedTries)
            delay(retryDelayMs(failedTries))
            failedTries++
            true
        },
    )
}
