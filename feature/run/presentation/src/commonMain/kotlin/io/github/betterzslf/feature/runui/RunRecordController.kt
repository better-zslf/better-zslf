package io.github.betterzslf.feature.runui

import io.github.betterzslf.core.text.AppText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class RunRecordListState(
    val items: List<RunRecordItem> = emptyList(),
    val loading: Boolean = false,
    val end: Boolean = false,
    val error: String? = null,
    val moreError: String? = null,
    val warnings: List<String> = emptyList(),
)

/**
 * One immutable owner/schedule binding, with at most one page fetched per explicit action.
 * The source owns repository/session binding; this controller never invents an "all" schedule.
 * Offsets count raw transport rows, not displayed or unique records. A failed/cancelled refresh
 * retains the previous data and offset, but the next explicit action must retry offset zero.
 * Only the decoder's real server trid remains a query id; anonymous keys are private list keys.
 */
class RunRecordController(
    private val source: RunRecordPageSource,
    private val ownerId: String,
    private val errandScheduleId: String,
    private val pageSize: Int = 10,
) {
    init { require(pageSize > 0) { AppText.Common.PAGE_SIZE_MUST_BE_POSITIVE } }

    private data class PageState(
        val offset: Int = 0,
        val refreshPending: Boolean = true,
        val end: Boolean = false,
        val rows: Map<String, RunRecordItem> = emptyMap(),
        val warnings: List<String> = emptyList(),
        val problem: String? = null,
        val refreshProblem: Boolean = false,
    )

    private val mutable = MutableStateFlow(RunRecordListState())
    val state: StateFlow<RunRecordListState> = mutable.asStateFlow()
    private val control = Mutex()
    private var page = PageState()

    suspend fun refresh() { begin(refresh = true)?.let { execute(it) } }
    suspend fun more() { begin(refresh = false)?.let { execute(it) } }

    private suspend fun begin(refresh: Boolean): PageState? = control.withLock {
        currentCoroutineContext().ensureActive()
        // Hold this single-flight slot until this request finishes. No request can supersede it.
        if (mutable.value.loading) return@withLock null
        if (refresh) page = page.copy(refreshPending = true)
        if (ownerId.isBlank() || errandScheduleId.isBlank()) {
            mutable.value = mutable.value.copy(
                loading = false,
                end = false,
                error = if (ownerId.isBlank()) AppText.Auth.USER_ID_MISSING_LOG_IN_AND_REFRESH else AppText.Run.REAL_SCHEDULE_ID_MISSING_SELECT_AND_REFRESH,
                moreError = null,
            )
            return@withLock null
        }
        if (!page.refreshPending && page.end) return@withLock null
        mutable.value = mutable.value.copy(loading = true, end = false)
        page
    }

    private suspend fun execute(before: PageState) {
        val offset = if (before.refreshPending) 0 else before.offset
        try {
            val updated = try {
                currentCoroutineContext().ensureActive()
                val result = source.load(ownerId, errandScheduleId, offset, pageSize)
                // A source may catch cancellation itself; such a response must not replace data.
                currentCoroutineContext().ensureActive()
                when (result) {
                    is RunReadOutcome.Failure -> failed(before, runReadFailureText(result.issue))
                    is RunReadOutcome.Success -> consume(before, offset, result.data)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Never publish exception messages, URLs, raw responses or credentials.
                failed(before, AppText.Run.RUN_RECORD_LOAD_FAILED_RETRY)
            }
            currentCoroutineContext().ensureActive()
            control.withLock {
                currentCoroutineContext().ensureActive()
                page = updated
                publish()
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                control.withLock {
                    mutable.value = mutable.value.copy(loading = false)
                }
            }
            throw cancelled
        }
    }

    private fun failed(before: PageState, problem: String, warnings: List<String> = emptyList()): PageState =
        before.copy(
            problem = problem.ifBlank { AppText.Run.RUN_RECORD_LOAD_FAILED_RETRY },
            refreshProblem = before.refreshPending,
            warnings = (before.warnings + warnings).distinct(),
        )

    private fun consume(before: PageState, offset: Int, rows: RunRows<RunRecordItem>): PageState {
        if (!rows.recognized) return failed(before, AppText.Run.UNRECOGNIZED_RECORD_RESPONSE_RETRY, rows.warnings)
        val base = if (before.refreshPending) PageState(refreshPending = false) else before
        val noProgress = rows.rawSize > 0 && rows.items.none { it.identityKey !in base.rows }
        val warnings = (base.warnings + rows.warnings).toMutableList()
        if (noProgress) warnings += AppText.Run.RECORD_PAGE_NO_PROGRESS
        val next = offset.toLong() + rows.rawSize.toLong()
        if (next > Int.MAX_VALUE) warnings += AppText.Run.PAGINATION_OFFSET_INTEGER_RANGE_EXCEEDED_STOPPED
        val merged = base.rows.toMutableMap()
        // Latest duplicate contents win, but existing positions and real trid are preserved.
        rows.items.forEach { merged[it.identityKey] = it }
        return PageState(
            offset = next.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            refreshPending = false,
            end = rows.rawSize < pageSize || noProgress || next > Int.MAX_VALUE,
            rows = merged,
            warnings = warnings.distinct(),
        )
    }

    private fun publish() {
        mutable.value = RunRecordListState(
            items = page.rows.values.toList(),
            loading = false,
            end = !page.refreshPending && page.end,
            error = page.problem?.takeIf { page.refreshProblem },
            moreError = page.problem?.takeUnless { page.refreshProblem },
            warnings = page.warnings,
        )
    }
}
