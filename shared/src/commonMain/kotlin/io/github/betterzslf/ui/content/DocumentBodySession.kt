package io.github.betterzslf.ui.content

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Per-document image resolve state for one [io.github.betterzslf.platform.HtmlPanel] mount.
 *
 * The renderer is offline and always renders [html]; this only decides whether the body can be
 * swapped for an image-resolved copy first. Every pass carries a ticket, so a cancelled or
 * superseded resolve can never publish into a later document — the classic failure of a CSP
 * toggle, where an already-open document keeps whatever policy it started with.
 *
 * Nothing here retains HTML beyond the resolved body, and no URL, token or cookie is kept at all.
 */
internal class DocumentBodySession(body: String = "") {
    /** The raw server body, rendered immediately so a refused image never costs the text. */
    private var raw: String = body

    /** What the renderer shows; widened to a resolved copy only while its pass is current. */
    var html by mutableStateOf(body)
        private set

    var resolving by mutableStateOf(false)
        private set

    private var ticket = 0L
    private var job: Job? = null

    /** Adopts a new document body and abandons any pass started for the previous one. */
    fun show(body: String) {
        if (body == raw && html.isNotEmpty()) return
        cancel()
        raw = body
        html = body
    }

    /**
     * Starts one resolve pass for the adopted body. Returns false when there is no body to resolve,
     * so a recomposition cannot duplicate requests; any pass already running is cancelled first.
     */
    fun resolve(scope: CoroutineScope, resolve: suspend (String) -> String): Boolean {
        val source = raw
        if (source.isBlank()) return false
        cancel()
        val starting = ticket
        resolving = true
        job = scope.launch {
            val resolved = try {
                resolve(source)
            } catch (cancelled: CancellationException) {
                // Abandoned by cancel()/show(): nothing may be published, and the flag is not reset
                // here because a newer pass may already own it.
                throw cancelled
            } catch (_: Exception) {
                source
            }
            publish(starting, source, resolved)
        }
        return true
    }

    private fun publish(started: Long, source: String, resolved: String) {
        if (started != ticket) return
        resolving = false
        job = null
        // Only a pass that began and ended on the same body may replace it.
        if (source == raw && resolved != source) html = resolved
    }

    fun cancel() {
        ticket++
        job?.cancel()
        job = null
        resolving = false
    }
}
