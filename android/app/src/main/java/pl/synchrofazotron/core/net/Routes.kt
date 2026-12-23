package pl.synchrofazotron.core.net

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Where a device answers; [hello] is null on a panel older than 0.72. */
class Found(val address: String, val hello: Hello?)

private const val PATIENCE = 700L

/**
 * The best of the [addresses] at which the device [id] answers now, or null. They
 * are asked all at once; an earlier one is preferred, but not waited for long:
 * away from home the local address may take seconds to fail.
 *
 * The id is what counts: 192.168.0.63 in another house is another device. With no
 * [id] (saved before devices had one) whoever answers is believed.
 */
suspend fun findDevice(addresses: List<String>, id: String): Found? = coroutineScope {
    val someone = CompletableDeferred<Unit>()
    val asked = addresses.map { a ->
        async(Dispatchers.IO) { ask(a, id).also { if (it != null) someone.complete(Unit) } }
    }
    launch { asked.awaitAll(); someone.complete(Unit) }
    someone.await()
    val best = withTimeoutOrNull(PATIENCE) { asked.firstNotNullOfOrNull { it.await() } }
        ?: asked.firstNotNullOfOrNull { if (it.isCompleted) it.await() else null }
    coroutineContext.cancelChildren()
    best
}

private suspend fun ask(address: String, id: String): Found? {
    val c = PanelClient(address)
    return try {
        val h = c.hello()
        when {
            h != null -> Found(address, h).takeIf { id.isEmpty() || h.id == id }
            id.isEmpty() && c.health() -> Found(address, null)
            else -> null
        }
    } finally {
        c.close()
    }
}
