package io.github.betterzslf.feature.content

import com.fleeksoft.ksoup.Ksoup
import com.fleeksoft.ksoup.nodes.Element
import io.github.betterzslf.core.net.ApiConfig
import kotlin.io.encoding.Base64

/**
 * Daytime image subresources for protocol documents (用户协议 / 隐私政策 / 使用帮助).
 *
 * The renderer stays permanently offline, so nothing here can make a request: this policy only
 * decides which references *may* be fetched by the bounded loader and how their bytes become a
 * `data:` image. It is a content contract, not a heuristic:
 *
 *  * only the school file origin plus its `/userfiles/` path segment, resolved from the same base
 *    the renderer's document uses, with no scheme, authority, query, fragment, percent escape,
 *    backslash or dot segment anywhere;
 *  * only PNG, JPEG, GIF and WebP, sniffed from the leading bytes rather than trusted from a header;
 *  * bounded by image count, per-image bytes and a total byte budget.
 *
 * Anything else is simply left un-rewritten, and an offline renderer drops it. That is the failure
 * mode by design: a refused image costs a blank box, never a request.
 */
internal object DocumentImagePolicy {
    /** `<img>` occurrences examined per document body. */
    const val MAX_IMAGES: Int = 8
    /** Distinct URLs actually fetched per document body; repeats reuse the first data URI. */
    const val MAX_REQUESTS: Int = 4
    const val MAX_IMAGE_BYTES: Int = 1_048_576
    const val MAX_TOTAL_BYTES: Int = 2_097_152
    /** Documents above this are not image-scanned at all; the text still renders. */
    const val MAX_DOCUMENT_CHARS: Int = 262_144
    const val MAX_TOTAL_PIXELS: Long = 8_388_608L
    /** Hard ceiling on the whole pass of image requests. */
    const val MAX_RESOLVE_MILLIS: Long = 12_000L
    /** Per-request ceiling; an image that does not arrive in time is simply left blank. */
    const val REQUEST_TIMEOUT_MILLIS: Long = 8_000L
    private const val MAX_REFERENCE_CHARS = 2_048

    /** Pinned to the reviewed core base so the allowlist cannot drift from the school origin. */
    internal val filesBaseUrl: String = ApiConfig().filesBaseUrl.trimEnd('/') + "/"
    private val siteBaseUrl: String = run {
        val pathStart = filesBaseUrl.indexOf('/', startIndex = filesBaseUrl.indexOf("://") + 3)
        if (pathStart < 0) filesBaseUrl else filesBaseUrl.substring(0, pathStart + 1)
    }

    /** Parse body elements without interpreting text, comments, script or style as image tags. */
    fun body(html: String): Element? {
        if (html.isBlank() || html.length > MAX_DOCUMENT_CHARS) return null
        return runCatching { Ksoup.parse(html, siteBaseUrl).also { it.outputSettings().prettyPrint(false) }.body() }.getOrNull()
    }

    fun sources(body: Element): List<Element> = body.select("img[src]").asSequence()
        // The viewer never loads inert/template content. Do not issue speculative requests for it.
        .filter { img -> img.parents().none { it.tagName() in INERT_CONTEXTS } }
        .take(MAX_IMAGES).toList()

    private val INERT_CONTEXTS = setOf("template", "noscript", "svg", "math", "object", "iframe")

    /**
     * The absolute request URL for [reference], or null when the reference is outside the school
     * file contract. Root-relative and page-relative forms resolve against the renderer's base.
     */
    fun requestUrl(reference: String): String? {
        if (reference.isEmpty() || reference.length > MAX_REFERENCE_CHARS) return null
        if (reference.any { it <= ' ' || it.code == 127 }) return null
        val absolute = when {
            reference.startsWith(filesBaseUrl) -> reference
            reference.startsWith("//") || reference.contains(':') -> return null
            reference.startsWith("/") -> siteBaseUrl + reference.drop(1)
            else -> siteBaseUrl + reference
        }
        return absolute.takeIf(::allows)
    }

    /** Exact origin and path shape; the remainder never carries markup, a query, escape or dot segment. */
    internal fun allows(url: String): Boolean {
        if (!filesBaseUrl.startsWith("https://") || !url.startsWith(filesBaseUrl)) return false
        val path = url.removePrefix(filesBaseUrl)
        if (path.isEmpty() || path.length > MAX_REFERENCE_CHARS) return false
        // Exclude server-side path parameters, escapes and markup as well as query/fragment syntax.
        if (path.any { !it.isLetterOrDigit() && it !in "/_.-" }) return false
        val segments = path.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return false
        return !segments.first().equals("userfiles", ignoreCase = true)
    }

    /** The raster header determines type and dimensions; a server-declared type is not evidence. */
    fun inlineRaster(bytes: ByteArray): InlineRaster? {
        if (bytes.isEmpty() || bytes.size > MAX_IMAGE_BYTES) return null
        val raster = DocumentRaster.inspect(bytes) ?: return null
        return InlineRaster("data:${raster.mime};base64," + Base64.Default.encode(bytes), bytes.size, raster.pixels)
    }

    class InlineRaster(val uri: String, val bytes: Int, val pixels: Long)
}
