package io.github.betterzslf.ui.schedule

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.betterzslf.core.text.AppText
import io.github.betterzslf.feature.schedule.*
import io.github.betterzslf.feature.schedule.runtime.ScheduleRuntime
import io.github.betterzslf.feature.schedule.runtime.atServiceHours
import io.github.betterzslf.ui.*
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.BreadcrumbBar
import top.yukonga.miuix.kmp.basic.BreadcrumbItem

@Composable
public fun ScheduleTermWeekPage(runtime: ScheduleRuntime, onBack: () -> Unit) {
    val observed by runtime.state.collectAsState()
    val state = observed.atServiceHours(scheduleDisplayClock())
    val scope = rememberCoroutineScope()
    val weeks = remember(state.snapshot, state.selectedWeek) { scheduleUiWeeks(state.snapshot, state.selectedWeek) }
    // The service returns years of history; keep this term and its immediate neighbours.
    val terms = remember(state.terms) { scheduleVisibleTerms(state.terms) }
    Screen(AppText.Schedule.SELECT_TERM_WEEK, onBack) { padding -> PageList(padding) {
        if (state.owner == null) item("selector-owner") { InfoBanner(AppText.Schedule.OWNER_REQUIRED, tone = UiTone.Warning) }
        if (state.busy) item("selector-loading") { ScheduleProgress(AppText.Common.LOADING) }
        if (state.serviceClosed) item("selector-service-closed") {
            InfoBanner(scheduleServiceClosedCopy(state), tone = UiTone.Neutral)
        }
        scheduleRuntimeMessage(state)?.let { message -> item("selector-message") { InfoBanner(message, tone = UiTone.Warning) } }
        item("selector-term-title") { SectionTitle(AppText.Schedule.TERMS) }
        // Native contour rows scroll horizontally instead of shrinking term/week labels on narrow phones.
        item("selector-terms") {
            val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
            TabRowWithContour(
                tabs = terms.map { it.name + if (it.id == state.snapshot?.term?.id) "" else optionalSuffix(it) },
                selectedTabIndex = terms.indexOfFirst { it.id == state.snapshot?.term?.id }.coerceAtLeast(0),
                onTabSelected = { index -> if (state.owner != null && !state.busy) terms.getOrNull(index)?.let { term -> scope.launch { runtime.selectTerm(term.id) } } },
                modifier = Modifier.fillMaxWidth(), minWidth = 144.dp * scale, maxWidth = 260.dp * scale,
                height = maxOf(58.dp, 34.dp * scale + 16.dp), cornerRadius = 12.dp,
            )
            if (terms.size < state.terms.size) Text(AppText.Schedule.TERMS_TRIMMED_HINT, fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.padding(top = 8.dp))
        }
        item("selector-weeks-title") { SectionTitle(AppText.Schedule.WEEKS) }
        item("selector-weeks") {
            val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
            TabRowWithContour(
                tabs = weeks.map(AppText.Schedule::weekLabel), selectedTabIndex = weeks.indexOf(state.selectedWeek).coerceAtLeast(0),
                onTabSelected = { index -> if (state.owner != null && !state.busy && state.snapshot != null) weeks.getOrNull(index)?.let { runtime.selectWeek(it); onBack() } },
                modifier = Modifier.fillMaxWidth(), minWidth = 92.dp * scale, maxWidth = 144.dp * scale,
                height = maxOf(56.dp, 34.dp * scale + 14.dp), cornerRadius = 12.dp,
            )
        }
        item("selector-help") { InfoBanner(AppText.Schedule.HISTORY_HINT + "\n" + AppText.Schedule.WEEK_ZERO_HINT, tone = UiTone.Neutral) }
    } }
}

/** Ardot P40 marks the non-current term with a muted suffix instead of an icon. */
private fun optionalSuffix(term: ScheduleTerm): String =
    if (term.isDefault) AppText.Schedule.SERVER_DEFAULT_SUFFIX else AppText.Schedule.TERM_VIEW_SUFFIX

/**
 * Ardot P41: the header block holds the course title and a primary-tinted status pill,
 * followed by a two-column field list (教师/地点/周次/备注) and, last, the other courses
 * sharing the same slot. Missing values show "—" rather than a fabricated empty string.
 */
@Composable
public fun ScheduleDetailPage(runtime: ScheduleRuntime, encoded: String, onBack: () -> Unit) {
    val state by runtime.state.collectAsState()
    val enteredScope = remember(encoded) { state.owner to state.boundAccount }
    val selection = remember(encoded) { ScheduleDetailSelection.decode(encoded) }
    val snapshot = scheduleDetailSnapshot(state, selection, encoded)
    val courses = if (enteredScope == (state.owner to state.boundAccount) && state.owner != null && state.boundAccount != null) {
        val resolved = selection ?: snapshot?.let { ScheduleDetailSelection(it.term.id, listOf(encoded), state.selectedWeek) }
        detailCourses(snapshot, resolved)
    } else emptyList()
    Screen(AppText.Schedule.DETAILS_TITLE, onBack) { padding -> PageList(padding) {
        if (courses.isEmpty()) item("detail-unavailable") { InfoBanner(AppText.Schedule.DETAIL_UNAVAILABLE, tone = UiTone.Warning) }
        val week = selection?.week ?: state.selectedWeek
        // The course detail sits three levels deep (term -> week -> course) and until now the only
        // indication of that was the generic "details" title: the user had to remember which week
        // they had opened. A breadcrumb states the trail instead, and its items are clickable back
        // up the same path.
        if (courses.isNotEmpty() || week != null) {
            item("detail-breadcrumb") {
                val termLabel = snapshot?.term?.name?.takeIf(String::isNotBlank)
                    ?: AppText.Schedule.WEEKS_TERM_FALLBACK
                val trail = buildList {
                    add(BreadcrumbItem(path = "term", text = termLabel))
                    add(BreadcrumbItem(path = "week", text = AppText.Schedule.weekLabel(week)))
                    add(BreadcrumbItem(path = "course",
                        text = courses.firstOrNull()?.title?.ifBlank { null } ?: AppText.Schedule.DETAILS_TITLE))
                }
                BreadcrumbBar(items = trail, onItemClick = { index ->
                    // Only "up" is a real destination: the terminal item is where we already are.
                    if (index == 0) onBack()
                })
            }
        }
        // The first course is the one the design draws in full; the rest are the same-slot list.
        courses.firstOrNull()?.let { primary ->
            item("detail-header") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(primary.title.ifBlank { AppText.Common.UNTITLED },
                        fontSize = 22.sp, fontWeight = FontWeight.SemiBold, lineHeight = 28.sp)
                    val whenLabel = AppText.Schedule.courseWhen(
                        AppText.Schedule.dayLabel(primary.dayOfWeek),
                        AppText.Schedule.periodRange(compactPeriods(primary.periods)),
                        coursePeriodTimes(primary, state.periods),
                    )
                    Text(
                        whenLabel,
                        fontSize = 13.sp,
                        color = MiuixTheme.colorScheme.primary,
                        modifier = Modifier.appSquircleClip(999.dp)
                            .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.10f))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
            item("detail-fields") {
                AppCard(modifier = Modifier.fillMaxWidth(), cornerRadius = AppUiTokens.CardRadius,
                    insideMargin = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                    colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.surfaceVariant)) {
                    Column(Modifier.fillMaxWidth()) {
                        // weekText already carries the service's own wording (e.g. "1-20(周)"), so it
                        // is shown verbatim; only a bare numeric list needs the "周" suffix added.
                        val weeks = primary.weekText.ifBlank {
                            primary.weeks.distinct().sorted().joinToString(",")
                                .takeIf(String::isNotBlank)?.let(AppText.Schedule::weekRangeShort).orEmpty()
                        }
                        val date = if (snapshot != null) scheduleDateForWeek(snapshot, week, primary.dayOfWeek) else null
                        DetailField(AppText.Schedule.TEACHER_FIELD, primary.teacher)
                        DetailField(AppText.Schedule.LOCATION_FIELD, primary.location)
                        DetailField(AppText.Schedule.WEEKS_FIELD, weeks)
                        if (date != null) DetailField(AppText.Schedule.CLASS_DATE, date.toString())
                    }
                }
            }
        }
        val others = courses.drop(1)
        if (others.isNotEmpty()) {
            item("detail-overlap-title") { SectionTitle(AppText.Schedule.sameSlotHint(courses.size)) }
            itemsIndexed(others, key = { index, course -> "detail:$index:${course.id}" }) { _, course ->
                SchedulePanel {
                    Text(course.title.ifBlank { AppText.Common.UNTITLED }, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(AppText.Schedule.sameSlotSummary(
                        AppText.Schedule.dayLabel(course.dayOfWeek),
                        course.teacher,
                        course.location,
                        course.weekText.ifBlank {
                            AppText.Schedule.weekRangeShort(course.weeks.distinct().sorted().joinToString(","))
                        },
                    ), fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
            }
        }
    } }
}

/** One label/value row of the P41 field card: label left in the muted tint, value right. */
@Composable
private fun DetailField(label: String, value: String) {
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 14.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.weight(1f))
        Text(value.ifBlank { AppText.Common.NOT_PROVIDED }, fontSize = 14.sp, fontWeight = FontWeight.Medium,
            textAlign = TextAlign.End, maxLines = 3, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(2f))
    }
}
