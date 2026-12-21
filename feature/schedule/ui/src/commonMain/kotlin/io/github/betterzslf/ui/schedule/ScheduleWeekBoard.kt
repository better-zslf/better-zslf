package io.github.betterzslf.ui.schedule

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.clearAndSetSemantics
import io.github.betterzslf.core.text.AppText
import io.github.betterzslf.feature.schedule.*
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.ui.platform.LocalDensity
import io.github.betterzslf.ui.AppCard

/**
 * The weekly board exactly as Ardot P39 draws it: a 24dp period axis, seven equal day
 * columns, a date row where today is highlighted, and course blocks laid over the columns
 * at their period offsets. A three-period lecture is one card, not three.
 *
 * Columns always fit the available width -- the design has no horizontal scrolling -- so a
 * narrow screen shrinks the cards rather than the board; [ScheduleRootPage] switches to the
 * day list when even the compact chrome cannot hold readable text.
 *
 * Two layout rules are load-bearing and both live in [ScheduleBoardGeometry] rather than in this
 * composable:
 *
 * - The date row and the period grid share **one** column partition. The previous header used
 *   `Arrangement.spacedBy` over seven weighted cells while the body used a separate weighted box,
 *   so the seven dates drifted away from the columns they labelled (the first by 4dp, the last by
 *   more), and nothing in the file made that visible.
 * - A block's line count comes from its measured height. Hard-coding "3 lines for a two-period
 *   block" drew text outside the card on a phone.
 */
@Composable
public fun ScheduleWeekBoard(
    snapshot: ScheduleSnapshot,
    week: Int,
    periods: List<SchedulePeriod>,
    nowMillis: Long,
    hiddenDays: Set<Int> = emptySet(),
    onOpen: (List<ScheduleCourse>) -> Unit,
) {
    val visibleDays = remember(hiddenDays) { scheduleVisibleDays(hiddenDays) }
    val todayDate = scheduleSchoolDate(nowMillis)
    val today = (1..7).firstOrNull { scheduleDateForWeek(snapshot, week, it) == todayDate }
    val nowMinutes = remember(nowMillis) { scheduleSchoolMinutes(nowMillis) }
    val blocks = remember(snapshot, week, periods, today, nowMinutes, hiddenDays) {
        scheduleBoardBlocks(snapshot, week, periods, today, nowMinutes).filter { it.day in visibleDays }
    }
    val dark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    // Today's column is tinted neutrally, not with the brand colour.
    //
    // A primary-tinted column is the same blue family as the course cards sitting on it, so the
    // highlight and the content merged into one blue block and the column stopped reading as
    // "today". A neutral grey marks the column without competing with what is drawn inside it.
    val todayColumn = if (dark) Color.White.copy(alpha = 0.07f) else Color.Black.copy(alpha = 0.04f)
    val fontScale = LocalDensity.current.fontScale

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Everything below is derived from the measured board width, so a rotation, a rail, or a
        // font-scale change re-partitions the columns instead of leaving a stale partition behind.
        val boardWidth = maxWidth.value
        val geometry = ScheduleBoardGeometry.forBoard(boardWidth, visibleDays.size)
        val columnWidth = geometry.columnWidthDp(boardWidth, visibleDays.size).dp
        val axisGap = geometry.axisGapDp.dp

        Column(Modifier.fillMaxWidth()) {
            // Date row. It is a Box of the full board width with each cell placed at
            // `columnStartDp`, exactly like the course blocks below -- not a Row of weighted cells
            // with its own gap arithmetic. That is the whole fix for the drifted dates: there is
            // now one column partition in the file, so the two rows cannot disagree.
            Box(Modifier.fillMaxWidth().height(geometry.headerHeightDp.dp)) {
                visibleDays.forEachIndexed { index, day ->
                    val date = scheduleDateForWeek(snapshot, week, day)
                    val isToday = day == today
                    Surface(
                        modifier = Modifier
                            .offset(x = geometry.columnStartDp(boardWidth, visibleDays.size, index).dp)
                            .width(columnWidth)
                            .fillMaxHeight()
                            .semantics(mergeDescendants = true) {
                                contentDescription = listOf(
                                    AppText.Schedule.dayLabel(day),
                                    date?.let { AppText.Schedule.dayOfMonth(it.day) }.orEmpty(),
                                    if (isToday) AppText.Schedule.WEEK_TODAY else "",
                                ).filter { it.isNotBlank() }.joinToString(", ")
                            },
                        shape = RoundedCornerShape(8.dp),
                        // Ardot 14:190 draws every non-today column fully transparent.
                        color = if (isToday) todayColumn else Color.Transparent,
                    ) {
                        Column(
                            Modifier.fillMaxSize().clearAndSetSemantics {},
                            verticalArrangement = Arrangement.spacedBy(1.dp, Alignment.CenterVertically),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                AppText.Schedule.shortDayLabel(day),
                                fontSize = 12.sp,
                                maxLines = 1,
                                fontWeight = if (isToday) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isToday) MiuixTheme.colorScheme.onSurface else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                            if (date != null) {
                                Text(
                                    AppText.Schedule.dayOfMonth(date.day),
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    fontWeight = if (isToday) FontWeight.Bold else FontWeight.Medium,
                                    color = MiuixTheme.colorScheme.onSurface,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(geometry.headerGapDp.dp))
            Row(Modifier.fillMaxWidth()) {
                // Period axis: fixed gutter, one number per row, Ardot 14:177.
                Column(Modifier.width(geometry.axisWidthDp.dp)) {
                    for (period in 1..12) {
                        Box(Modifier.fillMaxWidth().height(geometry.rowHeightDp.dp), contentAlignment = Alignment.Center) {
                            Text(AppText.Schedule.axisPeriod(period), fontSize = 9.sp, maxLines = 1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        }
                    }
                }
                Spacer(Modifier.width(axisGap))
                // Body: the day columns share one baseline; blocks are offset by period.
                Box(Modifier.weight(1f).height(geometry.rowHeightDp.dp * 12)) {
                    // Column offsets are relative to the columns area, so the axis gutter is
                    // subtracted once here rather than being re-derived per cell.
                    val columnOffset = { index: Int -> columnWidth * index }
                    // Column tints use the same offsets as the course blocks below, so a highlight
                    // and the card drawn on it can never disagree about which column is which.
                    visibleDays.forEachIndexed { index, day ->
                        if (day == today) {
                            Surface(
                                modifier = Modifier
                                    .offset(x = columnOffset(index))
                                    .width(columnWidth)
                                    .fillMaxHeight()
                                    .padding(geometry.blockInsetDp.dp),
                                shape = RoundedCornerShape(8.dp),
                                color = todayColumn,
                            ) {}
                        }
                    }
                    blocks.forEach { block ->
                        // Column order, not the ISO weekday, decides the horizontal offset.
                        val column = visibleDays.indexOf(block.day).coerceAtLeast(0)
                        ScheduleBoardCard(
                            block = block,
                            geometry = geometry,
                            fontScale = fontScale,
                            modifier = Modifier
                                .offset(x = columnOffset(column), y = geometry.rowHeightDp.dp * (block.startRow - 1))
                                .width(columnWidth)
                                .height(geometry.rowHeightDp.dp * block.spanRows)
                                .padding(geometry.blockInsetDp.dp),
                            periods = periods,
                            onOpen = {
                                onOpen(listOf(block.course) + blocks.filter { it.day == block.day && it.startRow == block.startRow && it.course.id != block.course.id }.map { it.course })
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Weekdays to draw, in ISO order. Hiding is only ever a narrowing: an empty or fully-hidden
 * selection falls back to all seven days rather than drawing an empty board, because an empty
 * board would look like "no classes" instead of "you hid everything".
 */
public fun scheduleVisibleDays(hidden: Set<Int>): List<Int> {
    val visible = (1..7).filter { it !in hidden }
    return visible.ifEmpty { (1..7).toList() }
}

/** One course block: fill, title, and the location/room line, matching Ardot 14:191. */
@Composable
private fun ScheduleBoardCard(
    block: ScheduleBoardBlock,
    geometry: ScheduleBoardGeometry,
    fontScale: Float,
    modifier: Modifier,
    periods: List<SchedulePeriod>,
    onOpen: () -> Unit,
) {
    val palette = scheduleCoursePalette(block.course, block.running)
    val shape = RoundedCornerShape(8.dp)
    val description = listOf(
        block.course.title.ifBlank { AppText.Common.UNTITLED },
        AppText.Schedule.dayLabel(block.day),
        coursePeriodTimes(block.course, periods),
        block.course.location,
        if (block.running) AppText.Schedule.IN_PROGRESS else "",
    ).filter { it.isNotBlank() }.joinToString(", ")
    // Computed from the real box, so a short period drops the location line instead of drawing it
    // outside the card, and a tall one keeps every line the user can read.
    val plan = remember(block.spanRows, block.running, fontScale, geometry) {
        geometry.textPlan(block.spanRows, block.running, fontScale)
    }
    val showLocation = plan.metaLines > 0 && block.course.location.isNotBlank()

    // §9.1 / §10.2: the in-progress block carries the design's red running outline in addition
    // to its readable 进行中 label, so the state is not signalled by colour alone.
    val cardModifier = if (block.running) modifier.border(1.dp, SchedulePalettes.RunningOutline, shape) else modifier
    AppCard(
        modifier = cardModifier.semantics { contentDescription = description },
        cornerRadius = 8.dp,
        insideMargin = PaddingValues(vertical = geometry.cardPaddingVerticalDp.dp,
            horizontal = geometry.cardPaddingHorizontalDp.dp),
        showIndication = true,
        onClick = onOpen,
        colors = top.yukonga.miuix.kmp.basic.CardDefaults.defaultColors(color = palette.background),
    ) {
        Column(
            Modifier.fillMaxHeight().clip(shape),
            verticalArrangement = Arrangement.spacedBy(geometry.lineGapDp.dp),
        ) {
            Text(
                block.course.title.ifBlank { AppText.Common.UNTITLED },
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = geometry.titleLineHeightSp.sp,
                maxLines = plan.titleLines,
                overflow = TextOverflow.Ellipsis,
                color = palette.title,
            )
            if (showLocation) {
                Text(
                    block.course.location,
                    fontSize = 9.sp,
                    lineHeight = geometry.metaLineHeightSp.sp,
                    maxLines = plan.metaLines,
                    overflow = TextOverflow.Ellipsis,
                    color = palette.meta,
                )
            }
            if (plan.runningLabel) {
                Text(AppText.Schedule.IN_PROGRESS, fontSize = 9.sp, lineHeight = geometry.metaLineHeightSp.sp,
                    fontWeight = FontWeight.Medium, color = palette.meta, maxLines = 1)
            }
        }
    }
}
