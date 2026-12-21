package io.github.betterzslf.ui.auth

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.icon.glass.Ok
import top.yukonga.miuix.kmp.icon.glass.Contacts
import top.yukonga.miuix.kmp.icon.glass.BookOutline
import androidx.compose.ui.semantics.Role
import io.github.betterzslf.ui.PreferenceIcon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.betterzslf.core.text.AppText
import io.github.betterzslf.ui.AppBrandMark
import io.github.betterzslf.ui.AppUiTokens
import io.github.betterzslf.ui.BackChevron
import io.github.betterzslf.ui.PrimaryAction
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import io.github.betterzslf.ui.appDarkSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme
import io.github.betterzslf.ui.AppCard
import io.github.betterzslf.ui.appSquircleClip

/**
 * Variable-height account rows keep their test tags, bound labels and secondary dorm action.
 * The bound check is decorative; the full state is also available in the summary.
 *
 * This content owns no graph, session, repository, API client, NavKey or route: it renders the
 * safe display booleans it is given and reports the nine typed intents back.
 */
@Composable
fun AuthChooserContent(
    display: AuthChooserDisplay,
    onEvent: (AuthLoginUiEvent) -> Unit,
    status: (@Composable () -> Unit)? = null,
) {
    val dispatch: (AuthLoginUiEvent) -> Unit = { onEvent(it) }
    val state = rememberLazyListState()
    Scaffold(containerColor = MiuixTheme.colorScheme.surface) { padding ->
        LazyColumn(
            state = state, overscrollEffect = null,
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)
                .wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = 440.dp).fillMaxWidth()
                .verticalScrollBar(state).overScrollVertical(),
            contentPadding = PaddingValues(start = AppUiTokens.PagePadding, end = AppUiTokens.PagePadding,
                top = 44.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(AppUiTokens.Gap),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item {
                Column(Modifier.fillMaxWidth().padding(bottom = 20.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    AppBrandMark()
                    Text(AppText.Auth.WELCOME_TITLE, fontSize = 28.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    Text(AppText.Auth.ENTRY_ENTRY_HINT, fontSize = 14.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        textAlign = TextAlign.Center)
                }
            }
            if (status != null) item("login-status") { status() }
            item {
                LoginEntryCard(
                    title = AppText.Auth.ENTRY_CAMPUS_TITLE,
                    subtitle = AppText.Auth.ENTRY_CAMPUS_SUBTITLE,
                    accent = MiuixTheme.colorScheme.primary,
                    icon = MiuixIcons.Glass.Contacts,
                    testTag = "entryCampus",
                    bound = display.campusBound,
                    onClick = { dispatch(AuthLoginUiEvent.CHOOSE_CAMPUS) },
                )
            }
            item {
                LoginEntryCard(
                    title = AppText.Auth.ENTRY_ACADEMIC_TITLE,
                    subtitle = AppText.Auth.ENTRY_ACADEMIC_SUBTITLE,
                    accent = if (appDarkSurface()) AppUiTokens.PositiveDark else AppUiTokens.Positive,
                    icon = MiuixIcons.Glass.BookOutline,
                    testTag = "entryAcademic",
                    bound = display.academicBound,
                    onClick = { dispatch(AuthLoginUiEvent.CHOOSE_ACADEMIC) },
                )
            }
            if (display.showDormLink) item {
                // Deliberately a plain text link, not a card: dorm network is optional and must
                // read as secondary to the two account cards above it. Miuix's TextButton paints a
                // filled container, which made this look like a third card, so the tap target is a
                // bare clickable text instead.
                Text(
                    AppText.Auth.ENTRY_DORM_LINK,
                    fontSize = 14.sp,
                    color = MiuixTheme.colorScheme.primary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .appSquircleClip(AppUiTokens.FieldRadius)
                        .clickable(role = Role.Button, onClick = { dispatch(AuthLoginUiEvent.CHOOSE_DORM) })
                        .heightIn(min = AppUiTokens.TouchTarget).wrapContentHeight()
                        .padding(vertical = 8.dp)
                        .testTag("entryDorm"),
                )
            }
            if (display.canEnter) item {
                // Only appears once something is actually usable, so the chooser never offers a way
                // into an app that would have nothing to show.
                PrimaryAction(
                    text = AppText.Auth.ENTER_APP,
                    modifier = Modifier.fillMaxWidth().padding(top = AppUiTokens.SectionGap).testTag("enterApp"),
                    onClick = { dispatch(AuthLoginUiEvent.ENTER_APP) },
                )
            }
            item {
                val colors = ButtonDefaults.textButtonColors(color = Color.Transparent,
                    textColor = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(AppText.App.USER_AGREEMENT_DISPLAY_LABEL, colors = colors,
                        minHeight = AppUiTokens.TouchTarget, textStyle = MiuixTheme.textStyles.footnote1,
                        onClick = { dispatch(AuthLoginUiEvent.USER_AGREEMENT) })
                    TextButton(AppText.App.PRIVACY_POLICY_DISPLAY_LABEL, colors = colors,
                        minHeight = AppUiTokens.TouchTarget, textStyle = MiuixTheme.textStyles.footnote1,
                        onClick = { dispatch(AuthLoginUiEvent.PRIVACY_POLICY) })
                }
            }
        }
    }
}

/** The entry card row: accent icon square, title/subtitle, and the bound check or chevron. */
@Composable
private fun LoginEntryCard(
    title: String,
    subtitle: String,
    accent: Color,
    icon: ImageVector,
    testTag: String,
    bound: Boolean,
    onClick: () -> Unit,
) {
    AppCard(
        modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp),
    ) {
        BasicComponent(
            modifier = Modifier.heightIn(min = 80.dp).testTag(testTag),
            title = title, summary = if (bound) subtitle + AppText.Auth.ENTRY_BOUND_SUFFIX else subtitle,
            role = Role.Button, onClick = onClick, insideMargin = PaddingValues(AppUiTokens.CardPadding),
            startAction = { PreferenceIcon(icon, accent) },
            endActions = {
                if (bound) Icon(MiuixIcons.Glass.Ok, contentDescription = null,
                    tint = if (appDarkSurface()) AppUiTokens.PositiveDark else AppUiTokens.Positive, modifier = Modifier.size(22.dp))
                else Icon(BackChevron, contentDescription = null, tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.size(18.dp).rotate(180f))
            },
        )
    }
}
