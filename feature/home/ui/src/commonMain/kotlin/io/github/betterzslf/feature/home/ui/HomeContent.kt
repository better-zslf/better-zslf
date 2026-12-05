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
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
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
import top.yukonga.miuix.kmp.theme.MiuixTheme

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
            Text(state.date, modifier = Modifier.alignByBaseline(), style = styles.title1)
            Text(state.weekday, modifier = Modifier.alignByBaseline(), style = styles.title4)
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
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(AppText.Home.TODAY_COURSES, modifier = Modifier.alignByBaseline().padding(end = 8.dp)
                .semantics { heading() }, style = styles.title3)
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
        onClick = course?.let { { open(it.occurrenceId) } }) {
        Box(Modifier.fillMaxWidth().appSquircleClip(20.dp).background(Brush.horizontalGradient(gradient))) {
            Column(Modifier.fillMaxWidth().padding(AppUiTokens.CardPadding),
                verticalArrangement = Arrangement.spacedBy(AppUiTokens.Gap)) {
                when (hero.mode) {
                    HomeHeroMode.LONG_GAP -> LongGapContent(hero, today, course)
                    HomeHeroMode.IN_CLASS -> InClassContent(hero, course)
                    else -> UpcomingHeroContent(hero, course)
                }
            }
        }
    }
}

private val HeroSecondary = Color(0xFFE9F1FF)
private const val TabularFigures = "tnum"

@Composable
private fun HeroStatusLine(status: String, detail: String) {
    val styles = MiuixTheme.textStyles
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(status, modifier = Modifier.alignByBaseline().padding(end = 8.dp), color = Color.White,
            style = styles.footnote1, fontWeight = FontWeight.SemiBold)
        if (detail.isNotBlank()) Text(detail, modifier = Modifier.alignByBaseline(), color = HeroSecondary,
            style = styles.footnote1.copy(fontFeatureSettings = TabularFigures))
    }
}

@Composable
private fun HeroCourseDetails(course: HomeCourseUi?) {
    if (course == null) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(course.title.ifBlank { AppText.Common.UNTITLED }, color = Color.White, style = MiuixTheme.textStyles.title2)
        val meta = AppText.Home.periodLine(course.periodLabel, course.location, course.teacher)
        if (meta.isNotBlank()) Text(meta, color = HeroSecondary, style = MiuixTheme.textStyles.footnote1)
    }
}

@Composable
private fun HeroDivider() {
    HorizontalDivider(color = Color.White.copy(alpha = 0.22f))
}

@Composable
private fun UpcomingHeroContent(hero: HomeHero, course: HomeCourseUi?) {
    HeroStatusLine(AppText.Home.NEXT_BADGE, hero.timeRange)
    HeroCourseDetails(course)
    HeroDivider()
    HeroCountdown(hero, suffix = if (hero.hours > 0) AppText.Home.MINUTE + AppText.Home.AFTER_CLASS
        else AppText.Home.MINUTES_LATER_START)
}

/** Mixed sizes share the same baseline; no hardcoded box height or misleading minute remainder. */
@Composable
private fun HeroCountdown(hero: HomeHero, suffix: String, prefix: String = "") {
    val numberStyle = SpanStyle(fontSize = 40.sp, fontWeight = FontWeight.Bold, color = Color.White,
        fontFeatureSettings = TabularFigures)
    Text(buildAnnotatedString {
        append(prefix)
        if (hero.hours > 0) {
            withStyle(numberStyle) { append(hero.hours.toString()) }
            append(' ')
            append(AppText.Home.HOUR)
            append(' ')
        }
        withStyle(numberStyle) { append(hero.minutes.toString()) }
        append(' ')
        append(suffix.trimStart())
    }, color = HeroSecondary, style = MiuixTheme.textStyles.footnote1.copy(lineHeight = TextUnit.Unspecified))
}

@Composable
private fun InClassContent(hero: HomeHero, course: HomeCourseUi?) {
    HeroStatusLine(AppText.Home.BADGE_IN_CLASS, hero.timeRange)
    HeroCourseDetails(course)
    HeroDivider()
    HeroCountdown(hero, prefix = AppText.Home.CLASS_ENDS_IN_PREFIX, suffix = AppText.Home.MINUTE + AppText.Home.CLASS_ENDS_IN_SUFFIX)
    Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(3.dp))
        .background(Color.White.copy(alpha = 0.25f))) {
        Box(Modifier.fillMaxWidth(hero.progress ?: 0f).height(4.dp).clip(RoundedCornerShape(3.dp))
            .background(Color.White.copy(alpha = 0.95f)))
    }
    hero.next?.let { next ->
        Text(AppText.Home.NEXT_HINT_PREFIX + listOf(next.title.ifBlank { AppText.Common.UNTITLED }, next.location)
            .filter { it.isNotBlank() }.joinToString(" · "),
            color = HeroSecondary, style = MiuixTheme.textStyles.footnote1)
    }
}

@Composable
private fun LongGapContent(hero: HomeHero, today: List<HomeRow>, course: HomeCourseUi?) {
    val styles = MiuixTheme.textStyles
    HeroStatusLine(AppText.Home.BADGE_LONG_GAP, AppText.Home.gapDuration(hero.hours, hero.minutes))
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(AppText.Home.FREE_TIME_TITLE, color = Color.White, style = styles.title2)
        if (course != null) {
            Text(AppText.Home.longGapSubtitle(hero.remainingToday, course.start, course.title, course.location),
                color = HeroSecondary, style = styles.footnote1)
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        today.dropWhile { it.occurrence.occurrenceId != course?.occurrenceId }.drop(1).take(1).forEach { row ->
            Box(Modifier.appSquircleClip(12.dp).background(Color.Black.copy(alpha = 0.14f))
                .padding(horizontal = 8.dp, vertical = 4.dp)) {
                Text(AppText.Home.courseLine(row.start, row.occurrence.title), color = Color.White, style = styles.footnote1)
            }
        }
    }
}

@Composable
private fun SurfaceHeroCard(hero: HomeHero, open: (HomeOccurrenceId) -> Unit, action: (HomeAction) -> Unit) {
    AppCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 20.dp, insideMargin = PaddingValues(AppUiTokens.CardPadding)) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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

@Composable
private fun SurfaceBadge(text: String, emphasized: Boolean) {
    Box(Modifier.appSquircleClip(12.dp)
        .background(if (emphasized) MiuixTheme.colorScheme.primaryContainer else MiuixTheme.colorScheme.surface)
        .padding(horizontal = 10.dp, vertical = 4.dp)) {
        Text(text, color = if (emphasized) MiuixTheme.colorScheme.onPrimaryContainer
        else MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 12.sp)
    }
}

@Composable
private fun ActionRow(label: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = MiuixTheme.colorScheme.primary, fontSize = 12.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f))
        Text(AppText.Home.ACTION_ARROW, color = MiuixTheme.colorScheme.primary, fontSize = 16.sp)
    }
}

@Composable
private fun UpcomingCourseBlock(course: HomeCourseUi, open: (HomeOccurrenceId) -> Unit) {
    Row(Modifier.fillMaxWidth().appSquircleClip(14.dp)
        .background(MiuixTheme.colorScheme.surface).padding(12.dp)
        .clickable { open(course.occurrenceId) },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.width(3.dp).height(32.dp).clip(RoundedCornerShape(2.dp)).background(course.accent.color()))
        Column(Modifier.weight(1f)) {
            Text(course.title.ifBlank { AppText.Common.UNTITLED }, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(AppText.Home.courseMeta("", "${course.start}–${course.end}", course.location, course.teacher),
                fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
        Text(AppText.Home.ACTION_ARROW, color = MiuixTheme.colorScheme.primary, fontSize = 16.sp)
    }
}

@Composable
private fun DoneTodayContent(hero: HomeHero, open: (HomeOccurrenceId) -> Unit, action: (HomeAction) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SurfaceBadge(AppText.Home.BADGE_DONE_TODAY, emphasized = true)
        Text(AppText.Home.doneTodaySummary(hero.todayCount, hero.lastEnd),
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 13.sp)
    }
    hero.tomorrow?.let { course ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(AppText.Home.tomorrowHeading(AppText.Home.weekday(course.dayOfWeek)),
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 12.sp)
            Text("${course.start}–${course.end} · ${course.periodLabel}", color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                fontSize = 12.sp, modifier = Modifier.weight(1f))
        }
        UpcomingCourseBlock(course, open)
    }
    ActionRow(AppText.Home.WEEK_TIMETABLE_ACTION) { action(HomeAction.OPEN_TIMETABLE) }
}

@Composable
private fun FreeTodayContent(hero: HomeHero, open: (HomeOccurrenceId) -> Unit, action: (HomeAction) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SurfaceBadge(AppText.Home.BADGE_FREE_TODAY, emphasized = false)
        Text(AppText.Home.FREE_TODAY_SUBTITLE, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 13.sp)
    }
    hero.next?.let { course ->
        Text(AppText.Home.nextClassHeading(AppText.Home.weekday(course.dayOfWeek)),
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 12.sp)
        UpcomingCourseBlock(course, open)
    }
    ActionRow(AppText.Home.OPEN_WEEK_TIMETABLE_ACTION) { action(HomeAction.OPEN_TIMETABLE) }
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
    val copy = unavailableCopy(hero.reason)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SurfaceBadge(copy.badge, emphasized = false)
        Text(copy.sub, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 13.sp)
    }
    Text(copy.body, fontSize = 13.sp)
    PrimaryAction(copy.action, onClick = { action(if (copy.bind) HomeAction.BIND_SCHEDULE else HomeAction.OPEN_TIMETABLE) })
}

@Composable
private fun NoPlanContent(action: (HomeAction) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SurfaceBadge(AppText.Home.BADGE_NO_PLAN, emphasized = false)
        Text(AppText.Home.NO_PLAN_SUB, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 13.sp)
    }
    Text(AppText.Home.NO_PLAN_TITLE, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    Text(AppText.Home.NO_PLAN_BODY, fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        TextButton(AppText.Home.ACTION_CHECK_WEEK, onClick = { action(HomeAction.OPEN_TERMS) })
        PrimaryAction(AppText.Home.ACTION_SYNC, onClick = { action(HomeAction.OPEN_TIMETABLE) }, modifier = Modifier.weight(1f))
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
    val marker = if (row.isNext) colors.primary else lerp(surface, ink, 0.22f)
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
        val meta = AppText.Home.periodLine(row.periodLabel, course.location, course.teacher)
        if (meta.isNotBlank()) Text(meta, color = secondary, style = MiuixTheme.textStyles.footnote1)
        if (row.isNext && !inlineBadge) NextCourseBadge(Modifier, badgeStyle, ink)
    }
}

@Composable
private fun NextCourseBadge(modifier: Modifier, style: TextStyle, ink: Color) {
    val colors = MiuixTheme.colorScheme
    Text(AppText.Home.NEXT_BADGE, modifier = modifier.appSquircleClip(10.dp)
        .background(lerp(colors.surfaceContainer, colors.primary, 0.14f))
        .padding(horizontal = BadgeHorizontalPadding, vertical = 2.dp),
        color = lerp(ink, colors.primary, 0.38f), style = style)
}

/** Same stable title tints as schedule's four-course rotation, without depending on schedule UI. */
private fun HomeCourseAccent.color(): Color = when (this) {
    HomeCourseAccent.BLUE -> Color(0xFF2C5FE8)
    HomeCourseAccent.GREEN -> Color(0xFF1F8A4C)
    HomeCourseAccent.ORANGE -> Color(0xFFB25E00)
    HomeCourseAccent.PURPLE -> Color(0xFF5B3FD4)
}
