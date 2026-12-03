package io.github.betterzslf.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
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
import androidx.compose.ui.unit.sp
import io.github.betterzslf.core.text.AppText
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType

private val NoPagePadding = PaddingValues(0.dp)

/** The shell's measured floating navigation, excluding already-applied system insets. */
val LocalNavigationOverlayPadding = compositionLocalOf { NoPagePadding }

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
    PageToolbar(title, onBack, actions, Modifier.padding(horizontal = AppUiTokens.PagePadding))
}) { content(NoPagePadding) }

/** A page with no fixed toolbar. Its large heading belongs inside its one scroll container. */
@Composable
fun ScrollingPage(content: @Composable () -> Unit) = PageFrame(content = content)

@Composable
private fun PageFrame(toolbar: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
    // Keep an overlay host for dialogs and popups, and keep page content out of system insets.
    Scaffold(containerColor = MiuixTheme.colorScheme.surface, contentWindowInsets = WindowInsets(0, 0, 0, 0)) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            toolbar()
            Box(Modifier.fillMaxWidth().weight(1f).clipToBounds()) { content() }
        }
    }
}

/** A screen whose first content item is its heading, such as the date and greeting on Home. */
@Composable
fun PageBody(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface)
        .windowInsetsPadding(WindowInsets.safeDrawing).clipToBounds()) { content() }
}

/** A regular list item, not a sticky header. The list supplies the horizontal page gutter. */
fun LazyListScope.pageHeading(title: String, actions: @Composable RowScope.() -> Unit = {}) {
    item(key = "page-heading", contentType = "page-heading") { PageToolbar(title, onBack = null, actions = actions) }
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
            if (onBack != null) {
                IconButton(onClick = onBack, minWidth = AppUiTokens.TouchTarget, minHeight = AppUiTokens.TouchTarget) {
                    Icon(BackChevron, contentDescription = AppText.Common.BACK, tint = MiuixTheme.colorScheme.onSurface)
                }
            }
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
    LazyColumn(
        modifier = Modifier.fillMaxSize().consumeWindowInsets(padding),
        contentPadding = pageContentPadding(padding, headingInList = title != null),
        verticalArrangement = Arrangement.spacedBy(AppUiTokens.Gap),
    ) {
        if (title != null) pageHeading(title, actions)
        content()
    }
}

@Composable
fun SectionCard(title: String, summary: String = "", onClick: (() -> Unit)? = null) {
    AppCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = AppUiTokens.CardRadius,
        insideMargin = PaddingValues(AppUiTokens.CardPadding),
        onClick = onClick,
        sheen = onClick != null,
        pressFeedbackType = if (onClick != null) PressFeedbackType.Sink else PressFeedbackType.None,
        showIndication = onClick != null,
    ) {
        Text(title, style = MiuixTheme.textStyles.title4)
        if (summary.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(summary, fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
    }
}

@Composable
fun EmptyCard(message: String = AppText.Common.NO_CONTENT) {
    AppCard(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(horizontal = AppUiTokens.CardPadding, vertical = 24.dp)) {
        Text(message, style = MiuixTheme.textStyles.title4)
        Spacer(Modifier.height(6.dp))
        Text(AppText.Common.REFRESH_LATER_HINT, fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
    }
}
