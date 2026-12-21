package io.github.betterzslf.feature.services.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import io.github.betterzslf.feature.services.presentation.*
import io.github.betterzslf.ui.*
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.glass.*
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Pure catalog content: no repositories, graph, navigation types, permissions or edition flags. */
@Composable
fun ServicesContent(state: ServicesUiState, onEvent: (ServicesEvent) -> Unit) {
    ScrollingPage {
        PageList(title = state.title) {
            item("services-intro") {
                Text(state.introduction, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    style = MiuixTheme.textStyles.body2, modifier = Modifier.padding(horizontal = 4.dp))
            }
            state.sections.forEach { section ->
                item("section:${section.id}:title") { SectionTitle(section.title) }
                item("section:${section.id}:entries") {
                    AppCard(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(vertical = 4.dp)) {
                        section.entries.forEach { entry ->
                            ArrowPreference(title = entry.title, summary = entry.summary,
                                enabled = entry.enabled,
                                insideMargin = PaddingValues(horizontal = AppUiTokens.CardPadding, vertical = 12.dp),
                                onClick = { state.eventFor(entry.id)?.let(onEvent) },
                                startAction = { PreferenceIcon(entry.symbol.vector(), entry.accent.color()) })
                        }
                    }
                }
            }
        }
    }
}

private fun ServiceSymbol.vector(): ImageVector = when (this) {
    ServiceSymbol.Activity -> MiuixIcons.Glass.OutdoorSports
    ServiceSymbol.Connection -> MiuixIcons.Glass.Hotspot
    ServiceSymbol.Book -> MiuixIcons.Glass.BookOutline
    ServiceSymbol.Clock -> MiuixIcons.Glass.ClockOutline
    ServiceSymbol.Download -> MiuixIcons.Glass.Download
    ServiceSymbol.Info -> MiuixIcons.Glass.Info
    ServiceSymbol.Temperature -> MiuixIcons.Glass.TemperatureConversion
    ServiceSymbol.Grid -> MiuixIcons.Glass.GridView
}

@Composable
private fun ServiceAccent.color(): Color {
    val colors = MiuixTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    return when (this) {
        ServiceAccent.Primary -> colors.primary
        ServiceAccent.Positive -> if (dark) AppUiTokens.PositiveDark else Color(0xFF15865B)
        ServiceAccent.Warning -> if (dark) AppUiTokens.WarningDark else Color(0xFFBC6206)
        ServiceAccent.Secondary -> if (dark) Color(0xFFAE9BFF) else Color(0xFF7052C8)
        ServiceAccent.Neutral -> colors.onSurfaceVariantSummary
    }
}
