package io.github.betterzslf.ui.schedule

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.theme.MiuixTheme
import io.github.betterzslf.core.text.AppText
import io.github.betterzslf.ui.*
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.glass.GlassDialog

/** Displaying, skipping, or dismissing this prompt never authenticates. */
@Composable
fun ScheduleBindingPromptContent(visible: Boolean, onEvent: (ScheduleBindingUiEvent) -> Unit) {
    val dispatch: (ScheduleBindingUiEvent) -> Unit = { if (visible) onEvent(it) }
    GlassDialog(backdrop = LocalPageBackdrop.current, stroke = AppGlassTokens.SurfaceStroke,
        show = visible, title = AppText.Schedule.INTRO_TITLE, summary = AppText.Schedule.INTRO_BODY,
        onDismissRequest = { dispatch(ScheduleBindingUiEvent.PROMPT_DISMISS) }) {
        Column(verticalArrangement = Arrangement.spacedBy(AppUiTokens.Gap)) {
            InfoBanner(AppText.Schedule.SECURITY_HINT, tone = UiTone.Neutral)
            PrimaryAction(AppText.Schedule.BIND, onClick = { dispatch(ScheduleBindingUiEvent.PROMPT_BIND) })
            TextButton(AppText.Schedule.SKIP, onClick = { dispatch(ScheduleBindingUiEvent.PROMPT_SKIP) }, modifier = Modifier.fillMaxWidth())
        }
    }
}

/**
 * Full binding layout on the shared account-entry template, so the timetable's academic form and
 * the campus login form share one page shape.
 *
 * The two-step contract is unchanged and still visible as steps: test the connection first, then
 * confirm. It is expressed as ONE primary action whose label follows the reachable step
 * ([AppText.Schedule.TEST_CONNECTION] until the account is verified, [AppText.Schedule.CONFIRM_BINDING]
 * after), never as two competing buttons — and nothing here claims the account is signed in or
 * bound until runtime has actually confirmed the commit and the page has left.
 *
 * The product still owns both raw input slots and every operation capability: this content holds
 * no credential value, opens no session and starts no request. It reports the typed intents the
 * controls admit and nothing else.
 */
@Composable
fun ScheduleBindingPageContent(
    display: ScheduleBindingDisplay,
    controls: ScheduleBindingControls,
    onEvent: (ScheduleBindingUiEvent) -> Unit,
    accountField: @Composable () -> Unit,
    passwordField: @Composable () -> Unit,
) {
    val dispatch: (ScheduleBindingUiEvent) -> Unit = { if (controls.allows(it)) onEvent(it) }
    AccountLoginPage(
        title = if (display.updatingPassword) AppText.Schedule.UPDATE_CREDENTIALS else AppText.Schedule.BIND_TITLE,
        subtitle = AppText.Auth.ENTRY_ACADEMIC_SUBTITLE,
        onBack = if (controls.canBack) ({ dispatch(ScheduleBindingUiEvent.BACK) }) else null,
    ) {
        // Blocking reasons come first: they gate both steps below, so they read before the form.
        if (!display.hasSlot) item("binding-owner") { InfoBanner(AppText.Schedule.OWNER_REQUIRED, tone = UiTone.Warning) }
        if (display.storageFailure) item("binding-storage") { InfoBanner(AppText.Schedule.STORAGE_FAILURE, tone = UiTone.Warning) }
        item("binding-account") { accountField() }
        item("binding-password") { passwordField() }
        item("binding-security") {
            Text(AppText.Schedule.SECURITY_HINT, fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
        display.runtimeMessage?.let { message ->
            item("binding-runtime-message") {
                InfoBanner(message.text(), tone = if (message == ScheduleBindingMessage.SERVICE_CLOSED) UiTone.Neutral else UiTone.Warning)
            }
        }
        item("binding-status") {
            when {
                display.testing -> ScheduleProgress(AppText.Schedule.TESTING)
                display.saving -> ScheduleProgress(AppText.Common.SUBMITTING)
                controls.canConfirm -> InfoBanner(AppText.Schedule.VERIFY_PASSED,
                    title = AppText.Schedule.accountLabel(display.verifiedLabel), tone = UiTone.Positive)
                display.runtimeMessage != ScheduleBindingMessage.SERVICE_CLOSED -> InfoBanner(display.notice.text(), tone = display.notice.tone())
            }
        }
        item("binding-action") {
            // The confirm step owns the action from the moment runtime accepts the confirmation
            // too, so a save in progress never relabels itself back to "test".
            val confirming = controls.canConfirm || display.saving
            PrimaryAction(
                text = if (confirming) AppText.Schedule.CONFIRM_BINDING else AppText.Schedule.TEST_CONNECTION,
                enabled = !display.saving && (if (confirming) controls.canConfirm else controls.canVerify),
                modifier = Modifier.testTag(if (confirming) "bindingConfirm" else "bindingVerify"),
                onClick = { dispatch(if (confirming) ScheduleBindingUiEvent.CONFIRM else ScheduleBindingUiEvent.VERIFY) },
            )
        }
    }
}

/** A failed step must not read like a neutral hint; a stale input reads as a caution. */
private fun ScheduleBindingNotice.tone(): UiTone = when (this) {
    ScheduleBindingNotice.VERIFY_FAILED, ScheduleBindingNotice.SAVE_FAILED -> UiTone.Negative
    ScheduleBindingNotice.INPUT_CHANGED -> UiTone.Warning
    ScheduleBindingNotice.NOT_VERIFIED -> UiTone.Neutral
}
