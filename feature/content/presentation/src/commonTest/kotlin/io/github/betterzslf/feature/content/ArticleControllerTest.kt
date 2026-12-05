package io.github.betterzslf.feature.content

import io.github.betterzslf.core.result.ApiResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

private fun documentData() = buildJsonObject { put("articleDetails", buildJsonObject {
    put("id", "document"); put("title", "Fixture"); put("content", "<p>fixture</p>"); put("hits", 7)
}) }

/** Protocol documents are the only remaining content route: no likes, hit counters or list state. */
class ArticleControllerTest {
    @Test
    fun documentLoadPopulatesDetailWithoutTouchingLikeOrHitEndpoints() = runTest {
        var reads = 0
        val controller = ArticleController(object : ContentSource {
            override suspend fun document(name: String): ApiResult<JsonElement> { reads++; return ApiResult.Success(documentData()) }
        }, "用户协议")
        controller.load()
        assertEquals(1, reads)
        assertEquals("Fixture", controller.state.value.detail?.title)
        assertEquals("<p>fixture</p>", controller.state.value.detail?.html)
        assertFalse(controller.state.value.loading)
        assertNull(controller.state.value.error)
        assertNull(controller.state.value.liked)
        assertNull(controller.state.value.hits)
    }

    @Test
    fun documentLoadFailureIsReportedAndLeavesNoDetail() = runTest {
        val controller = ArticleController(object : ContentSource {
            override suspend fun document(name: String) = ApiResult.Failure(io.github.betterzslf.core.result.ApiError.Network())
        }, "隐私政策")
        controller.load()
        assertNull(controller.state.value.detail)
        assertIs<io.github.betterzslf.core.result.ApiError.Network>(controller.state.value.error)
        assertFalse(controller.state.value.loading)
    }

    @Test
    fun malformedDocumentStructureIsADecodeError() = runTest {
        val controller = ArticleController(object : ContentSource {
            override suspend fun document(name: String): ApiResult<JsonElement> = ApiResult.Success(JsonObject(emptyMap()))
        }, "使用帮助")
        controller.load()
        assertNull(controller.state.value.detail)
        assertIs<io.github.betterzslf.core.result.ApiError.Decode>(controller.state.value.error)
    }

    @Test
    fun onlyACompletedReadAdvancesTheRevisionSoARefreshCanRetryTheBody() = runTest {
        // The page keys its image pass on (html, revision): identical HTML from a second read must
        // still start a fresh pass, because the first one may have been refused by the school window.
        var reads = 0
        var failing = false
        val controller = ArticleController(object : ContentSource {
            override suspend fun document(name: String): ApiResult<JsonElement> {
                reads++
                return if (failing) ApiResult.Failure(io.github.betterzslf.core.result.ApiError.Maintenance)
                else ApiResult.Success(documentData())
            }
        }, "用户协议")
        assertEquals(0, controller.state.value.revision)
        controller.load()
        assertEquals(1, controller.state.value.revision)
        // A second identical read still advances it: same bytes, new response.
        controller.load()
        assertEquals(2, controller.state.value.revision)
        assertEquals("<p>fixture</p>", controller.state.value.detail?.html)
        // A refused read does not: the retained body keeps the revision it was resolved under.
        failing = true
        controller.load()
        assertIs<io.github.betterzslf.core.result.ApiError.Maintenance>(controller.state.value.error)
        assertEquals(2, controller.state.value.revision)
        assertEquals(3, reads)
    }
}
