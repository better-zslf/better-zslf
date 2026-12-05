package io.github.betterzslf.feature.content

import io.github.betterzslf.core.servicehours.SchoolServiceHours
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.api.SendingRequest
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Clock
import kotlin.time.TimeSource

private class DocumentImageMaintenanceException : Exception()

/** Outcome of one image request: bytes, a local miss, or a school window that closed mid-pass. */
private sealed interface DocumentImageFetch {
    data class Bytes(val bytes: ByteArray) : DocumentImageFetch
    data object Unavailable : DocumentImageFetch
    data object WindowClosed : DocumentImageFetch
}

/**
 * Resolves the images a protocol document embeds into bounded `data:` URIs, and nothing else.
 *
 * The renderer stays permanently offline (`blockNetworkLoads` on Android, `img-src data:` CSP on
 * iOS), so this is the only place a document image can be fetched at all. That makes the school
 * service window enforceable before every single send instead of once per screen:
 *
 *  * a page-owned PUBLIC client derived from [owner]'s engine only — no Auth, Cookies,
 *    DefaultRequest, Logging or retry plugin is inherited, so no token or cookie can leave;
 *  * `followRedirects = false`: a hop is never followed, so a redirect cannot sample a URL that
 *    the allowlist never approved;
 *  * [SchoolServiceHours] is asked before the pass, before each image and again immediately before
 *    the request is written, because an already-open document can cross 23:00/06:00;
 *  * count, per-image byte, total byte and time budgets are hard limits checked while streaming,
 *    and every failure just leaves that one image blank.
 *
 * Resolution is cancellable and retains no HTML, URL or exception text: [toString] is redacted.
 */
class DocumentImageLoader internal constructor(
    private val owner: HttpClient,
    private val nowMillis: () -> Long,
) {
    constructor(owner: HttpClient) : this(owner, { Clock.System.now().toEpochMilliseconds() })
    private val closed = MutableStateFlow(false)
    private val client = HttpClient(owner.engine) {
        expectSuccess = false
        followRedirects = false
        install(createClientPlugin("DocumentImageServiceHours") {
            on(SendingRequest) { _, _ ->
                if (SchoolServiceHours.isCacheOnly(nowMillis())) throw DocumentImageMaintenanceException()
            }
        })
        install(HttpTimeout) {
            requestTimeoutMillis = DocumentImagePolicy.REQUEST_TIMEOUT_MILLIS
            connectTimeoutMillis = 4_000
            socketTimeoutMillis = DocumentImagePolicy.REQUEST_TIMEOUT_MILLIS
        }
    }

    /** Replace approved image sources with data URIs without giving the renderer network access. */
    suspend fun resolve(html: String): String {
        val startedAt = nowMillis()
        val timer = TimeSource.Monotonic.markNow()
        if (closed.value || SchoolServiceHours.isCacheOnly(startedAt)) return html
        val body = DocumentImagePolicy.body(html) ?: return html
        val sources = DocumentImagePolicy.sources(body)
        if (sources.isEmpty()) return html
        val resolved = HashMap<String, DocumentImagePolicy.InlineRaster?>()
        var changed = false
        var receivedBytes = 0
        var embeddedBytes = 0
        var embeddedPixels = 0L
        for (image in sources) {
            currentCoroutineContext().ensureActive()
            if (closed.value) return html
            val now = nowMillis()
            val wallElapsed = now - startedAt
            val remainingMillis = DocumentImagePolicy.MAX_RESOLVE_MILLIS - maxOf(wallElapsed, timer.elapsedNow().inWholeMilliseconds)
            if (wallElapsed < 0 || remainingMillis <= 0 || SchoolServiceHours.isCacheOnly(now)) break
            val url = DocumentImagePolicy.requestUrl(image.attr("src")) ?: continue
            if (!resolved.containsKey(url)) {
                if (resolved.size >= DocumentImagePolicy.MAX_REQUESTS || receivedBytes >= DocumentImagePolicy.MAX_TOTAL_BYTES) continue
                val limit = minOf(DocumentImagePolicy.MAX_IMAGE_BYTES, DocumentImagePolicy.MAX_TOTAL_BYTES - receivedBytes)
                val fetched = withTimeoutOrNull(remainingMillis) { fetch(url, limit) } ?: break
                when (fetched) {
                    DocumentImageFetch.WindowClosed -> break
                    DocumentImageFetch.Unavailable -> resolved[url] = null
                    is DocumentImageFetch.Bytes -> {
                        receivedBytes += fetched.bytes.size
                        resolved[url] = DocumentImagePolicy.inlineRaster(fetched.bytes)
                    }
                }
            }
            val raster = resolved[url] ?: continue
            if (embeddedBytes + raster.bytes > DocumentImagePolicy.MAX_TOTAL_BYTES ||
                embeddedPixels + raster.pixels > DocumentImagePolicy.MAX_TOTAL_PIXELS) continue
            image.attr("src", raster.uri)
            image.removeAttr("srcset") // Keep the bounded data source as the only candidate for this image.
            embeddedBytes += raster.bytes
            embeddedPixels += raster.pixels
            changed = true
        }
        currentCoroutineContext().ensureActive()
        return if (changed && !closed.value) body.html() else html
    }

    private suspend fun fetch(url: String, limit: Int): DocumentImageFetch {
        // Last check before the request is handed to the engine. The SendingRequest plugin repeats
        // it inside the pipeline, so neither a slow scheduler nor a builder shift can slip through.
        if (SchoolServiceHours.isCacheOnly(nowMillis())) return DocumentImageFetch.WindowClosed
        return try {
            client.prepareGet(url) {
                header(HttpHeaders.Accept, "image/png, image/jpeg, image/gif, image/webp")
                // No compression: the byte budget is a limit on decoded image data, not on a stream.
                header(HttpHeaders.AcceptEncoding, "identity")
            }.execute { response -> read(response, limit) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: DocumentImageMaintenanceException) {
            DocumentImageFetch.WindowClosed
        } catch (_: Exception) {
            // Never retain the message: a Ktor exception can carry the request URL.
            DocumentImageFetch.Unavailable
        }
    }

    private suspend fun read(response: HttpResponse, limit: Int): DocumentImageFetch {
        val channel = response.bodyAsChannel()
        val declared = response.headers[HttpHeaders.ContentLength]
        val declaredLengthValid = declared == null || declared.toLongOrNull()?.let { it in 1L..limit.toLong() } == true
        if (response.status.value != 200 || !declaredLengthValid) {
            channel.cancel(null)
            return DocumentImageFetch.Unavailable
        }
        val buffer = ByteArray(limit + 1)
        try {
            var used = 0
            while (used <= limit) {
                val count = channel.readAvailable(buffer, used, buffer.size - used)
                if (count < 0) break
                used += count
                if (used > limit) {
                    channel.cancel(null)
                    return DocumentImageFetch.Unavailable
                }
            }
            return DocumentImageFetch.Bytes(buffer.copyOf(used))
        } finally {
            buffer.fill(0)
        }
    }

    /** Releases only this page's derived client and the page-owned engine it was built from. */
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { client.coroutineContext.cancel() }
        runCatching { client.close() }
        runCatching { owner.coroutineContext.cancel() }
        runCatching { owner.close() }
    }

    override fun toString(): String = "DocumentImageLoader(redacted)"
}
