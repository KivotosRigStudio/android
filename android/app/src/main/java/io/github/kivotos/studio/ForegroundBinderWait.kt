package io.github.kivotos.studio

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** The notification is a hint, not a grant or a lease. Subscription never
 * outlives the caller's one foreground check, including cancellation. */
internal suspend fun waitForForegroundBinder(
    ping:()->Boolean,
    listen:(()->Unit)->(()->Unit),
    graceMillis:Long=1_500L,
):Boolean {
    currentCoroutineContext().ensureActive()
    if(ping())return true
    val arrived=CompletableDeferred<Unit>()
    val remove=listen {arrived.complete(Unit)}
    try {
        // Avoid losing the event between the first probe and listener insertion.
        if(!ping())withTimeoutOrNull(graceMillis){arrived.await()}
        currentCoroutineContext().ensureActive()
        return ping()
    } finally {
        arrived.cancel() // A callback already queued by Android becomes harmless.
        remove()
    }
}
