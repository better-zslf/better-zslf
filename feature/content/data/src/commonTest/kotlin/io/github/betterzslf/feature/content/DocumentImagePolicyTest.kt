package io.github.betterzslf.feature.content

import kotlin.io.encoding.Base64
import kotlin.test.*

/**
 * Pinned instants (UTC+08:00 is fixed, so these are independent of the device zone) are not needed
 * here: this suite is pure policy and never asks the clock. The service-window behaviour lives with
 * the loader that owns the transport.
 */
class DocumentImagePolicyTest {
    @Test
    fun theAllowlistIsTheExactSchoolFileContractAndNothingElse() {
        for (url in listOf(
            DocumentImagePolicy.filesBaseUrl + "image/a.png",
            DocumentImagePolicy.filesBaseUrl + "notice/2026/11/a.jpg",
            DocumentImagePolicy.filesBaseUrl + "a.webp",
        )) assertTrue(DocumentImagePolicy.allows(url), url)
        for (url in listOf(
            // Other origins and any other path on the school host are refused.
            "https://evil.invalid/userfiles/image/a.png",
            "https://zslf.zsc.edu.cn/other/image/a.png",
            "https://zslf.zsc.edu.cn/userfilesx/a.png",
            // Cleartext, schemes, credentials, ports and sibling paths never resolve.
            "http://zslf.zsc.edu.cn/userfiles/a.png",
            "//zslf.zsc.edu.cn/userfiles/a.png",
            "javascript:alert(1)",
            "data:image/png;base64,AAAA",
            "file:///etc/passwd",
            "https://user:pass@zslf.zsc.edu.cn/userfiles/a.png",
            "https://zslf.zsc.edu.cn:8443/userfiles/a.png",
            // Escapes, dot segments and a doubled prefix.
            DocumentImagePolicy.filesBaseUrl + "a.png?x=1",
            DocumentImagePolicy.filesBaseUrl + "a.png#f",
            DocumentImagePolicy.filesBaseUrl + "a%2e%2epng",
            DocumentImagePolicy.filesBaseUrl + "../a.png",
            DocumentImagePolicy.filesBaseUrl + "a\\b.png",
            DocumentImagePolicy.filesBaseUrl + "userfiles/a.png",
            DocumentImagePolicy.filesBaseUrl + "a b.png",
            // Markup delimiters never survive into a request path.
            DocumentImagePolicy.filesBaseUrl + "a.png>evil",
            DocumentImagePolicy.filesBaseUrl + "a<b.png",
            DocumentImagePolicy.filesBaseUrl,
            "",
        )) assertFalse(DocumentImagePolicy.allows(url), url)
    }

    @Test
    fun relativeReferencesResolveAgainstTheRenderersOwnBase() {
        assertEquals(DocumentImagePolicy.filesBaseUrl + "image/a.png", DocumentImagePolicy.requestUrl("https://zslf.zsc.edu.cn/userfiles/image/a.png"))
        assertEquals("https://zslf.zsc.edu.cn/userfiles/image/a.png", DocumentImagePolicy.requestUrl("/userfiles/image/a.png"))
        // A page-relative path resolves to the site root, which is not the file contract.
        assertNull(DocumentImagePolicy.requestUrl("image/a.png"))
        assertNull(DocumentImagePolicy.requestUrl("/other/a.png"))
        assertNull(DocumentImagePolicy.requestUrl("//evil.invalid/userfiles/a.png"))
        assertNull(DocumentImagePolicy.requestUrl("HTTP://zslf.zsc.edu.cn/userfiles/a.png"))
        assertNull(DocumentImagePolicy.requestUrl("/userfiles/" + "a/".repeat(1_100) + "a.png"))
    }

    @Test
    fun findsOnlyActualBodyImagesAndDoesNotTreatInertMarkupAsImageRequests() {
        val html = """
            <!-- <img src="/userfiles/comment.png"> -->
            <script>let fake = '<img src="/userfiles/script.png">';</script>
            <div title='<img src="/userfiles/attribute.png">'>&lt;img src="/userfiles/text.png"&gt;</div>
            <textarea><img src="/userfiles/textarea.png"></textarea>
            <template><img src="/userfiles/template.png"></template>
            <p><img alt="a" SRC="https://zslf.zsc.edu.cn/userfiles/a.png" /></p>
            <img data-src="https://ignored.invalid/x.png">
            <img src='https://zslf.zsc.edu.cn/userfiles/b.png'>
            <img src=https://zslf.zsc.edu.cn/userfiles/c.png>
            <img alt="no source">
            <IMG SRC="https://zslf.zsc.edu.cn/userfiles/d.png">
        """.trimIndent()
        val sources = DocumentImagePolicy.sources(assertNotNull(DocumentImagePolicy.body(html)))
        assertEquals(4, sources.size)
        assertEquals(
            listOf(
                "https://zslf.zsc.edu.cn/userfiles/a.png",
                "https://zslf.zsc.edu.cn/userfiles/b.png",
                "https://zslf.zsc.edu.cn/userfiles/c.png",
                "https://zslf.zsc.edu.cn/userfiles/d.png",
            ),
            sources.map { it.attr("src") },
        )
    }

    @Test
    fun theScanIsBoundedByCountAndByDocumentSize() {
        val repeated = "<img src=\"https://zslf.zsc.edu.cn/userfiles/a.png\">".repeat(DocumentImagePolicy.MAX_IMAGES + 4)
        assertEquals(DocumentImagePolicy.MAX_IMAGES, DocumentImagePolicy.sources(assertNotNull(DocumentImagePolicy.body(repeated))).size)
        val oversized = "<p>fixture</p>" + " ".repeat(DocumentImagePolicy.MAX_DOCUMENT_CHARS)
        assertNull(DocumentImagePolicy.body(oversized))
        assertNull(DocumentImagePolicy.body(""))
    }

    @Test
    fun anImageIsOnlyASniffedSupportedRasterNeverSvgOrAHandlerSuppliedType() {
        val jpeg = intArrayOf(0xff, 0xd8, 0xff, 0xc0, 0, 11, 8, 0, 1, 0, 1, 1, 1, 0x11, 0).map(Int::toByte).toByteArray()
        val gif = "GIF89a\u0001\u0000\u0001\u0000\u0000\u0000\u0000".encodeToByteArray()
        val webp = "RIFF\u0012\u0000\u0000\u0000WEBPVP8L\u0005\u0000\u0000\u0000/\u0000\u0000\u0000\u0000\u0000".encodeToByteArray()
        for ((mime, bytes) in listOf("image/png" to png(), "image/jpeg" to jpeg, "image/gif" to gif, "image/webp" to webp)) {
            val raster = assertNotNull(DocumentImagePolicy.inlineRaster(bytes), mime)
            assertTrue(raster.uri.startsWith("data:$mime;base64,"))
            assertEquals(1L, raster.pixels)
        }
        for (bytes in listOf(
            "<svg xmlns=\"http://www.w3.org/2000/svg\"><script/></svg>".encodeToByteArray(),
            "<!doctype html>".encodeToByteArray(),
            ByteArray(0),
            "GIF8".encodeToByteArray(),
            "RIFF\u0000\u0000\u0000\u0000WAVE".encodeToByteArray(),
            png(width = 0),
            png(width = 50_000, height = 50_000),
            png(width = 4096, height = 4096),
            png().copyOf(8),
            jpeg.copyOf(5),
            gif.copyOf(6),
            webp.copyOf(12),
        )) assertNull(DocumentImagePolicy.inlineRaster(bytes))
    }

    @Test
    fun theEncodedUriRoundTripsTheExactBytes() {
        val bytes = png(96)
        val uri = assertNotNull(DocumentImagePolicy.inlineRaster(bytes)).uri
        val encoded = uri.substringAfter(";base64,")
        assertContentEquals(bytes, Base64.Default.decode(encoded))
    }

    @Test
    fun thePerImageBoundsAreEnforcedBeforeAndAfterEncoding() {
        assertNotNull(DocumentImagePolicy.inlineRaster(png(DocumentImagePolicy.MAX_IMAGE_BYTES)))
        assertNull(DocumentImagePolicy.inlineRaster(png(DocumentImagePolicy.MAX_IMAGE_BYTES + 1)))
    }

    @Test
    fun theDocumentedCapsAreTheOnesTheLoaderApplies() {
        // Pinned so a later budget tweak has to be a deliberate, reviewed edit.
        assertEquals(8, DocumentImagePolicy.MAX_IMAGES)
        assertEquals(4, DocumentImagePolicy.MAX_REQUESTS)
        assertEquals(1_048_576, DocumentImagePolicy.MAX_IMAGE_BYTES)
        assertEquals(2_097_152, DocumentImagePolicy.MAX_TOTAL_BYTES)
        assertEquals(12_000L, DocumentImagePolicy.MAX_RESOLVE_MILLIS)
        assertEquals(8_000L, DocumentImagePolicy.REQUEST_TIMEOUT_MILLIS)
        assertEquals("https://zslf.zsc.edu.cn/userfiles/", DocumentImagePolicy.filesBaseUrl)
    }
}
