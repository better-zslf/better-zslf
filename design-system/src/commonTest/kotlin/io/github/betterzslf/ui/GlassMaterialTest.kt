package io.github.betterzslf.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import top.yukonga.miuix.kmp.material.GlassMaterials
import top.yukonga.miuix.kmp.material.GlassShadows

class GlassMaterialTest {
    @Test fun panelsAndBarsRetainAllMaterialLayersWithAShortBlur() {
        for (dark in listOf(false, true)) {
            val preset = GlassMaterials.puredThinGlass(dark)
            val body = glassBody(dark)
            assertEquals(8.dp, body.blurRadius)
            assertEquals(preset.first, body.first)
            assertEquals(preset.second, body.second)
            assertEquals(preset.third, body.third)
            assertTrue(body.second != null && body.third != null)
        }
    }

    @Test fun glassHasNeitherAnAdditiveBandNorDirectionalEdgeLights() {
        // Setting only the band colour to transparent would still draw both edge lights.
        assertNull(AppGlassTokens.SurfaceStroke)
    }

    @Test fun shadowsAreTheLibraryPresets() {
        // Float under the nav bar, Regular under panels. These are GlassShadow values, which carry
        // a dispersion term the plain Compose shadow has no equivalent for.
        assertEquals(24f, GlassShadows.Float.radius)
        assertEquals(64f, GlassShadows.Regular.radius)
        assertEquals(GlassShadows.Float, AppGlassFloatShadow)
        assertEquals(GlassShadows.Regular, AppGlassPanelShadow)
        assertTrue(GlassShadows.Float.dispersion > 0f)
    }

    @Test fun navigationBarKeepsRoomForBothIconAndLabel() {
        // The app deliberately measures a 64dp pill instead of the library's 54dp minimum.
        assertEquals(64.dp, AppGlassTokens.NavigationHeight)
        assertTrue(AppGlassTokens.NavigationHeight >= AppUiTokens.TouchTarget)
    }

    @Test fun handAuthoredCardMaterialStillMeetsTheContrastFloor() {
        // Cards sit on an opaque page, not over a backdrop, so they cannot use glassPanel and
        // are the one surface still authored by hand. These are the values that must not drift.
        val ratio = contrast(AppUiTokens.CardDarkRaised, AppUiTokens.BackgroundDark)
        assertTrue(ratio >= 1.25f, "dark card/page contrast was $ratio")
        assertTrue(contrast(AppGlassTokens.CardBorderLight, AppUiTokens.Card) > 1f)
        assertTrue(contrast(AppGlassTokens.CardBorderDark, AppUiTokens.CardDarkRaised) > 1f)
        assertTrue(AppGlassTokens.CardBorderLight != AppGlassTokens.CardBorderDark)
        assertTrue(AppGlassTokens.CardShadowDark >= AppGlassTokens.CardShadowLight)
        assertTrue(AppGlassTokens.CardShadowAlphaDark > AppGlassTokens.CardShadowAlphaLight)
    }

    @Test fun squircleCurvatureStaysInsideTheLibrarysClamp() {
        // Only governs the clips we still draw ourselves; miuix-glass carries its own smoothing.
        assertEquals(1.20f, AppGlassTokens.SquircleExtension)
        assertTrue(AppGlassTokens.SquircleExtension in 1f..2f)
        // Radii are layout tokens and were not part of the material migration.
        assertEquals(16.dp, AppUiTokens.CardRadius)
        assertEquals(30.dp, AppUiTokens.NavigationRadius)
    }

    @Test fun sheenStaysBelowTheTextAndOutOfTheContrastBudget() {
        // 6% white over the first line would quietly eat contrast; capped in alpha and height.
        assertTrue(AppGlassTokens.SheenAlpha <= 0.08f)
        assertTrue(AppGlassTokens.SheenHeight <= 32.dp)
        assertTrue(AppUiTokens.Card.luminance() > 0.9f)
    }

    private fun contrast(a: Color, b: Color): Float {
        val first = a.luminance()
        val second = b.luminance()
        return (maxOf(first, second) + 0.05f) / (minOf(first, second) + 0.05f)
    }
}
