package io.github.betterzslf.ui.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import io.github.betterzslf.core.text.AppText
import io.github.betterzslf.ui.AccountLoginPage
import io.github.betterzslf.ui.InfoBanner
import io.github.betterzslf.ui.PrimaryAction
import io.github.betterzslf.ui.UiTone
import top.yukonga.miuix.kmp.basic.TextButton

/** Layout and intents only. The product owns all input fields and the remember choice. */
@Composable
fun CampusLoginContent(
    display: CampusLoginDisplay,
    controls: CampusLoginControls,
    onEvent: (AuthLoginUiEvent) -> Unit,
    onExtraEntry: (String) -> Unit,
    accountField: @Composable () -> Unit,
    passwordField: @Composable () -> Unit,
    rememberChoice: @Composable () -> Unit = {},
) {
    AccountLoginPage(AppText.Auth.ENTRY_CAMPUS_TITLE, AppText.Auth.ENTRY_CAMPUS_SUBTITLE,
        onBack = { onEvent(AuthLoginUiEvent.BACK) }) {
        item("campus-account") { accountField() }
        item("campus-password") { passwordField() }
        item("campus-remember") { rememberChoice() }
        display.notice?.let { notice -> item("campus-notice") {
            InfoBanner(notice.message, title = notice.title, tone = UiTone.Warning)
        } }
        item("campus-submit") {
            PrimaryAction(
                text = if (display.busy) AppText.Auth.LOGGING_IN else AppText.Auth.LOG_IN,
                modifier = Modifier.testTag("loginButton"),
                enabled = !display.busy && controls.submitEnabled,
                onClick = { onEvent(AuthLoginUiEvent.SUBMIT) },
            )
        }
        if (controls.recoveryAvailable) item("campus-recovery") {
            TextButton(AppText.Recovery.RECOVER_PASSWORD_TITLE, onClick = { onEvent(AuthLoginUiEvent.RECOVER_PASSWORD) },
                modifier = Modifier.fillMaxWidth())
        }
        display.extraLabel?.let { label -> item("campus-extra") {
            TextButton(label, onClick = { onExtraEntry(display.extraKey) }, modifier = Modifier.fillMaxWidth())
        } }
        item("campus-agreements") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                TextButton(AppText.App.USER_AGREEMENT_DISPLAY_LABEL, onClick = { onEvent(AuthLoginUiEvent.USER_AGREEMENT) })
                TextButton(AppText.App.PRIVACY_POLICY_DISPLAY_LABEL, onClick = { onEvent(AuthLoginUiEvent.PRIVACY_POLICY) })
            }
        }
    }
}
