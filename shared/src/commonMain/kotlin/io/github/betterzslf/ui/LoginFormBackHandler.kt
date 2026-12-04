package io.github.betterzslf.ui

import androidx.compose.runtime.Composable
import top.yukonga.miuix.kmp.nav.gesture.PredictiveBackHandler

/** The chooser's forms replace its content, not its navigation entry. Never slide that entry. */
@Composable
internal fun LoginFormBackHandler(onBack: () -> Unit) {
    PredictiveBackHandler(enabled = true, onProgress = { events -> events.collect { } },
        onCommit = onBack, onCancel = {})
}
