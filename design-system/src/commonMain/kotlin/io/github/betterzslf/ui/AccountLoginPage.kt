package io.github.betterzslf.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyColumn
import top.yukonga.miuix.kmp.basic.verticalScrollBar
import top.yukonga.miuix.kmp.utils.overScrollVertical
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Widest reading column for an account-entry page: the 390dp phone layout plus breathing room.
 * The form stays one centered column on a tablet or in the desktop preview instead of stretching
 * two short fields across the whole window.
 */
private val AccountLoginColumnWidth = 440.dp

/** The brand block stays compact so the first field is still visible without scrolling on a phone. */
private val AccountLoginBrandSize = 72.dp

/**
 * The shared visual template for campus and academic sign-in.
 *
 * One page shape, not two: a fixed, small [Screen] toolbar that keeps Back in reach, one centered
 * brand block (mark plus the caller's subtitle), and exactly one scroll container for the caller's
 * form items. Title and subtitle arrive as already-resolved copy, so the template owns no text of
 * its own and no localization decision — it never invents a heading, a hint or a text key.
 *
 * Safe areas are handled here once. The [Screen] frame keeps the page out of the system bars and
 * cutouts; the scroll container additionally reserves the IME inset so a focused field is never
 * hidden behind the keyboard; and the bottom content padding still clears a floating navigation
 * overlay when the host publishes one.
 *
 * This is presentation only. It creates no controller, coroutine, session, credential or network
 * call, accepts no route or NavKey, and forwards no input value anywhere.
 */
@Composable
fun AccountLoginPage(
    title: String,
    subtitle: String,
    onBack: (() -> Unit)?,
    content: LazyListScope.() -> Unit,
) {
    Screen(title, onBack) { padding ->
        Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
            val state = rememberLazyListState()
            LazyColumn(
                state = state, overscrollEffect = null,
                modifier = Modifier.widthIn(max = AccountLoginColumnWidth).fillMaxSize()
                    .verticalScrollBar(state).overScrollVertical(),
                contentPadding = pageContentPadding(padding),
                verticalArrangement = Arrangement.spacedBy(AppUiTokens.Gap),
            ) {
                item(key = "account-entry-brand", contentType = "account-entry-brand") {
                    AccountLoginBrand(subtitle)
                }
                content()
            }
        }
    }
}

/** The centered brand mark and the caller's one-line subtitle; no other copy belongs here. */
@Composable
private fun AccountLoginBrand(subtitle: String) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AppUiTokens.Gap),
    ) {
        AppBrandMark(size = AccountLoginBrandSize)
        if (subtitle.isNotBlank()) {
            Text(
                subtitle,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
