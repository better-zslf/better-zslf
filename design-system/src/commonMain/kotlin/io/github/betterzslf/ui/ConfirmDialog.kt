package io.github.betterzslf.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.betterzslf.core.text.AppText
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole

@Composable
fun ConfirmDialog(show: Boolean, title: String, summary: String, dismiss: () -> Unit, confirm: () -> Unit) {
    GlassDialog(show = show, title = title, summary = summary, onDismissRequest = dismiss,
        backdrop = LocalPageBackdrop.current, stroke = AppGlassTokens.SurfaceStroke, renderInRootScaffold = true) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GlassDialogButton(onClick = dismiss, modifier = Modifier.weight(1f)) { Text(AppText.Common.CANCEL) }
            GlassDialogButton(onClick = confirm, modifier = Modifier.weight(1f), role = GlassDialogButtonRole.Primary,
                colors = primaryActionColors()) { Text(AppText.Common.CONFIRM) }
        }
    }
}
