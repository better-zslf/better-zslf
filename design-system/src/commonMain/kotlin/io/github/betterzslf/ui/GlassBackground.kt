package io.github.betterzslf.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.glass.GlassScrollableTabRow
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.glassPanel
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.material.GlassStyles
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Inline controls must never sample the shell's capture of the page they are drawn into. */
val LocalGlassBackdrop = compositionLocalOf<Backdrop?> { null }

/** Only the stationary underlay is recorded. Scrolling moves each lens over the same light field. */
@Composable
fun AppGlassBackground(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val scheme = MiuixTheme.colorScheme
    val surface = scheme.surface
    val primary = scheme.primary
    val dark = appDarkSurface()
    val backdrop = if (isRuntimeShaderSupported()) rememberLayerBackdrop() else null
    val capture = if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier
    Box(modifier) {
        Box(Modifier.matchParentSize().then(capture).drawWithCache {
            val side = size.minDimension.coerceAtLeast(1f)
            fun glow(color: Color, x: Float, y: Float, radius: Float) = Brush.radialGradient(
                listOf(color, color.copy(alpha = 0f)), Offset(x * size.width, y * size.height), side * radius,
            )
            val sky = glow(primary.copy(alpha = if (dark) 0.27f else 0.21f), 0.94f, 0.08f, 0.83f)
            val aqua = glow(Color(0xFF34C9C1).copy(alpha = if (dark) 0.15f else 0.16f), -0.06f, 0.49f, 0.72f)
            val iris = glow(Color(0xFF9477F0).copy(alpha = if (dark) 0.22f else 0.15f), 0.85f, 0.94f, 0.90f)
            onDrawBehind {
                drawRect(surface)
                drawRect(sky)
                drawRect(aqua)
                drawRect(iris)
            }
        })
        CompositionLocalProvider(
            LocalGlassBackdrop provides backdrop,
            // Standalone routes have no navigation host to provide a separate overlay capture.
            LocalPageBackdrop provides (LocalPageBackdrop.current ?: backdrop),
            content = content,
        )
    }
}

@Composable
fun Modifier.appGlassSurface(
    radius: Dp = AppUiTokens.CardRadius,
    elevated: Boolean = false,
    fallbackColor: Color = MiuixTheme.colorScheme.surfaceContainer,
): Modifier {
    val dark = appDarkSurface()
    val shape = remember(radius) { GlassShape(radius) }
    val backdrop = LocalGlassBackdrop.current
    return glassPanel(
        backdrop = backdrop,
        shape = shape,
        style = if (dark) GlassStyles.CommonMediumRegularDark else GlassStyles.CommonMediumRegularLowLight,
        material = appBarGlassMaterial(dark),
        stroke = appGlassStroke(dark),
        shadow = if (elevated) AppGlassPanelShadow else null,
        // Miuix's edge-refraction shader currently uses a SkSL array initializer that
        // Skia rejects on the desktop preview backend. Keep the actual Miuix glass
        // pipeline (backdrop blur, material layers, bloom stroke and shadow) while
        // disabling only that optional refraction pass; Android still gets the same
        // liquid-glass surface without making the preview crash.
        shading = false,
        fallback = Modifier.appSquircleClip(radius).background(fallbackColor),
    )
}

/** The same independent underlay is safe for inline tabs, even inside a scrolling page. */
@Composable
fun AppScrollableTabs(
    tabs: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    minTabWidth: Dp,
    modifier: Modifier = Modifier,
) {
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    GlassScrollableTabRow(
        tabs = tabs, selectedIndex = selectedIndex, onSelect = onSelect,
        backdrop = LocalGlassBackdrop.current, modifier = modifier.fillMaxWidth(),
        height = maxOf(52.dp, 34.dp * scale + 16.dp), minTabWidth = minTabWidth,
        material = appBarGlassMaterial(), shadow = null,
    )
}
