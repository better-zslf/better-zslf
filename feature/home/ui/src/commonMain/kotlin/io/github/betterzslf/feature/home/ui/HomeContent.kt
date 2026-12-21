package io.github.betterzslf.feature.home.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.betterzslf.core.text.AppText
import io.github.betterzslf.feature.home.presentation.*
import io.github.betterzslf.ui.AppCard
import io.github.betterzslf.ui.AppUiTokens
import io.github.betterzslf.ui.PageBody
import io.github.betterzslf.ui.PageList
import io.github.betterzslf.ui.PrimaryAction
import io.github.betterzslf.ui.appSquircleClip
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.ArrowRight
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/** Complete home content, usable without an application graph, repository, clock or navigation host. */
@Composable
fun HomeContent(state: HomeUiState, onEvent: (HomeEvent) -> Unit) {
    val open: (HomeOccurrenceId) -> Unit = { state.eventFor(it)?.let(onEvent) }
    val action: (HomeAction) -> Unit = { state.eventFor(it)?.let(onEvent) }
    // Keep the same page gutter as the other tab roots and the floating navigation.
    PageBody {
        PageList {
            item("home-greeting") { HomeGreeting(state) }
            item("home-hero") { HomeHeroCard(state.hero, state.today, open, action) }
            if (state.today.isNotEmpty()) {
                item("home-today") { HomeTodaySection(state.today, open) }
            }
        }
    }
}

@Composable
private fun HomeGreeting(state: HomeUiState) {
    val styles = MiuixTheme.textStyles
    val colors = MiuixTheme.colorScheme
    Column(Modifier.padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FlowRow(
            modifier = Modifier.semantics(mergeDescendants = true) { heading() },
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(state.date, modifier = Modifier.alignByBaseline(), style = styles.title1, color = colors.onSurface)
            Text(state.weekday, modifier = Modifier.alignByBaseline(), style = styles.title4, color = colors.onSurface)
        }
        Text(state.subtitle, style = styles.body2,
            color = lerp(colors.onSurface, colors.onSurfaceVariantSummary, 0.8f))
    }
}

@Composable
private fun HomeTodaySection(rows: List<HomeRow>, open: (HomeOccurrenceId) -> Unit) {
    val styles = MiuixTheme.textStyles
    val colors = MiuixTheme.colorScheme
    // PageList already contributes Gap before this item. The heading and its list are one group.
    Column(Modifier.padding(top = AppUiTokens.SectionGap - AppUiTokens.Gap),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(AppText.Home.TODAY_COURSES, modifier = Modifier.alignByBaseline().padding(end = 8.dp)
                .semantics { heading() }, style = styles.title3, color = colors.onSurface)
            Text(AppText.Home.courseCount(rows.size), modifier = Modifier.alignByBaseline(), style = styles.footnote1,
                color = lerp(colors.onSurface, colors.onSurfaceVariantSummary, 0.8f))
        }
        TodayCoursesCard(rows, open)
    }
}

/** Blue-gradient A/B/C/G; surface D/E/F/H. The hero is always present. */
@Composable
private fun HomeHeroCard(hero: HomeHero, today: List<HomeRow>, open: (HomeOccurrenceId) -> Unit,
                         action: (HomeAction) -> Unit) {
    when (hero.mode) {
        HomeHeroMode.BEFORE, HomeHeroMode.JUST_BEFORE, HomeHeroMode.IN_CLASS, HomeHeroMode.LONG_GAP ->
            BlueHeroCard(hero, today, open)
        else -> SurfaceHeroCard(hero, open, action)
    }
}

@Composable
private fun BlueHeroCard(hero: HomeHero, today: List<HomeRow>, open: (HomeOccurrenceId) -> Unit) {
    val course = hero.course
    // The lightest endpoint also needs to carry readable small white text.
    val gradient = when (hero.mode) {
        HomeHeroMode.IN_CLASS -> listOf(Color(0xFF1F56BF), Color(0xFF153695))
        HomeHeroMode.LONG_GAP -> listOf(Color(0xFF2458B6), Color(0xFF21449F))
        else -> listOf(Color(0xFF205ACB), Color(0xFF163BA9))
    }
    AppCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 20.dp,
        insideMargin = PaddingValues(0.dp), elevated = false,
        colors = CardDefaults.defaultColors(color = Color.Transparent),
        pressFeedbackType = PressFeedbackType.Sink,
        onClick = course?.let { { open(it.occurrenceId) } }) {
        Box(Modifier.fillMaxWidth().appSquircleClip(20.dp).background(Brush.horizontalGradient(gradient))) {
            Column(Modifier.fillMaxWidth().padding(AppUiTokens.CardPadding),
                verticalArrangement = Arrangement.spacedBy(AppUiTokens.Gap)) {
                when (hero.mode) {
                    HomeHeroMode.LONG_GAP -> LongGapContent(hero, today, course)
                    HomeHeroMode.IN_CLASS -> InClassContent(hero, course)
                    HomeHeroMode.JUST_BEFORE -> UpcomingHeroContent(hero, course, emphasized = true)
                    else -> UpcomingHeroContent(hero, course, emphasized = false)
                }
            }
        }
    }
}

private val HeroSecondary = Color(0xFFE9F1FF)
private val HeroPillText = Color(0xFF1740A8)
private const val TabularFigures = "tnum"

@Composable
private fun HeroStatusLine(status: String, detail: String, emphasized: Boolean) {
    val styles = MiuixTheme.textStyles
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val statusModifier = if (emphasized) {
            Modifier.alignByBaseline().appSquircleClip(12.dp).background(Color.White)
                .padding(horizontal = 10.dp, vertical = 4.dp)
        } else {
            Modifier.alignByBaseline()
        }
        Text(status, modifier = statusModifier, color = if (emphasized) HeroPillText else Color.White,
            style = styles.footnote1, fontWeight = FontWeight.SemiBold)
        if (detail.isNotBlank()) Text(detail, modifier = Modifier.alignByBaseline(), color = HeroSecondary,
            style = styles.footnote1.copy(fontFeatureSettings = TabularFigures))
    }
}

@Composable
private fun HeroCourseDetails(course: HomeCourseUi?) {
    if (course == null) return
    val styles = MiuixTheme.textStyles
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(course.title.ifBlank { AppText.Common.UNTITLED }, color = Color.White, style = styles.title2)
        CourseMetadata(course.periodLabel, course.location, course.teacher, HeroSecondary)
    }
}

/** Prefer wrapping between fields to leaving a single character of a name on a new line. */
@Composable
private fun CourseMetadata(period: String, location: String, teacher: String, color: Color) {
    val full = AppText.Home.periodLine(period, location, teacher)
    if (full.isBlank()) return
    val style = MiuixTheme.textStyles.footnote1
    val measure = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val line = remember(full, period, location, teacher, style, measure, constraints.maxWidth) {
            fun fits(value: String) = measure.measure(value, style, softWrap = false).size.width <= constraints.maxWidth
            val place = AppText.Home.periodLine(period, location, "")
            if (fits(full)) full
            else if (fits(place)) listOf(place, teacher).filter(String::isNotBlank).joinToString("\n")
            else listOf(period, location, teacher).filter(String::isNotBlank).joinToString("\n")
        }
        Text(line, color = color, style = style)
    }
}

@Composable
private fun HeroDivider() {
    HorizontalDivider(color = Color.White.copy(alpha = 0.22f))
}

@Composable
private fun UpcomingHeroContent(hero: HomeHero, course: HomeCourseUi?, emphasized: Boolean) {
    HeroStatusLine(
        status = if (emphasized) AppText.Home.BADGE_JUST_BEFORE else AppText.Home.NEXT_BADGE,
        detail = hero.timeRange,
        emphasized = emphasized,
    )
    HeroCourseDetails(course)
    HeroDivider()
    if (hero.hours > 0) {
        HeroCountdown(hero, minuteUnit = true, ending = AppText.Home.AFTER_CLASS)
    } else {
        HeroCountdown(hero, minuteUnit = false, ending = AppText.Home.MINUTES_LATER_START)
    }
}

/**
 * Mixed sizes share the same baseline and wrap as whole segments, so a small screen or a large
 * font scale stacks the countdown instead of clipping a digit or a unit.
 */
@Composable
private fun HeroCountdown(hero: HomeHero, prefix: String = "", minuteUnit: Boolean = true, ending: String) {
    val styles = MiuixTheme.textStyles
    val numberStyle = styles.main.copy(fontSize = 40.sp, lineHeight = TextUnit.Unspecified, fontWeight = FontWeight.Bold,
        fontFeatureSettings = TabularFigures)
    val unitStyle = styles.footnote1
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (prefix.isNotBlank()) {
            Text(prefix.trim(), modifier = Modifier.alignByBaseline(), color = HeroSecondary, style = unitStyle)
        }
        if (hero.hours > 0) {
            Text(hero.hours.toString(), modifier = Modifier.alignByBaseline(), color = Color.White, style = numberStyle)
            Text(AppText.Home.HOUR, modifier = Modifier.alignByBaseline(), color = HeroSecondary, style = unitStyle)
        }
        Text(hero.minutes.toString(), modifier = Modifier.alignByBaseline(), color = Color.White, style = numberStyle)
        if (minuteUnit) {
            Text(AppText.Home.MINUTE, modifier = Modifier.alignByBaseline(), color = HeroSecondary, style = unitStyle)
        }
        if (ending.isNotBlank()) {
            Text(ending.trim(), modifier = Modifier.alignByBaseline(), color = HeroSecondary, style = unitStyle)
        }
    }
}

@Composable
private fun InClassContent(hero: HomeHero, course: HomeCourseUi?) {
    val styles = MiuixTheme.textStyles
    HeroStatusLine(status = AppText.Home.BADGE_IN_CLASS, detail = hero.timeRange, emphasized = true)
    HeroCourseDetails(course)
    HeroDivider()
    HeroCountdown(hero, prefix = AppText.Home.CLASS_ENDS_IN_PREFIX, minuteUnit = true,
        ending = AppText.Home.CLASS_ENDS_IN_SUFFIX)
    // Real elapsed progress through the running occurrence, with the library's own track semantics.
    LinearProgressIndicator(
        progress = { (hero.progress ?: 0f).coerceIn(0f, 1f) },
        colors = ProgressIndicatorDefaults.progressIndicatorColors(
            foregroundColor = Color.White,
            backgroundColor = Color.White.copy(alpha = 0.24f),
        ),
        height = ProgressIndicatorDefaults.DefaultLinearProgressIndicatorHeight,
    )
    hero.next?.let { next ->
        Text(AppText.Home.NEXT_HINT_PREFIX + listOf(next.title.ifBlank { AppText.Common.UNTITLED }, next.location)
            .filter { it.isNotBlank() }.joinToString(" · "),
            color = HeroSecondary, style = styles.footnote1)
    }
}

@Composable
private fun LongGapContent(hero: HomeHero, today: List<HomeRow>, course: HomeCourseUi?) {
    val styles = MiuixTheme.textStyles
    HeroStatusLine(status = AppText.Home.BADGE_LONG_GAP,
        detail = AppText.Home.gapDuration(hero.hours, hero.minutes), emphasized = false)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(AppText.Home.FREE_TIME_TITLE, color = Color.White, style = styles.title2)
        if (course != null) {
            Text(AppText.Home.longGapSubtitle(hero.remainingToday, course.start, course.title, course.location),
                color = HeroSecondary, style = styles.footnote1)
        }
    }
    if (course != null) {
        val following = today.dropWhile { it.occurrence.occurrenceId != course.occurrenceId }.drop(1).take(1)
        if (following.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                following.forEach { row ->
                    Box(Modifier.appSquircleClip(10.dp).background(Color.White.copy(alpha = 0.16f))
                        .padding(horizontal = 10.dp, vertical = 6.dp)) {
                        Text(AppText.Home.courseLine(row.start, row.occurrence.title.ifBlank { AppText.Common.UNTITLED }),
                            color = Color.White, style = styles.footnote1)
                    }
                }
            }
        }
    }
}

@Composable
private fun SurfaceHeroCard(hero: HomeHero, open: (HomeOccurrenceId) -> Unit, action: (HomeAction) -> Unit) {
    AppCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 20.dp,
        insideMargin = PaddingValues(AppUiTokens.CardPadding)) {
        Column(verticalArrangement = Arrangement.spacedBy(AppUiTokens.Gap)) {
            when (hero.mode) {
                HomeHeroMode.DONE_TODAY -> DoneTodayContent(hero, open, action)
                HomeHeroMode.FREE_TODAY -> FreeTodayContent(hero, open, action)
                HomeHeroMode.UNAVAILABLE -> UnavailableContent(hero, action)
                HomeHeroMode.NO_PLAN -> NoPlanContent(action)
                else -> Unit
            }
        }
    }
}

/** One calm status line for the surface states, without stacking extra pills or shadows. */
@Composable
private fun SurfaceStatus(text: String, emphasized: Boolean) {
    val colors = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(6.dp).clip(RoundedCornerShape(3.dp))
            .background(if (emphasized) colors.primary else colors.onSurfaceVariantSummary.copy(alpha = 0.7f)))
        Text(text, style = styles.footnote1, fontWeight = FontWeight.SemiBold,
            color = if (emphasized) colors.primary else colors.onSurfaceVariantSummary)
    }
}

@Composable
private fun UpcomingCourseBlock(course: HomeCourseUi, open: (HomeOccurrenceId) -> Unit, showTime: Boolean = true) {
    val colors = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles
    Row(Modifier.fillMaxWidth().appSquircleClip(14.dp)
        .background(colors.surface)
        .clickable(role = Role.Button) { open(course.occurrenceId) }
        .heightIn(min = AppUiTokens.TouchTarget)
        .padding(AppUiTokens.Gap),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppUiTokens.Gap)) {
        Box(Modifier.width(3.dp).height(36.dp).clip(RoundedCornerShape(2.dp)).background(course.accent.color()))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(course.title.ifBlank { AppText.Common.UNTITLED }, style = styles.body1,
                fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            val meta = AppText.Home.courseMeta("", if (showTime) "${course.start}–${course.end}" else "",
                course.location, course.teacher)
            if (meta.isNotBlank()) Text(meta, style = styles.footnote1, color = colors.onSurfaceVariantSummary)
        }
        Icon(MiuixIcons.Basic.ArrowRight, contentDescription = null,
            modifier = Modifier.size(width = 10.dp, height = 16.dp), tint = colors.primary)
    }
}

@Composable
private fun DoneTodayContent(hero: HomeHero, open: (HomeOccurrenceId) -> Unit, action: (HomeAction) -> Unit) {
    val colors = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles
    SurfaceStatus(AppText.Home.BADGE_DONE_TODAY, emphasized = true)
    Text(AppText.Home.doneTodaySummary(hero.todayCount, hero.lastEnd), style = styles.body1, color = colors.onSurface)
    hero.tomorrow?.let { course ->
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(AppText.Home.tomorrowHeading(AppText.Home.weekday(course.dayOfWeek)),
                    style = styles.footnote1, color = colors.onSurfaceVariantSummary)
                Text("${course.start}–${course.end} · ${course.periodLabel}",
                    style = styles.footnote1, color = colors.onSurfaceVariantSummary)
            }
            UpcomingCourseBlock(course, open, showTime = false)
        }
    }
    PrimaryAction(AppText.Home.WEEK_TIMETABLE_ACTION, onClick = { action(HomeAction.OPEN_TIMETABLE) })
}

@Composable
private fun FreeTodayContent(hero: HomeHero, open: (HomeOccurrenceId) -> Unit, action: (HomeAction) -> Unit) {
    val colors = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles
    SurfaceStatus(AppText.Home.BADGE_FREE_TODAY, emphasized = false)
    Text(AppText.Home.FREE_TODAY_SUBTITLE, style = styles.title4, color = colors.onSurface)
    hero.next?.let { course ->
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(AppText.Home.nextClassHeading(AppText.Home.weekday(course.dayOfWeek)),
                style = styles.footnote1, color = colors.onSurfaceVariantSummary)
            UpcomingCourseBlock(course, open)
        }
    }
    PrimaryAction(AppText.Home.OPEN_WEEK_TIMETABLE_ACTION, onClick = { action(HomeAction.OPEN_TIMETABLE) })
}

private data class UnavailableCopy(val badge: String, val sub: String, val body: String, val action: String, val bind: Boolean)

private fun unavailableCopy(reason: HomeUnavailableReason?): UnavailableCopy = when (reason) {
    HomeUnavailableReason.UNSYNCED -> UnavailableCopy(AppText.Home.BADGE_UNAVAILABLE_UNSYNCED,
        AppText.Home.UNAVAILABLE_UNSYNCED_SUB, AppText.Home.UNAVAILABLE_UNSYNCED_BODY, AppText.Home.ACTION_SYNC, false)
    // The 06:00 reopening is the only thing the user can act on, so the action opens the timetable
    // rather than offering a sync the school would refuse for the rest of the night.
    HomeUnavailableReason.MAINTENANCE -> UnavailableCopy(AppText.Home.BADGE_UNAVAILABLE_MAINTENANCE,
        AppText.Home.UNAVAILABLE_MAINTENANCE_SUB, AppText.Home.UNAVAILABLE_MAINTENANCE_BODY,
        AppText.Home.OPEN_WEEK_TIMETABLE_ACTION, false)
    HomeUnavailableReason.PARTIAL -> UnavailableCopy(AppText.Home.BADGE_UNAVAILABLE_PARTIAL,
        AppText.Home.UNAVAILABLE_PARTIAL_SUB, AppText.Home.UNAVAILABLE_PARTIAL_BODY, AppText.Home.ACTION_SYNC, false)
    HomeUnavailableReason.CALENDAR -> UnavailableCopy(AppText.Home.BADGE_UNAVAILABLE_CALENDAR,
        AppText.Home.UNAVAILABLE_CALENDAR_SUB, AppText.Home.UNAVAILABLE_CALENDAR_BODY, AppText.Home.ACTION_CHECK_WEEK, false)
    else -> UnavailableCopy(AppText.Home.BADGE_UNAVAILABLE_UNBOUND,
        AppText.Home.UNAVAILABLE_UNBOUND_SUB, AppText.Home.UNAVAILABLE_UNBOUND_BODY, AppText.Home.ACTION_BIND, true)
}

@Composable
private fun UnavailableContent(hero: HomeHero, action: (HomeAction) -> Unit) {
    val colors = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles
    val copy = unavailableCopy(hero.reason)
    SurfaceStatus(copy.badge, emphasized = false)
    Text(copy.sub, style = styles.title4, color = colors.onSurface)
    Text(copy.body, style = styles.body2, color = colors.onSurfaceVariantSummary)
    PrimaryAction(copy.action, onClick = { action(if (copy.bind) HomeAction.BIND_SCHEDULE else HomeAction.OPEN_TIMETABLE) })
}

@Composable
private fun NoPlanContent(action: (HomeAction) -> Unit) {
    val colors = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles
    val fontScale = LocalDensity.current.fontScale
    val actionTextStyle = styles.button.copy(fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
    SurfaceStatus(AppText.Home.BADGE_NO_PLAN, emphasized = false)
    Text(AppText.Home.NO_PLAN_SUB, style = styles.footnote1, color = colors.onSurfaceVariantSummary)
    Text(AppText.Home.NO_PLAN_TITLE, style = styles.title4, color = colors.onSurface)
    Text(AppText.Home.NO_PLAN_BODY, style = styles.body2, color = colors.onSurfaceVariantSummary)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Two buttons need real width for their labels; stack them before either one wraps or clips.
        val stack = maxWidth < 300.dp || fontScale > 1.25f
        val secondary: @Composable (Modifier) -> Unit = { modifier ->
            TextButton(
                text = AppText.Home.ACTION_CHECK_WEEK,
                onClick = { action(HomeAction.OPEN_TERMS) },
                modifier = modifier,
                minHeight = AppUiTokens.ButtonHeight,
                cornerRadius = AppUiTokens.ButtonRadius,
                insideMargin = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                textStyle = actionTextStyle,
            )
        }
        if (stack) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                secondary(Modifier.fillMaxWidth())
                PrimaryAction(AppText.Home.ACTION_SYNC, onClick = { action(HomeAction.OPEN_TIMETABLE) })
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                secondary(Modifier.weight(1f))
                PrimaryAction(AppText.Home.ACTION_SYNC, onClick = { action(HomeAction.OPEN_TIMETABLE) },
                    modifier = Modifier.weight(1f))
            }
        }
    }
}

private val ColumnGap = 8.dp
private val TimeMarker = 3.dp
private val MarkerGutter = ColumnGap * 2 + TimeMarker
private val BadgeHorizontalPadding = 8.dp

@Composable
private fun TodayCoursesCard(rows: List<HomeRow>, open: (HomeOccurrenceId) -> Unit) {
    val styles = MiuixTheme.textStyles
    val startStyle = styles.body2.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = TabularFigures)
    val endStyle = styles.footnote1.copy(fontFeatureSettings = TabularFigures)
    val titleStyle = styles.body1.copy(fontWeight = FontWeight.SemiBold)
    val badgeStyle = styles.footnote2.copy(fontWeight = FontWeight.SemiBold)
    val measure = rememberTextMeasurer()
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val timeWidthPx = remember(rows, startStyle, endStyle, measure, density, direction) {
        fun width(text: String, style: TextStyle) = measure.measure(text, style, softWrap = false).size.width
        rows.maxOf { maxOf(width(it.start, startStyle), width(it.end, endStyle)) }
    }
    val timeWidth = with(density) { timeWidthPx.toDp() } + 1.dp
    val badgeWidth = with(density) { measure.measure(AppText.Home.NEXT_BADGE, badgeStyle).size.width.toDp() } +
        BadgeHorizontalPadding * 2 + 1.dp
    val titleEm = with(density) { titleStyle.fontSize.toDp() }
    val colors = MiuixTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val courseWidth = maxWidth - AppUiTokens.CardPadding * 2 - timeWidth - MarkerGutter
        // Keep an actual reading column. At extreme font sizes the time range moves above the title.
        val stacked = courseWidth < titleEm * 6
        val inlineBadge = !stacked && courseWidth - badgeWidth - ColumnGap >= titleEm * 8
        val dividerStart = AppUiTokens.CardPadding + if (stacked) 0.dp else timeWidth + MarkerGutter
        AppCard(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp), elevated = false,
            colors = CardDefaults.defaultColors(color = colors.surfaceContainer)) {
            rows.forEachIndexed { index, row ->
                if (index > 0) HorizontalDivider(Modifier.padding(start = dividerStart, end = AppUiTokens.CardPadding))
                HomeCourseRow(row, timeWidth, stacked, inlineBadge, startStyle, endStyle, titleStyle, badgeStyle, open)
            }
        }
    }
}

@Composable
private fun HomeCourseRow(
    row: HomeRow,
    timeWidth: Dp,
    stacked: Boolean,
    inlineBadge: Boolean,
    startStyle: TextStyle,
    endStyle: TextStyle,
    titleStyle: TextStyle,
    badgeStyle: TextStyle,
    open: (HomeOccurrenceId) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val surface = colors.surfaceContainer
    val ink = colors.onSurfaceContainer
    val secondary = lerp(ink, colors.onSurfaceContainerVariant, 0.82f)
    // Course-tinted bars keep the timeline light; the upcoming row is also named by its badge.
    val marker = row.occurrence.accent.color()
    val rowModifier = Modifier.fillMaxWidth()
        .background(if (row.isNext) lerp(surface, colors.primary, 0.06f) else surface)
        .clickable(role = Role.Button) { open(row.occurrence.occurrenceId) }
        .heightIn(min = AppUiTokens.TouchTarget)
        .padding(horizontal = AppUiTokens.CardPadding, vertical = AppUiTokens.Gap)
    if (stacked) {
        Column(rowModifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("${row.start}–${row.end}", color = secondary, style = startStyle)
            CourseDetails(row, Modifier.fillMaxWidth(), inlineBadge = false, titleStyle, badgeStyle, ink, secondary)
        }
    } else {
        Row(rowModifier, horizontalArrangement = Arrangement.spacedBy(ColumnGap)) {
            // Both columns export their first text baseline. Extra metadata or a badge can only
            // grow downwards, unlike centering the time against the whole course block.
            Column(Modifier.alignBy(FirstBaseline).width(timeWidth + ColumnGap + TimeMarker)
                .drawBehind {
                    val width = TimeMarker.toPx()
                    val x = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Ltr) size.width - width else 0f
                    drawRoundRect(marker, Offset(x, 1.dp.toPx()), Size(width, (size.height - 2.dp.toPx()).coerceAtLeast(0f)),
                        CornerRadius(width / 2f))
                }.padding(end = ColumnGap + TimeMarker),
                horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(row.start, color = ink, style = startStyle, softWrap = false)
                Text(row.end, color = secondary, style = endStyle, softWrap = false)
            }
            CourseDetails(row, Modifier.weight(1f).alignBy(FirstBaseline), inlineBadge, titleStyle, badgeStyle, ink, secondary)
        }
    }
}

@Composable
private fun CourseDetails(
    row: HomeRow,
    modifier: Modifier,
    inlineBadge: Boolean,
    titleStyle: TextStyle,
    badgeStyle: TextStyle,
    ink: Color,
    secondary: Color,
) {
    val course = row.occurrence
    val title = course.title.ifBlank { AppText.Common.UNTITLED }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (row.isNext && inlineBadge) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ColumnGap)) {
                Text(title, modifier = Modifier.weight(1f).alignByBaseline(), color = ink, style = titleStyle)
                NextCourseBadge(Modifier.alignBy(FirstBaseline), badgeStyle, ink)
            }
        } else {
            Text(title, color = ink, style = titleStyle)
        }
        CourseMetadata(row.periodLabel, course.location, course.teacher, secondary)
        if (row.isNext && !inlineBadge) NextCourseBadge(Modifier, badgeStyle, ink)
    }
}

@Composable
private fun NextCourseBadge(modifier: Modifier, style: TextStyle, ink: Color) {
    val colors = MiuixTheme.colorScheme
    Text(AppText.Home.NEXT_BADGE, modifier = modifier.appSquircleClip(10.dp)
        .background(lerp(colors.surfaceContainer, colors.primary, 0.14f))
        .padding(horizontal = BadgeHorizontalPadding, vertical = 3.dp),
        color = lerp(ink, colors.primary, 0.38f), style = style)
}

/** Same stable title tints as schedule's four-course rotation, without depending on schedule UI. */
private fun HomeCourseAccent.color(): Color = when (this) {
    HomeCourseAccent.BLUE -> Color(0xFF2C5FE8)
    HomeCourseAccent.GREEN -> Color(0xFF1F8A4C)
    HomeCourseAccent.ORANGE -> Color(0xFFB25E00)
    HomeCourseAccent.PURPLE -> Color(0xFF5B3FD4)
}
