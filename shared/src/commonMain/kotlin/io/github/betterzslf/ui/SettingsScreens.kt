package io.github.betterzslf.ui

import io.github.betterzslf.core.text.AppText
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.github.betterzslf.AppGraph
import io.github.betterzslf.Route
import io.github.betterzslf.core.result.ApiError
import io.github.betterzslf.core.result.ApiResult
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalDensity
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.glass.GlassPopupDefaults
import top.yukonga.miuix.kmp.glass.GlassTabRow
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.glass.*
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal fun samplingChoices(current: Int): List<Int> = (listOf(10, 15, 30, 60) + current).distinct().sorted()

@Composable
fun SettingsScreen(graph: AppGraph, open: (Route) -> Unit, back: () -> Unit) {
    val settings by graph.settings.settings.collectAsState()
    val storageError by graph.settings.error.collectAsState()
    val remembersLogin by graph.sessions.remembersLogin.collectAsState()
    val session by graph.sessions.session.collectAsState()
    var clear by remember { mutableStateOf(false) }
    val modes = listOf("System", "Light", "Dark")
    val themeNames = listOf(AppText.Settings.FOLLOW_SYSTEM, AppText.Settings.LIGHT_THEME, AppText.Settings.DARK_THEME)
    val sampling = samplingChoices(settings.samplingSeconds)
    val popupVisuals = GlassPopupDefaults.visuals(stroke = AppGlassTokens.SurfaceStroke)
    Screen(AppText.Settings.SETTINGS_TITLE, back) { padding ->
        PageList(padding) {
            storageError?.let { error -> item { InfoBanner(error, title = AppText.App.LOCAL_DATA_NOTICE, tone = UiTone.Warning) } }
            item { SectionTitle(AppText.Settings.APPEARANCE_TITLE) }
            item { AppCard(modifier = Modifier.fillMaxWidth(), cornerRadius = AppUiTokens.CardRadius, insideMargin = PaddingValues(0.dp)) {
                val selected = modes.indexOf(settings.theme).coerceAtLeast(0)
                val selectMode: (Int) -> Unit = { index ->
                    modes.getOrNull(index)?.let { mode -> graph.settings.update { it.copy(theme = mode) } }
                }
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    if (maxWidth < 320.dp || LocalDensity.current.fontScale > 1.15f) {
                        GlassDropdownPreference(title = AppText.Settings.DARK_MODE_TITLE,
                            insideMargin = AppUiTokens.PreferencePadding, items = themeNames,
                            selectedIndex = selected, onSelectedIndexChange = selectMode, backdrop = LocalPageBackdrop.current,
                            visuals = popupVisuals)
                    } else {
                        Column(Modifier.fillMaxWidth().padding(AppUiTokens.CardPadding),
                            verticalArrangement = Arrangement.spacedBy(AppUiTokens.Gap)) {
                            Row(verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(MiuixIcons.Glass.Theme, contentDescription = null, modifier = Modifier.size(22.dp),
                                    tint = MiuixTheme.colorScheme.primary)
                                Text(AppText.Settings.DARK_MODE_TITLE, style = MiuixTheme.textStyles.body1)
                            }
                            GlassTabRow(
                                tabs = themeNames, selectedIndex = selected, onSelect = selectMode,
                                backdrop = LocalGlassBackdrop.current, height = 52.dp,
                                modifier = Modifier.fillMaxWidth(), stroke = AppGlassTokens.SurfaceStroke, shadow = null,
                            )
                        }
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(horizontal = AppUiTokens.CardPadding))
                SwitchPreference(title = AppText.Settings.DYNAMIC_COLOR_TITLE,
                    insideMargin = AppUiTokens.PreferencePadding, summary = AppText.Settings.SYSTEM_WALLPAPER_COLOR_HINT,
                    checked = settings.dynamicColor, onCheckedChange = { checked -> graph.settings.update { it.copy(dynamicColor = checked) } })
            } }
            item { SectionTitle(AppText.Navigation.CAMPUS_RUN) }
            item { AppCard(modifier = Modifier.fillMaxWidth(), cornerRadius = AppUiTokens.CardRadius, insideMargin = PaddingValues(0.dp)) {
                GlassDropdownPreference(backdrop = LocalPageBackdrop.current, visuals = popupVisuals,
                    insideMargin = AppUiTokens.PreferencePadding, title = AppText.Settings.LOCATION_SAMPLING_INTERVAL_TITLE,
                    items = sampling.map { AppText.Settings.samplingInterval(it) },
                    selectedIndex = sampling.indexOf(settings.samplingSeconds).coerceAtLeast(0),
                    onSelectedIndexChange = { index -> sampling.getOrNull(index)?.let { seconds -> graph.settings.update { it.copy(samplingSeconds = seconds) } } })
                HorizontalDivider(modifier = Modifier.padding(horizontal = AppUiTokens.CardPadding))
                GlassDropdownPreference(backdrop = LocalPageBackdrop.current, visuals = popupVisuals,
                    insideMargin = AppUiTokens.PreferencePadding, title = AppText.Settings.METRIC_UNITS_TITLE,
                    items = listOf(AppText.Settings.KILOMETERS_UNIT, AppText.Settings.MILES_UNIT),
                    selectedIndex = if (settings.metricUnits) 0 else 1,
                    onSelectedIndexChange = { index -> if (index in 0..1) graph.settings.update { it.copy(metricUnits = index == 0) } })
            } }
            item { SectionTitle(AppText.Settings.LOCAL_DATA_TITLE) }
            graph.storageNotice?.let { notice -> item { InfoBanner(notice, title = AppText.App.LOCAL_DATA_NOTICE, tone = UiTone.Warning) } }
            item { AppCard(modifier = Modifier.fillMaxWidth(), cornerRadius = AppUiTokens.CardRadius, insideMargin = PaddingValues(0.dp)) {
                if (remembersLogin || graph.storageNotice == AppText.Auth.FORGET_CAMPUS_LOGIN_FAILED) {
                    ArrowPreference(AppText.Auth.FORGET_CAMPUS_LOGIN,
                        insideMargin = AppUiTokens.PreferencePadding, summary = AppText.Auth.FORGET_CAMPUS_LOGIN_HINT,
                        startAction = { PreferenceIcon(MiuixIcons.Glass.LockOutline) }, onClick = graph::forgetCampusLogin)
                } else if (session != null) {
                    ArrowPreference(AppText.Auth.ENABLE_CAMPUS_AUTO_LOGIN,
                        insideMargin = AppUiTokens.PreferencePadding, summary = AppText.Auth.ENABLE_CAMPUS_AUTO_LOGIN_HINT,
                        startAction = { PreferenceIcon(MiuixIcons.Glass.LockOutline) },
                        onClick = { open(Route.Page("campuslogin", title = AppText.Auth.ENTRY_CAMPUS_TITLE)) })
                }
                ArrowPreference(title = if (graph.clearingLocalData) AppText.Settings.CLEARING_LOCAL_DATA else AppText.Settings.CLEAR_LOCAL_DATA,
                    insideMargin = AppUiTokens.PreferencePadding,
                    summary = AppText.Settings.CLEAR_DATA_STOPS_ACTIVITY_AND_LOGS_OUT_HINT,
                    startAction = { PreferenceIcon(MiuixIcons.Glass.Delete,
                        if (appDarkSurface()) AppUiTokens.NegativeDark else AppUiTokens.Negative) },
                    enabled = !graph.clearingLocalData, onClick = { if (!graph.clearingLocalData) clear = true })
            } }
            item { AppCard(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                ArrowPreference(AppText.Updates.CHECK_FOR_UPDATES,
                    insideMargin = AppUiTokens.PreferencePadding, startAction = { PreferenceIcon(MiuixIcons.Glass.Download) },
                    onClick = { open(Route.Page("updates", title = AppText.Updates.VERSION_UPDATE_TITLE)) })
                ArrowPreference(AppText.Settings.ABOUT_AND_VERSION_TITLE,
                    insideMargin = AppUiTokens.PreferencePadding, summary = graph.platform.versionName,
                    startAction = { PreferenceIcon(MiuixIcons.Glass.Info) },
                    onClick = { open(Route.Page("about", title = AppText.App.ABOUT_APP_TITLE)) })
            } }
            if (io.github.betterzslf.platform.isDeveloperBuild && settings.debugMode) item {
                AppCard(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                    ArrowPreference(AppText.DevTools.TITLE,
                        insideMargin = AppUiTokens.PreferencePadding, summary = AppText.DevTools.ENTRY_SUMMARY,
                        onClick = { open(Route.Page("devtools", title = AppText.DevTools.TITLE)) })
                }
            }
        }
        ConfirmDialog(clear, AppText.Settings.CLEAR_LOCAL_DATA_CONFIRM_TITLE, AppText.Settings.CLEAR_LOCAL_DATA_CONFIRM_DESCRIPTION, { clear = false }) {
            if (!graph.clearingLocalData) graph.clearLocalData()
            clear = false
        }
    }
}

fun passwordValidation(password: String, confirmation: String): String? = when {
    password.length < 8 -> AppText.Auth.NEW_PASSWORD_MINIMUM_LENGTH_ERROR
    !io.github.betterzslf.data.AuthRepository.isValidNewPassword(password) -> AppText.Auth.NEW_PASSWORD_COMPLEXITY_ERROR
    password != confirmation -> AppText.Auth.NEW_PASSWORD_CONFIRMATION_MISMATCH
    else -> null
}

@Composable
fun PasswordScreen(graph: AppGraph, back: () -> Unit) {
    val epoch by graph.sessions.revision.collectAsState()
    key(graph, epoch) { PasswordBody(graph, epoch, back) }
}

@Composable
private fun PasswordBody(graph: AppGraph, epoch: Long, back: () -> Unit) {
    val bound = remember(graph, epoch) { graph.repositories.auth.boundToCurrentSession() }
    val fence = remember(graph, epoch, bound) { SessionEpochReadFence(epoch, { graph.sessions.revision.value },
        { bound?.isBoundToCurrentSession == true }) }
    DisposableEffect(fence) { onDispose { fence.close() } }
    var old by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var maintenance by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }
    // S01: one shared reveal toggle for the matched set of password fields, using the same
    // in-field trailing icon as every other password form (48dp target, readable description).
    var passwordVisible by remember { mutableStateOf(false) }
    val transformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation()
    val reveal: @Composable () -> Unit = { PasswordVisibilityIcon(passwordVisible, { passwordVisible = !passwordVisible }) }
    val scope = rememberCoroutineScope()
    Screen(AppText.Auth.CHANGE_PASSWORD_TITLE, back) { padding ->
        PageList(padding) {
            item { InfoBanner(AppText.Auth.CHANGE_SCHOOL_PASSWORD_RELOGIN_HINT) }
            item { TextField(old, { old = it }, label = AppText.Auth.CURRENT_PASSWORD_FIELD, singleLine = true, enabled = !submitting,
                cornerRadius = AppUiTokens.FieldRadius, visualTransformation = transformation, trailingIcon = reveal,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth()) }
            item { TextField(new, { new = it }, label = AppText.Auth.NEW_PASSWORD_FIELD, singleLine = true, enabled = !submitting,
                cornerRadius = AppUiTokens.FieldRadius, visualTransformation = transformation, trailingIcon = reveal,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth()) }
            item { TextField(confirmation, { confirmation = it }, label = AppText.Auth.CONFIRM_NEW_PASSWORD_FIELD, singleLine = true, enabled = !submitting,
                cornerRadius = AppUiTokens.FieldRadius, visualTransformation = transformation, trailingIcon = reveal,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth()) }
            if (message.isNotBlank()) item { InfoBanner(message, title = AppText.Common.NOTICE_TITLE,
                tone = if (maintenance) UiTone.Neutral else UiTone.Warning) }
            item { PrimaryAction(text = if (submitting) AppText.Common.SUBMITTING else AppText.Auth.CHANGE_PASSWORD_TITLE,
                enabled = !submitting && old.isNotBlank(), onClick = {
                    if (!submitting) {
                        val error = passwordValidation(new, confirmation)
                        if (error != null) {
                            maintenance = false
                            message = error
                        } else confirming = true
                    }
                }) }
        }
        ConfirmDialog(confirming, AppText.Auth.CHANGE_SCHOOL_PASSWORD_CONFIRM_TITLE, AppText.Auth.PASSWORD_CHANGE_IMMEDIATE_EFFECT_HINT, { confirming = false }) {
            if (!submitting && fence.isCurrent() && bound != null) {
                confirming = false
                submitting = true
                val previousPassword = old
                val nextPassword = new
                scope.launch {
                    try {
                        // Capture the original bound repository; never retarget a new login at launch.
                        if (!fence.isCurrent()) return@launch
                        val result = bound.modifyPassword(previousPassword, nextPassword)
                        if (!fence.isCurrent()) return@launch
                        when (result) {
                            is ApiResult.Failure -> {
                                maintenance = result.error == ApiError.Maintenance
                                message = result.error.message
                            }
                            is ApiResult.Success -> { old = ""; new = ""; confirmation = ""; message = ""; maintenance = false }
                        }
                    } finally { submitting = false }
                }
            }
        }
    }
}
