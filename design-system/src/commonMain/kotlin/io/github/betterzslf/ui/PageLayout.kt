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

/**
 * Common screen chrome. The toolbar and content occupy separate layout slots: neither the
 * toolbar nor a blur mask can cover the first list item, even during a fling. The content slot
 * receives residual padding for existing list/form callers; safe areas are already applied here.
 */
@Composable
fun Screen(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    // Scaffold still hosts Miuix dialogs and popups at full-screen size. The toolbar is part of
    // the body layout rather than Scaffold's overlapping topBar slot.
    Scaffold(containerColor = MiuixTheme.colorScheme.surface, contentWindowInsets = WindowInsets(0, 0, 0, 0)) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            PageToolbar(title, onBack, actions)
            Box(Modifier.fillMaxWidth().weight(1f).clipToBounds()) { content(NoPagePadding) }
        }
    }
}

/** A screen whose first content item is its heading, such as the date and greeting on Home. */
@Composable
fun PageBody(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface)
        .windowInsetsPadding(WindowInsets.safeDrawing).clipToBounds()) { content() }
}

@Composable
private fun PageToolbar(title: String, onBack: (() -> Unit)?, actions: @Composable RowScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = AppUiTokens.PagePadding)) {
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
): PaddingValues = PaddingValues(
    start = padding.calculateStartPadding(direction) + AppUiTokens.PagePadding,
    end = padding.calculateEndPadding(direction) + AppUiTokens.PagePadding,
    top = padding.calculateTopPadding() + AppUiTokens.Gap,
    bottom = maxOf(padding.calculateBottomPadding(), navigationOverlayInset) + AppUiTokens.SectionGap,
)

/** Also used by custom LazyColumns on a tab root, such as the campus network refresh list. */
@Composable
fun pageContentPadding(padding: PaddingValues): PaddingValues = pageContentPadding(
    padding, LocalLayoutDirection.current, LocalNavigationOverlayPadding.current.calculateBottomPadding(),
)

@Composable
fun PageList(padding: PaddingValues = NoPagePadding, content: LazyListScope.() -> Unit) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().consumeWindowInsets(padding),
        contentPadding = pageContentPadding(padding),
        verticalArrangement = Arrangement.spacedBy(AppUiTokens.Gap),
        content = content,
    )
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
