package io.github.betterzslf.ui.schedule

import io.github.betterzslf.core.text.AppText
import io.github.betterzslf.feature.schedule.ScheduleCourse
import io.github.betterzslf.feature.schedule.ScheduleSnapshot
import io.github.betterzslf.feature.schedule.SchedulePeriod
import io.github.betterzslf.feature.schedule.validateSchedulePeriods
import io.github.betterzslf.feature.schedule.runtime.ScheduleState
import io.github.betterzslf.ui.AppUiTokens
import kotlinx.serialization.json.*

public enum class ScheduleBody { SIGNED_OUT, STORAGE_UNAVAILABLE, UNBOUND, FIRST_SYNC, NO_CACHE, SCHEDULE }

public fun scheduleBody(state: ScheduleState): ScheduleBody = when {
    state.owner == null -> ScheduleBody.SIGNED_OUT
    state.snapshot != null && state.boundAccount != null -> ScheduleBody.SCHEDULE
    state.storageFailure -> ScheduleBody.STORAGE_UNAVAILABLE
    state.boundAccount == null -> ScheduleBody.UNBOUND
    state.busy || state.reauthenticating -> ScheduleBody.FIRST_SYNC
    else -> ScheduleBody.NO_CACHE
}

/** Passwords live only in this unsaved form. No logs, routes, persistence, or native bridge use it. */
public data class ScheduleBindingDraft(
    val account: String = "",
    val password: String = "",
    val revision: Long = 0,
    val verifiedRevision: Long? = null,
    val verifiedAccount: String? = null,
) {
    fun accountChanged(value: String) = copy(account = value, revision = revision + 1, verifiedRevision = null, verifiedAccount = null)
    fun passwordChanged(value: String) = copy(password = value, revision = revision + 1, verifiedRevision = null, verifiedAccount = null)
    fun invalidate() = copy(verifiedRevision = null, verifiedAccount = null)
    fun acceptVerification(startedRevision: Long, serverAccount: String?): ScheduleBindingDraft =
        if (startedRevision == revision && serverAccount == account.trim())
            copy(verifiedRevision = revision, verifiedAccount = serverAccount) else this
    fun canConfirm(serverAccount: String?, busy: Boolean): Boolean = !busy && account.isNotBlank() && password.isNotEmpty() &&
        verifiedRevision == revision && verifiedAccount == account.trim() && serverAccount == account.trim()
    override fun toString(): String = "ScheduleBindingDraft(redacted)"
}

public fun maskedAcademicAccount(account: String): String = when {
    account.isBlank() -> ""
    account.length <= 4 -> "••••"
    else -> account.take(2) + "••••" + account.takeLast(2)
}

internal data class ScheduleOverlapLabels(val compact: String, val accessibility: String)

internal fun scheduleOverlapLabels(totalCount: Int): ScheduleOverlapLabels? = if (totalCount < 2) null else
    ScheduleOverlapLabels(AppText.Schedule.moreCoursesCompact(totalCount), AppText.Schedule.moreCourses(totalCount))

internal data class ScheduleGridRow(val period: Int, val days: List<List<ScheduleCourse>>)

/** A fixed seven-day/twelve-period projection. Discrete periods never become a filled interval. */
internal fun scheduleGridRows(snapshot: ScheduleSnapshot, week: Int): List<ScheduleGridRow> {
    val courses = snapshot.courses.filter { week in it.weeks }
    return (1..12).map { period ->
        ScheduleGridRow(period, (1..7).map { day -> courses.filter { it.dayOfWeek == day && period in it.periods } })
    }
}

public fun scheduleDayCourses(snapshot: ScheduleSnapshot, week: Int, day: Int): List<ScheduleCourse> =
    snapshot.courses.filter { week in it.weeks && it.dayOfWeek == day }
        .sortedBy { it.periods.minOrNull() ?: Int.MAX_VALUE }

/** Shared card inset for the week board and its day-list fallback. */
internal const val SCHEDULE_BOARD_INSIDE_DP = 10f

/**
 * Width the week board itself gets inside a page of [pageWidthDp].
 *
 * The grid is not drawn edge to edge: the page padding and the board card's inside margin are
 * real width the columns never see. Deciding "does the grid fit" from the page width alone is what
 * made the seven-day board look cramped -- 40dp of the viewport is not available to it, which on a
 * 360dp phone is more than one whole column's worth.
 */
internal fun scheduleBoardWidthDp(pageWidthDp: Float): Float =
    (pageWidthDp - 2 * (AppUiTokens.PagePadding.value + SCHEDULE_BOARD_INSIDE_DP)).coerceAtLeast(0f)

/**
 * Whether the board's columns carry readable text.
 *
 * Two independent reasons to fall back to the day list, and a hard product floor:
 *
 * - [widthDp] below 360dp is the design's own breakpoint, kept so a narrow phone keeps the list
 *   even though the chrome could technically be squeezed further.
 * - A font scale above 1.2 is where the design says the seven-column grid stops being legible.
 * - Otherwise the arithmetic decides: the column's text box must still hold the shortest string
 *   the board prints (a room number such as `H4-612`) at the user's own font scale. This is the
 *   clause that replaces guesswork -- the previous predicate used the page width and ignored the
 *   page padding, the board card's inside margin, the period axis and the block insets, so a
 *   slightly enlarged font at 360dp silently produced columns narrower than one room number.
 */
public fun preferScheduleDayList(widthDp: Float, fontScale: Float): Boolean =
    widthDp < 360f || fontScale > 1.2f ||
        !scheduleBoardColumnsReadable(scheduleBoardWidthDp(widthDp), 7, fontScale)

/** True when [columns] day columns of [boardWidthDp] still give each column readable text. */
internal fun scheduleBoardColumnsReadable(boardWidthDp: Float, columns: Int, fontScale: Float): Boolean {
    val scale = if (fontScale.isFinite() && fontScale > 0f) fontScale else 1f
    val geometry = ScheduleBoardGeometry.forBoard(boardWidthDp, columns)
    return geometry.columnTextWidthDp(boardWidthDp, columns) >=
        ScheduleBoardGeometry.MIN_COLUMN_TEXT_DP * scale
}

internal fun detailCourses(snapshot: ScheduleSnapshot?, selection: ScheduleDetailSelection?): List<ScheduleCourse> {
    if (snapshot == null || selection == null || snapshot.term.id != selection.termId) return emptyList()
    return selection.courseIds.flatMap { id -> snapshot.courses.filter { it.id == id } }
}

internal fun scheduleCanEditPeriods(state: ScheduleState): Boolean = state.owner != null && state.boundAccount != null && !state.busy

public enum class ScheduleEmpty { NONE, TERM, WEEK }

private fun ScheduleCourse.hasUnknownWeeks(): Boolean = weeks.isEmpty() || weeks.any { it !in 0..99 }

public fun scheduleEmpty(snapshot: ScheduleSnapshot, week: Int): ScheduleEmpty = when {
    !snapshot.complete || snapshot.courses.any { it.hasUnknownWeeks() } -> ScheduleEmpty.NONE
    snapshot.courses.isEmpty() -> ScheduleEmpty.TERM
    snapshot.courses.none { week in it.weeks } -> ScheduleEmpty.WEEK
    else -> ScheduleEmpty.NONE
}

public fun scheduleCanConcludeDayEmpty(snapshot: ScheduleSnapshot, week: Int, day: Int): Boolean =
    snapshot.complete && week in 0..99 && day in 1..7 && snapshot.courses.none { course ->
        (course.dayOfWeek == day || course.dayOfWeek !in 1..7) && (week in course.weeks || course.hasUnknownWeeks())
    }

public fun scheduleUnplacedCourses(snapshot: ScheduleSnapshot): List<ScheduleCourse> = snapshot.courses.filter { course ->
    course.hasUnknownWeeks() || course.dayOfWeek !in 1..7 || course.periods.isEmpty() || course.periods.any { it !in 1..12 }
}

internal fun scheduleWidgetSnapshot(state: ScheduleState): ScheduleSnapshot? =
    state.sourceSnapshot?.takeIf { state.owner != null && state.boundAccount != null }

internal fun scheduleDetailSnapshot(state: ScheduleState, selection: ScheduleDetailSelection?, directId: String): ScheduleSnapshot? {
    if (state.owner == null || state.boundAccount == null) return null
    val snapshots = if (selection == null) listOfNotNull(state.sourceSnapshot, state.snapshot) else listOfNotNull(state.snapshot, state.sourceSnapshot)
    return snapshots.firstOrNull { snapshot ->
        if (selection != null) snapshot.term.id == selection.termId && snapshot.courses.any { it.id in selection.courseIds }
        else snapshot.courses.any { it.id == directId }
    }
}

/** Row-local hints only; the domain validator remains the final apply authority. */
public fun schedulePeriodIssueRows(periods: List<SchedulePeriod>): Set<Int> {
    val clock = Regex("^(?:[01][0-9]|2[0-3]):[0-5][0-9]$")
    val invalid = mutableSetOf<Int>()
    periods.forEachIndexed { index, period ->
        val validStart = clock.matches(period.start)
        val validEnd = clock.matches(period.end)
        if (period.number != index + 1 || !validStart || !validEnd || period.start >= period.end) invalid += index
        val previous = periods.getOrNull(index - 1)
        if (validStart && previous != null && clock.matches(previous.end) && period.start < previous.end) {
            invalid += index - 1
            invalid += index
        }
    }
    if (periods.size != 12) invalid += periods.indices
    return invalid
}

public data class SchedulePeriodEdit(
    val periods: List<SchedulePeriod>,
    val revision: Long = 0,
    val previewRevision: Long? = null,
    val baseline: List<SchedulePeriod>? = null,
) {
    fun change(index: Int, start: String? = null, end: String? = null) = copy(
        periods = periods.mapIndexed { current, period -> if (current == index)
            period.copy(start = start ?: period.start, end = end ?: period.end) else period },
        revision = revision + 1, previewRevision = null, baseline = null,
    )
    fun preview(effective: List<SchedulePeriod>): SchedulePeriodEdit = if (validateSchedulePeriods(periods))
        copy(previewRevision = revision, baseline = effective.toList()) else copy(previewRevision = null, baseline = null)
    fun canApply(effective: List<SchedulePeriod>): Boolean = previewRevision == revision && baseline == effective && validateSchedulePeriods(periods)
}
