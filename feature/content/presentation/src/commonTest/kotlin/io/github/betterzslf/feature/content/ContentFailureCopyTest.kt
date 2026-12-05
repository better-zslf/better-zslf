package io.github.betterzslf.feature.content

import io.github.betterzslf.core.result.ApiError
import io.github.betterzslf.core.text.AppText
import kotlin.test.*

/**
 * The nightly school window is a planned closure, not a defect. Between 23:00 and 06:00 (UTC+8)
 * the backend refuses everything on purpose, so the document page must not report 加载失败 for it.
 */
class ContentFailureCopyTest {
    @Test
    fun aClosedSchoolWindowGetsANeutralHeadlineInsteadOfAFailureOne() {
        val title = contentFailureTitle(ApiError.Maintenance)
        assertEquals(AppText.Common.NOTICE_TITLE, title)
        assertNotEquals(AppText.Common.LOAD_FAILED, title)
        assertTrue(contentFailureIsExpected(ApiError.Maintenance))
    }

    @Test
    fun everyRealFailureKeepsTheFailureHeadlineAndTheWarningTreatment() {
        val failures = listOf(
            ApiError.Network(),
            ApiError.Timeout(),
            ApiError.Http(500),
            ApiError.Http(404),
            ApiError.Decode(),
            ApiError.Authentication(),
            ApiError.Validation(listOf("articleName")),
            ApiError.Storage(),
            ApiError.Business(500, AppText.Common.OPERATION_UNSUCCESSFUL_TRY_AGAIN_LATER),
        )
        for (error in failures) {
            assertEquals(AppText.Common.LOAD_FAILED, contentFailureTitle(error), error.toString())
            assertFalse(contentFailureIsExpected(error), error.toString())
        }
    }

    @Test
    fun theMaintenanceDetailIsTheSharedCacheOnlyCopyWithoutAddingNewText() {
        // The neutral headline pairs with the shared service-hours message; no new copy is authored.
        assertEquals(AppText.Common.SCHOOL_CACHE_ONLY, ApiError.Maintenance.message)
        assertTrue(ApiError.Maintenance.message.contains("23:00"))
        assertTrue(ApiError.Maintenance.message.contains("06:00"))
    }
}
