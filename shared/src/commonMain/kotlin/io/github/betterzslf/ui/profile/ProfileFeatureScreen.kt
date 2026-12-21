package io.github.betterzslf.ui.profile

import io.github.betterzslf.core.text.AppText
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import io.github.betterzslf.ui.PreferenceIcon
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.icon.glass.*
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.memory.MemoryCache
import coil3.request.*
import io.github.betterzslf.AppGraph
import io.github.betterzslf.Route
import io.github.betterzslf.feature.profile.*
import io.github.betterzslf.feature.runui.ApiRunReadSource
import io.github.betterzslf.feature.runui.RunReadOutcome
import io.github.betterzslf.feature.runui.RunRows
import io.github.betterzslf.feature.runui.RunRecordItem
import io.github.betterzslf.feature.schedule.scheduleCoursesForWeek
import io.github.betterzslf.ui.AppUiTokens
import io.github.betterzslf.ui.ConfirmDialog
import io.github.betterzslf.ui.InfoBanner
import io.github.betterzslf.ui.MetricStrip
import io.github.betterzslf.ui.PageList
import io.github.betterzslf.ui.ScrollingPage
import io.github.betterzslf.ui.SectionCard
import io.github.betterzslf.ui.SectionTitle
import io.github.betterzslf.ui.UiMetric
import io.github.betterzslf.ui.UiTone
import io.github.betterzslf.ui.SessionEpochReadFence
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import io.github.betterzslf.ui.AppCard

/** Shared Android/iOS/JVM Miuix profile. Avatar decoding never receives a network URL. */
@Composable
fun ProfileFeatureScreen(graph: AppGraph, open: (Route) -> Unit) {
    val session by graph.sessions.session.collectAsState()
    val epoch by graph.sessions.revision.collectAsState()
    if (session == null) {
        ScrollingPage {
            PageList(title = AppText.Navigation.PROFILE) {
                item {
                    SectionCard(AppText.Auth.ENTRY_CAMPUS_TITLE,
                        if (graph.campusRestoring) AppText.Auth.RESTORING_CAMPUS_LOGIN
                        else graph.campusRestoreNotice ?: AppText.Profile.LOG_IN_TO_LOAD_PROFILE_HINT,
                        onClick = { open(Route.Page("campuslogin", title = AppText.Auth.ENTRY_CAMPUS_TITLE)) })
                }
                item {
                    SectionCard(AppText.Settings.SETTINGS_TITLE, AppText.Settings.THEME_RUN_PREFERENCES_AND_LOCAL_DATA_SUMMARY,
                        onClick = { open(Route.Page("settings", title = AppText.Settings.SETTINGS_TITLE)) })
                }
            }
        }
    } else key(graph, epoch) {
        ProfileOwnerScreen(graph, epoch, open)
    }
}

@Composable
private fun ProfileOwnerScreen(graph: AppGraph, epoch: Long, open: (Route) -> Unit) {
    val context = LocalPlatformContext.current
    val scope = rememberCoroutineScope()
    // New PUBLIC client owned by this page/session, never graph.api or its engine.
    val avatars = remember(graph) { AvatarByteRepository(graph.platform.httpClient()) }
    val imageLoader = remember(context) {
        ImageLoader.Builder(context)
            .memoryCache { MemoryCache.Builder().maxSizeBytes(4L * 1024 * 1024).build() }
            .diskCache(null)
            .build()
    }
    val resources = remember(imageLoader, avatars) { ProfilePageResources(imageLoader, avatars) }
    val controller = remember(graph, avatars, scope) { ProfileController(graph.repositories.profile, graph.sessions.session, avatars, scope,
        sessionRevision = graph.sessions.revision) }
    val observed by controller.state.collectAsState()
    val state = if (observed.hasSession) controller.visibleState() else observed
    var logout by remember { mutableStateOf(false) }
    var detailsExpanded by remember { mutableStateOf(false) }
    DisposableEffect(controller, resources) {
        onDispose { controller.close(); resources.close() }
    }
    // Explicit page read, once on entry; no per-resume reload and no automatic image retry.
    LaunchedEffect(controller) { controller.refresh() }
    ScrollingPage {
        PageList(title = AppText.Navigation.PROFILE, actions = {
            IconButton(onClick = controller::refresh, enabled = !state.loading,
                minHeight = AppUiTokens.TouchTarget, minWidth = AppUiTokens.TouchTarget) {
                Icon(MiuixIcons.Refresh, contentDescription = AppText.Common.REFRESH,
                    tint = if (state.loading) MiuixTheme.colorScheme.onSurfaceVariantSummary else MiuixTheme.colorScheme.onSurface)
            }
        }) {
            item("identity") {
                AppCard(modifier = Modifier.fillMaxWidth(), cornerRadius = AppUiTokens.CardRadius,
                    insideMargin = PaddingValues(AppUiTokens.CardPadding)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        ProfileAvatar(state.avatar, imageLoader, controller)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(state.fields?.name ?: AppText.Profile.NAME_NOT_PROVIDED,
                                fontSize = 24.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(listOfNotNull(state.fields?.studentNumber, state.fields?.schoolName).joinToString(" · ")
                                .ifBlank { AppText.Common.NOT_PROVIDED }, fontSize = 13.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (state.avatar !is ProfileAvatarState.BytesReady) {
                                Text(avatarSummary(state.avatar), fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            }
                        }
                    }
                }
            }
            item("statistics") {
                // The scope was cut to four features, so the strip no longer measures community
                // activity (history was a browsing counter, not a run count). It now reads the
                // user's own run records once and reports real totals. Until that read finishes
                // both cells show "not provided" rather than an invented zero.
                val runs by produceState<RunReadOutcome<RunRows<RunRecordItem>>?>(null, graph, epoch) {
                    val owner = graph.sessions.session.value?.userId ?: return@produceState
                    val bound = ApiRunReadSource.capture(graph.api) ?: return@produceState
                    val fence = SessionEpochReadFence(epoch, { graph.sessions.revision.value },
                        { bound.isCurrentSession() })
                    try {
                        val result = fence.readCurrent { bound.records(owner) }
                        if (fence.isCurrent()) value = result
                    } finally { fence.close() }
                }
                val totals = remember(runs) { runTotals(runs) }
                MetricStrip(listOf(
                    UiMetric(totals?.let { runDistanceText(it.distance) } ?: AppText.Common.NOT_PROVIDED,
                        AppText.Profile.TOTAL_DISTANCE_LABEL),
                    UiMetric(totals?.count?.toString() ?: AppText.Common.NOT_PROVIDED,
                        AppText.Profile.RUN_RECORDS_LABEL),
                ), onClick = { open(Route.Page("runs", title = AppText.Navigation.CAMPUS_RUN)) })
            }
            if (state.loading) item("loading") {
                LinearProgressIndicator()
                TextButton(AppText.Profile.CANCEL_PROFILE_READ, onClick = controller::cancel, modifier = Modifier.fillMaxWidth())
            }
            if (state.cancelled) item("cancelled") {
                InfoBanner(AppText.Profile.REFRESH_TO_READ_AGAIN_NO_AUTO_RETRY_HINT,
                    title = AppText.Profile.PROFILE_READ_CANCELLED, tone = UiTone.Neutral)
            }
            state.fieldsIssue?.let { issue -> item("fields-issue") {
                InfoBanner(profileReadMessage(issue), title = AppText.Profile.PERSONAL_PROFILE_TITLE, tone = UiTone.Warning)
            } }
            state.statisticsIssue?.let { issue -> item("statistics-issue") {
                InfoBanner(profileReadMessage(issue), title = AppText.Profile.MY_FOOTPRINTS_TITLE, tone = UiTone.Warning)
            } }
            state.photoIssue?.let { issue -> item("photo-issue") {
                InfoBanner(AppText.Profile.avatarReadIssue(profileReadMessage(issue)), tone = UiTone.Neutral)
            } }
            // Keep the two frequently used app destinations above the longer account/help groups.
            // They stay reachable on a fresh 390dp-wide profile without scrolling under the pill.
            item("app-heading") { SectionTitle(AppText.App.ABOUT_TITLE) }
            item("app-actions") {
                AppCard(modifier = Modifier.fillMaxWidth(), cornerRadius = AppUiTokens.CardRadius) {
                    ArrowPreference(AppText.App.ABOUT_APP_TITLE,
                        insideMargin = AppUiTokens.PreferencePadding,
                        startAction = { PreferenceIcon(MiuixIcons.Glass.Info) },
                        onClick = { open(Route.Page("about", title = AppText.App.ABOUT_APP_TITLE)) })
                    ArrowPreference(AppText.Updates.VERSION_UPDATE_TITLE,
                        insideMargin = AppUiTokens.PreferencePadding, summary = graph.platform.versionName,
                        startAction = { PreferenceIcon(MiuixIcons.Glass.Download) },
                        onClick = { open(Route.Page("updates", title = AppText.Updates.VERSION_UPDATE_TITLE)) })
                }
            }
            item("account-heading") { SectionTitle(AppText.Profile.ACCOUNT_SECTION_TITLE) }
            item("account-actions") {
                AppCard(modifier = Modifier.fillMaxWidth(), cornerRadius = AppUiTokens.CardRadius) {
                    ArrowPreference(AppText.Settings.SETTINGS_TITLE,
                        insideMargin = AppUiTokens.PreferencePadding,
                        startAction = { PreferenceIcon(MiuixIcons.Glass.SettingsOutline) },
                        onClick = { open(Route.Page("settings", title = AppText.Settings.SETTINGS_TITLE)) })
                    ArrowPreference(AppText.Auth.CHANGE_PASSWORD_TITLE,
                        insideMargin = AppUiTokens.PreferencePadding,
                        startAction = { PreferenceIcon(MiuixIcons.Glass.LockOutline) },
                        onClick = { open(Route.Page("password", title = AppText.Auth.CHANGE_PASSWORD_TITLE)) })
                    ArrowPreference(AppText.Recovery.SMS_PASSWORD_RECOVERY_TITLE,
                        insideMargin = AppUiTokens.PreferencePadding,
                        startAction = { PreferenceIcon(MiuixIcons.Glass.Security) },
                        summary = AppText.Recovery.VERIFY_SMS_THEN_RESET_SCHOOL_PASSWORD_SUMMARY,
                        onClick = { open(Route.Page("resetpassword", title = AppText.Recovery.RECOVER_PASSWORD_TITLE)) })
                    ArrowPreference(AppText.Profile.PERSONAL_PROFILE_TITLE,
                        insideMargin = AppUiTokens.PreferencePadding,
                        startAction = { PreferenceIcon(MiuixIcons.Glass.Contacts) },
                        holdDownState = detailsExpanded, onClick = { detailsExpanded = !detailsExpanded })
                }
            }
            if (detailsExpanded) item("profile-details") {
                val fields = state.fields
                InfoBanner(AppText.Profile.personalFields(fields?.name ?: AppText.Common.NOT_PROVIDED,
                    fields?.schoolName ?: AppText.Common.NOT_PROVIDED, fields?.studentNumber ?: AppText.Common.NOT_PROVIDED,
                    fields?.account ?: AppText.Common.NOT_PROVIDED, fields?.identity ?: AppText.Common.NOT_PROVIDED,
                    fields?.gender ?: AppText.Common.NOT_PROVIDED), title = AppText.Profile.PERSONAL_PROFILE_TITLE, tone = UiTone.Neutral)
            }
            item("help-heading") { SectionTitle(AppText.App.AGREEMENTS_AND_HELP_SECTION_TITLE) }
            item("help-actions") {
                AppCard(modifier = Modifier.fillMaxWidth(), cornerRadius = AppUiTokens.CardRadius) {
                    listOf(
                        AppText.Document.USER_AGREEMENT to AppText.App.USER_AGREEMENT_DISPLAY_LABEL,
                        AppText.Document.PRIVACY_POLICY to AppText.App.PRIVACY_POLICY_DISPLAY_LABEL,
                        AppText.Document.USER_GUIDE to AppText.App.USER_GUIDE_DISPLAY_LABEL,
                    ).forEach { (documentId, title) ->
                        ArrowPreference(title,
                            insideMargin = AppUiTokens.PreferencePadding, startAction = {
                            PreferenceIcon(if (documentId == AppText.Document.PRIVACY_POLICY) MiuixIcons.Glass.PrivacySecurity
                                else MiuixIcons.Glass.BookOutline, MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        }, onClick = { open(Route.Page("document", documentId, title)) })
                    }
                    // Moved here from the removed Community tab, which was this entry's only host.
                    ArrowPreference(AppText.App.HELP_AND_FEEDBACK_SECTION_TITLE,
                        insideMargin = AppUiTokens.PreferencePadding, summary = AppText.App.GITHUB_FEEDBACK_SUMMARY,
                        startAction = { PreferenceIcon(MiuixIcons.Glass.FeedbackOutline, MiuixTheme.colorScheme.onSurfaceVariantSummary) },
                        onClick = { open(Route.Page("feedback", title = AppText.App.FEEDBACK_TITLE)) })
                }
            }
            item("logout") {
                TextButton(AppText.Auth.LOG_OUT, onClick = { logout = true }, modifier = Modifier.fillMaxWidth(),
                    minHeight = AppUiTokens.ButtonHeight, cornerRadius = AppUiTokens.ButtonRadius,
                    colors = ButtonDefaults.textButtonColors(textColor = MiuixTheme.colorScheme.error))
            }
        }
        ConfirmDialog(logout, AppText.Auth.LOG_OUT_CONFIRM_TITLE, AppText.Auth.LOG_OUT_LOCAL_SESSION_ONLY_HINT, { logout = false }) {
            controller.close(); resources.close()
            logout = false; graph.logout()
        }
    }
}

/** Idempotent even when logout is followed by composition disposal; never clears a global cache. */
private class ProfilePageResources(private val loader: ImageLoader, private val avatars: AvatarByteRepository) {
    private var closed = false
    fun close() {
        if (closed) return
        closed = true
        runCatching { loader.shutdown() }
        runCatching { loader.memoryCache?.clear() }
        runCatching { avatars.close() }
    }
}

@Composable
private fun ProfileAvatar(state: ProfileAvatarState, loader: ImageLoader, controller: ProfileController) {
    val context = LocalPlatformContext.current
    val image = (state as? ProfileAvatarState.BytesReady)?.image
    var decoded by remember(image) { mutableStateOf(false) }
    Box(Modifier.size(72.dp).clip(CircleShape).background(MiuixTheme.colorScheme.primary.copy(alpha = 0.10f)), contentAlignment = Alignment.Center) {
        if (image == null) Text(AppText.Profile.AVATAR_PLACEHOLDER_LABEL) else {
            val request = remember(image, context) {
                ImageRequest.Builder(context).data(image.encoded).size(256, 256)
                    .diskCachePolicy(CachePolicy.DISABLED).memoryCachePolicy(CachePolicy.ENABLED).build()
            }
            AsyncImage(model = request, imageLoader = loader, contentDescription = AppText.Profile.AVATAR_CONTENT_DESCRIPTION, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(), onSuccess = { decoded = true },
                onError = { loader.memoryCache?.clear(); controller.avatarDecodeFailed(image) })
        }
        if (state == ProfileAvatarState.Loading || image != null && !decoded) CircularProgressIndicator()
    }
}

/** Totals read from the user's own run records; null when the read failed or never started. */
internal data class RunTotals(val distance: Double, val count: Int)

/**
 * Reads the user-wide record list through the shared, already-audited decoder.
 *
 * The wire envelope is `userErrandTrackRecord`. An empty list is a real answer ("no runs yet"),
 * so it reports zero; only a failed read reports nothing. Conflating the two made a fresh account
 * look like a broken request.
 */
internal fun runTotals(result: RunReadOutcome<RunRows<RunRecordItem>>?): RunTotals? {
    val items = (result as? RunReadOutcome.Success)?.data?.items ?: return null
    val metres = items.sumOf { item ->
        item.distanceMeters?.takeIf { value -> value.isFinite() && value >= 0 } ?: 0.0
    }
    return RunTotals(distance = metres, count = items.size)
}

// String.format is JVM-only, so the decimal point is built by hand for the common source set.
private fun runDistanceText(metres: Double): String {
    if (!metres.isFinite() || metres < 0) return AppText.Common.NOT_PROVIDED
    if (metres < 1000) return "${metres.toLong()} m"
    val tenths = (metres / 100.0).toLong()
    return "${tenths / 10}.${tenths % 10} km"
}

private fun avatarSummary(state: ProfileAvatarState): String = when (state) {
    ProfileAvatarState.Unrequested -> AppText.Profile.AVATAR_NOT_REQUESTED
    ProfileAvatarState.Loading -> AppText.Profile.AVATAR_LOADING
    ProfileAvatarState.Empty -> AppText.Profile.NO_AVATAR
    ProfileAvatarState.Missing -> AppText.Profile.SERVER_AVATAR_DATA_MISSING
    is ProfileAvatarState.Failed -> avatarIssueMessage(state.issue)
    is ProfileAvatarState.BytesReady -> AppText.Profile.AVATAR_PAGE_MEMORY_ONLY_SUMMARY
}
