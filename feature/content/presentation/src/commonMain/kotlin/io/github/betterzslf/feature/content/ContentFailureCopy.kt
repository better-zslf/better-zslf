package io.github.betterzslf.feature.content

import io.github.betterzslf.core.result.ApiError
import io.github.betterzslf.core.text.AppText

/**
 * Headline for a failed protocol-document read.
 *
 * The nightly school window is not a defect: between 23:00 and 06:00 (UTC+8) the backend refuses
 * every request on purpose, so the page must not claim 加载失败 for it. A closed window and any
 * other known local refusal get the neutral notice headline; only real transport and decode
 * failures keep the failure headline. The detail line stays the error's own message.
 */
fun contentFailureTitle(error: ApiError): String = when (error) {
    ApiError.Maintenance -> AppText.Common.NOTICE_TITLE
    else -> AppText.Common.LOAD_FAILED
}

/**
 * True when the refusal came from the app or the school window rather than from the network, so
 * the banner can be shown as information instead of a warning. Nothing retried on its own.
 */
fun contentFailureIsExpected(error: ApiError): Boolean = when (error) {
    ApiError.Maintenance -> true
    else -> false
}
