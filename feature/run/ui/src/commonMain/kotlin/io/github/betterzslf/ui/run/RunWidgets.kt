package io.github.betterzslf.ui.run

import androidx.compose.animation.animateContentSize
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.glass.Download
import top.yukonga.miuix.kmp.icon.glass.OutdoorSports
import top.yukonga.miuix.kmp.icon.basic.ArrowRight
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.betterzslf.ui.*
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Run-page primitives use the same actual Miuix buttons/cards as the shared shell. */
@Composable
fun RunAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, primary: Boolean = false) {
    Button(onClick = onClick, modifier = modifier.heightIn(min = AppUiTokens.ButtonHeight), enabled = enabled,
        cornerRadius = AppUiTokens.ButtonRadius,
        // A primary run action uses the same central readable pairing as PrimaryAction (§3.3).
        colors = if (primary) primaryActionColors() else ButtonDefaults.buttonColors()) {
        // §4.1: no page-local 15sp tier; the shared action label is 16sp SemiBold.
        Text(text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun RunCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    AppCard(modifier = modifier.fillMaxWidth().animateContentSize(), cornerRadius = AppUiTokens.CardRadius,
        insideMargin = PaddingValues(AppUiTokens.CardPadding), content = content)
}

@Composable
fun RunStatus(text: String, tone: UiTone = UiTone.Neutral) {
    // §10.2: the status chip must resolve semantic colors for light AND dark, not hard-code the
    // light constants. Reuse the same dark-aware mapping the shared InfoBanner uses.
    val dark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val color = when (tone) {
        UiTone.Positive -> if (dark) AppUiTokens.PositiveDark else AppUiTokens.Positive
        UiTone.Warning -> if (dark) AppUiTokens.WarningDark else AppUiTokens.Warning
        UiTone.Negative -> if (dark) AppUiTokens.NegativeDark else AppUiTokens.Negative
        UiTone.Info -> MiuixTheme.colorScheme.primary
        UiTone.Neutral -> MiuixTheme.colorScheme.onSurfaceVariantSummary
    }
    Row(Modifier.appSquircleClip(20.dp).background(color.copy(alpha = 0.10f))
        .padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(6.dp).background(color, androidx.compose.foundation.shape.CircleShape))
        Text(text, style = MiuixTheme.textStyles.subtitle, color = MiuixTheme.colorScheme.onSurface)
    }
}

/** Debug/server fields stay reachable without becoming the primary page content. */
@Composable
fun RunDisclosure(title: String, content: @Composable ColumnScope.() -> Unit) {
    var expanded by remember(title) { mutableStateOf(false) }
    AppCard(modifier = Modifier.fillMaxWidth().animateContentSize(), insideMargin = PaddingValues(0.dp)) {
        BasicComponent(title = title, role = Role.Button, onClick = { expanded = !expanded },
            insideMargin = PaddingValues(AppUiTokens.CardPadding), endActions = {
                Icon(MiuixIcons.Basic.ArrowRight, contentDescription = null, tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.size(16.dp).rotate(if (expanded) -90f else 90f))
            })
        if (expanded) Column(Modifier.fillMaxWidth().padding(horizontal = AppUiTokens.CardPadding)
            .padding(bottom = AppUiTokens.CardPadding), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
fun RunMetricGrid(metrics: List<UiMetric>) {
    MetricStrip(metrics)
}

@Composable
internal fun RunFileGlyph() {
    val color = MiuixTheme.colorScheme.primary
    Box(Modifier.size(64.dp).background(color.copy(alpha = 0.08f), RoundedCornerShape(20.dp)), contentAlignment = Alignment.Center) {
        Icon(MiuixIcons.Glass.Download, contentDescription = null, tint = color, modifier = Modifier.size(34.dp))
    }
}

@Composable
fun RunEmpty(title: String, message: String, action: String? = null, onAction: (() -> Unit)? = null) {
    RunCard {
        Column(Modifier.fillMaxWidth().padding(vertical = 18.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PreferenceIcon(MiuixIcons.Glass.OutdoorSports)
            Text(title, style = MiuixTheme.textStyles.title3)
            Text(message, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            if (action != null && onAction != null) RunAction(action, onAction, primary = true)
        }
    }
}
