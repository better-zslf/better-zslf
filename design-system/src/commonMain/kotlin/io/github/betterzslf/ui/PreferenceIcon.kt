package io.github.betterzslf.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Decorative lead-in for a labelled preference. The row owns the only click and spoken label. */
@Composable
fun PreferenceIcon(icon: ImageVector, tint: Color = MiuixTheme.colorScheme.primary) {
    Box(Modifier.padding(end = 4.dp).size(36.dp).appSquircleClip(12.dp)
        .background(tint.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp), tint = tint)
    }
}
