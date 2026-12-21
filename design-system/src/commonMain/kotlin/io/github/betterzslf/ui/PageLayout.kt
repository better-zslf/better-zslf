package io.github.betterzslf.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.platform.LocalDensity
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.verticalScrollBar
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.ArrowRight
import top.yukonga.miuix.kmp.icon.glass.Info
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.betterzslf.core.text.AppText
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val NoPagePadding = PaddingValues(0.dp)

/** Full height of the floating bar, margins and bottom safe area. Zero without the overlay. */
val LocalNavigationOverlayPadding = compositionLocalOf { NoPagePadding }

/** Root-hosted overlays sample the content pane. Null selects Miuix's opaque fallback. */
val LocalPageBackdrop = compositionLocalOf<top.yukonga.miuix.kmp.blur.Backdrop?> { null }

/** Flat press target for the week pill and day strip, with button semantics. */
@Composable
fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier = this
    .clickable(role = Role.Button, indication = null,
        interactionSource = remember { MutableInteractionSource() },
        onClick = onClick)

/** A fixed toolbar for detail and form screens; their Back action stays in reach. */
@Composable
fun Screen(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) = PageFrame(toolbar = {
    // PageFrame owns safe drawing. Allow headings and actions to wrap on small/large-type displays.
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val limit = maxWidth * 0.45f
        if (onBack == null || maxWidth < 344.dp || LocalDensity.current.fontScale > 1.25f) {
            PageToolbar(title, onBack, actions, Modifier.padding(horizontal = AppUiTokens.PagePadding))
        } else {
            SmallTopAppBar(
                title = title,
                color = Color.Transparent,
                defaultWindowInsetsPadding = false,
                navigationIconPadding = 8.dp,
                actionIconPadding = AppUiTokens.PagePadding,
                titlePadding = 8.dp,
                navigationIcon = { BackAction(onBack) },
                actions = {
                    Row(Modifier.widthIn(max = limit), horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically, content = actions)
                },
            )
        }
    }
}) { content(NoPagePadding) }

/** A page with no fixed toolbar. Its large heading belongs inside its one scroll container. */
@Composable
fun ScrollingPage(content: @Composable () -> Unit) = PageFrame(content = content)

@Composable
private fun PageFrame(toolbar: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
    // Keep an overlay host for dialogs and popups, and keep page content out of system insets.
    AppGlassBackground {
        Scaffold(containerColor = Color.Transparent, contentWindowInsets = WindowInsets(0, 0, 0, 0)) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                toolbar()
                Box(Modifier.fillMaxWidth().weight(1f).clipToBounds()) { content() }
            }
        }
    }
}

/** A screen whose first content item is its heading, such as the date and greeting on Home. */
@Composable
fun PageBody(content: @Composable () -> Unit) {
    AppGlassBackground {
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).clipToBounds()) { content() }
    }
}

/** A regular list item, not a sticky header. The list supplies the horizontal page gutter. */
fun LazyListScope.pageHeading(title: String, actions: @Composable RowScope.() -> Unit = {}) {
    item(key = "page-heading", contentType = "page-heading") { PageToolbar(title, onBack = null, actions = actions) }
}

@Composable
private fun BackAction(onBack: () -> Unit) {
    IconButton(onClick = onBack, minWidth = AppUiTokens.TouchTarget, minHeight = AppUiTokens.TouchTarget) {
        Icon(BackChevron, contentDescription = AppText.Common.BACK, tint = MiuixTheme.colorScheme.onSurface)
    }
}

@Composable
private fun PageToolbar(
    title: String,
    onBack: (() -> Unit)?,
    actions: @Composable RowScope.() -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // An action can wrap at large font scales without measuring away the title entirely.
        val actionsWidth = maxWidth * 0.45f
        Row(Modifier.fillMaxWidth().heightIn(min = AppUiTokens.ToolbarHeight).padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) BackAction(onBack)
            Text(title, modifier = Modifier.weight(1f).padding(end = 8.dp).semantics { heading() },
                style = if (onBack == null) MiuixTheme.textStyles.title1 else MiuixTheme.textStyles.title3,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(Modifier.widthIn(max = actionsWidth), horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically, content = actions)
        }
    }
}

/** Overlay clearance belongs at the end of the scroll content, not outside the viewport. */
fun pageContentPadding(
    padding: PaddingValues,
    direction: LayoutDirection,
    navigationOverlayInset: Dp = 0.dp,
    headingInList: Boolean = false,
): PaddingValues = PaddingValues(
    start = padding.calculateStartPadding(direction) + AppUiTokens.PagePadding,
    end = padding.calculateEndPadding(direction) + AppUiTokens.PagePadding,
    // The gap after a heading comes from the same item spacing as the rest of the list.
    top = padding.calculateTopPadding() + if (headingInList) 0.dp else AppUiTokens.Gap,
    bottom = maxOf(padding.calculateBottomPadding(), navigationOverlayInset) + AppUiTokens.SectionGap,
)

/** Also used by custom LazyColumns on a tab root, such as the campus network refresh list. */
@Composable
fun pageContentPadding(padding: PaddingValues, headingInList: Boolean = false): PaddingValues = pageContentPadding(
    padding, LocalLayoutDirection.current, LocalNavigationOverlayPadding.current.calculateBottomPadding(), headingInList,
)

@Composable
fun PageList(
    padding: PaddingValues = NoPagePadding,
    title: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    val state = rememberLazyListState()
    val insets = pageContentPadding(padding, headingInList = title != null)
    LazyColumn(
        state = state,
        overscrollEffect = null,
        modifier = Modifier.fillMaxSize().consumeWindowInsets(padding)
            .verticalScrollBar(state, trackPadding = PaddingValues(top = 8.dp, bottom = insets.calculateBottomPadding()))
            .overScrollVertical(),
        contentPadding = insets,
        verticalArrangement = Arrangement.spacedBy(AppUiTokens.Gap),
    ) {
        if (title != null) pageHeading(title, actions)
        content()
    }
}

@Composable
fun SectionCard(title: String, summary: String = "", onClick: (() -> Unit)? = null) {
    AppCard(modifier = Modifier.fillMaxWidth(), insideMargin = NoPagePadding) {
        BasicComponent(title = title, summary = summary.takeIf { it.isNotBlank() },
            onClick = onClick, role = if (onClick != null) Role.Button else null,
            insideMargin = PaddingValues(AppUiTokens.CardPadding),
            endActions = if (onClick == null) null else ({
                Icon(MiuixIcons.Basic.ArrowRight, contentDescription = null,
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.size(16.dp))
            }))
    }
}

@Composable
fun EmptyCard(message: String = AppText.Common.NO_CONTENT) {
    AppCard(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(horizontal = AppUiTokens.CardPadding, vertical = 24.dp)) {
        BasicComponent(title = message, summary = AppText.Common.REFRESH_LATER_HINT,
            insideMargin = NoPagePadding, startAction = {
                PreferenceIcon(MiuixIcons.Glass.Info, MiuixTheme.colorScheme.onSurfaceVariantSummary)
            })
    }
}
