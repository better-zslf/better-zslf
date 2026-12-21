package io.github.betterzslf

import io.github.betterzslf.core.text.AppText
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.theme.MiuixTheme
import io.github.betterzslf.core.net.ApiClient
import io.github.betterzslf.core.net.ApiLoginOutcome
import io.github.betterzslf.core.net.ApiLoginIssue
import io.github.betterzslf.core.storage.SessionStore
import io.github.betterzslf.data.AppRepositories
import io.github.betterzslf.feature.settings.SettingsStore
import io.github.betterzslf.feature.schedule.createAcademicSource
import io.github.betterzslf.feature.schedule.runtime.ScheduleRuntime
import io.github.betterzslf.ui.schedule.ScheduleBindingPrompt
import io.github.betterzslf.ui.schedule.ScheduleRootPage
import io.github.betterzslf.ui.schedule.scheduleNativeOpenTarget
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.betterzslf.feature.runui.RunRuntime
import io.github.betterzslf.feature.update.GithubReleaseRepository
import io.github.betterzslf.platform.NativeAppUpdater
import io.github.betterzslf.platform.ScheduleNativeBridge
import io.github.betterzslf.platform.createScheduleNativeBridge
import io.github.betterzslf.platform.createNativeAppUpdater
import io.github.betterzslf.platform.createLocationTracker
import io.github.betterzslf.ui.run.RunTaskList
import io.github.betterzslf.ui.campusnet.CampusNetworkFeaturePage
import kotlin.time.Clock
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import io.github.betterzslf.composition.*
import io.github.betterzslf.navigation.ProductNavigation
import io.github.betterzslf.navigation.StandardNavigation
import io.github.betterzslf.navigation.rememberProductBackStack
import io.github.betterzslf.navigation.rememberProductRootBackStack
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Job
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import io.github.betterzslf.platform.PlatformServices
import io.github.betterzslf.platform.PlatformAppearance
import io.github.betterzslf.platform.createPlatformServices
import io.github.betterzslf.ui.*
import kotlinx.serialization.Serializable
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.*
import top.yukonga.miuix.kmp.nav.core.*
import top.yukonga.miuix.kmp.nav.transition.NavSwipeDirection
import top.yukonga.miuix.kmp.nav.transition.NavTransitions
import top.yukonga.miuix.kmp.theme.*
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassNavigationBar
import top.yukonga.miuix.kmp.glass.GlassNavigationItem
import top.yukonga.miuix.kmp.material.GlassStyles
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.icon.glass.HomeOutline
import top.yukonga.miuix.kmp.icon.glass.Weeks
import top.yukonga.miuix.kmp.icon.glass.Hotspot
import top.yukonga.miuix.kmp.icon.glass.GridView
import top.yukonga.miuix.kmp.icon.glass.Contacts

/**
 * Slot identifier for the single local timetable record.
 *
 * It is deliberately a constant rather than the campus user id: the academic system has its own
 * credentials, so the timetable must remain usable with no campus account at all. The value is
 * stable across installs and versions, which is what keeps an existing binding attributable.
 */
internal const val ScheduleSlotKey: String = "local-timetable"

class AppGraph internal constructor(
    val platform: PlatformServices,
    private val productComposition: ProductComposition,
    scheduleNativeFactory: () -> ScheduleNativeBridge,
    campusNowMillis: () -> Long,
) {
    constructor(
        platform: PlatformServices,
        productComposition: ProductComposition = StandardComposition,
        scheduleNativeFactory: () -> ScheduleNativeBridge = ::createScheduleNativeBridge,
    ) : this(platform, productComposition, scheduleNativeFactory, { Clock.System.now().toEpochMilliseconds() })

    val sessions = SessionStore(platform.storage)
    val settings = SettingsStore(platform.storage, allowDeveloperOptions = io.github.betterzslf.platform.isDeveloperBuild)
    private val http = platform.httpClient()
    val api = ApiClient(http, sessions, nowMillis = campusNowMillis)
    val repositories = AppRepositories(api, sessions)
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val runPreviewSource: io.github.betterzslf.feature.run.api.RunPreviewSource by lazy {
        io.github.betterzslf.composition.PublicRunPreviewSource(api, sessions, applicationScope)
    }
    val schedule = ScheduleRuntime(applicationScope, platform.storage, { createAcademicSource(platform.httpClient()) },
        native = scheduleNativeFactory())
    // The portal probe is the one request allowed to speak cleartext, and only to the gateway the
    // school hands us. It gets its own derived client: no campus token, no cookies, no logging.
    private var portalProbeInstance: io.github.betterzslf.feature.campusnet.KtorPortalProbe? = null
    val portalProbe: io.github.betterzslf.feature.campusnet.KtorPortalProbe
        get() = portalProbeInstance
            ?: io.github.betterzslf.feature.campusnet.KtorPortalProbe(platform.httpClient()).also { portalProbeInstance = it }
    // The cipher-negotiation handshake. Same cleartext allowlist as the probe: it only ever talks
    // to the two fixed carrier auth servers on port 7001 that the user's own network resolves.
    private var dormHandshakeInstance: io.github.betterzslf.feature.campusnet.KtorDormHandshake? = null
    val dormHandshake: io.github.betterzslf.feature.campusnet.KtorDormHandshake
        get() = dormHandshakeInstance
            ?: io.github.betterzslf.feature.campusnet.KtorDormHandshake(platform.httpClient()).also { dormHandshakeInstance = it }
    // The dialer's own transport: plain HTTP to the two fixed carrier servers, nothing else.
    private var dormTransportInstance: io.github.betterzslf.feature.campusnet.KtorDormTransport? = null
    val dormTransport: io.github.betterzslf.feature.campusnet.KtorDormTransport
        get() = dormTransportInstance
            ?: io.github.betterzslf.feature.campusnet.KtorDormTransport(platform.httpClient()).also { dormTransportInstance = it }
    /**
     * Records a live dorm session so a process that dies without signing out can be cleaned up on
     * the next start. Without it the account stays online server-side and the next attempt is
     * refused as "already signed in elsewhere".
     */
    val dormLogoutStore by lazy { io.github.betterzslf.feature.campusnet.DormLogoutStore(platform.storage) }
    init {
        // The timetable has its own slot and does not wait for a campus login. The academic system
        // authenticates with separate credentials, so gating timetable access on a campus session
        // made the academic entry unreachable for anyone who had not signed in to 掌上莲峰 first.
        applicationScope.launch {
            schedule.setOwner(ScheduleSlotKey)
            // A confirmed binding lives on disk; restore it before the shell decides whether the
            // timetable has anything to show, otherwise a restart looked like "never bound".
            schedule.reloadFromStorage()
            schedule.onForeground()
        }
    }
    fun onForeground() {
        restoreCampusLogin()
        applicationScope.launch { schedule.onForeground() }
    }

    internal var campusRestoring by mutableStateOf(false)
        private set
    internal var campusRestoreNotice by mutableStateOf<String?>(null)
        private set
    private var campusRestoreJob: Job? = null

    private fun restoreCampusLogin() {
        if (sessions.session.value != null || clearingLocalData || closing || campusRestoreJob != null) return
        if (api.isCacheOnly()) {
            campusRestoreNotice = AppText.Common.SCHOOL_CACHE_ONLY
            return
        }
        if (campusRestoreNotice == AppText.Common.SCHOOL_CACHE_ONLY) campusRestoreNotice = null
        if (!sessions.remembersLogin.value) return
        campusRestoring = true
        val restore = applicationScope.launch(start = CoroutineStart.LAZY) {
            val job = currentCoroutineContext()[Job]
            try {
                // Leave the session publication frame before claiming another login.
                yield()
                val outcome = api.loginWithRememberedCredentials()
                if (campusRestoreJob === job && !clearingLocalData && sessions.session.value == null) {
                    campusRestoreNotice = when (outcome) {
                        is ApiLoginOutcome.Rejected -> if (outcome.issue == ApiLoginIssue.MAINTENANCE) {
                            AppText.Common.SCHOOL_CACHE_ONLY
                        } else AppText.Auth.AUTO_LOGIN_REJECTED
                        is ApiLoginOutcome.Unknown -> AppText.Auth.AUTO_LOGIN_INCOMPLETE
                        else -> campusRestoreNotice
                    }
                }
            } finally {
                if (campusRestoreJob === job) {
                    campusRestoreJob = null
                    campusRestoring = false
                }
            }
        }
        campusRestoreJob = restore
        restore.start()
    }

    private fun watchCampusExpiry() {
        applicationScope.launch {
            sessions.session.collect { if (it == null) restoreCampusLogin() }
        }
    }

    internal fun stopCampusRestore() {
        val job = campusRestoreJob
        campusRestoreJob = null
        campusRestoring = false
        campusRestoreNotice = null
        job?.cancel()
    }

    internal fun forgetCampusLogin() {
        stopCampusRestore()
        if (runCatching { sessions.forgetRememberedLogin() }.isFailure) {
            storageNotice = AppText.Auth.FORGET_CAMPUS_LOGIN_FAILED
        } else if (storageNotice == AppText.Auth.FORGET_CAMPUS_LOGIN_FAILED) {
            clearStorageNotice()
        }
    }

    val productIdentity = productComposition.identity
    private fun publicRunPreferences() = publicRunPreferences(settings.settings.value, sessions.session.value)
    private fun publicRunPreferences(settings: io.github.betterzslf.feature.settings.AppSettings,
                                     session: io.github.betterzslf.core.model.Session?) = PublicRunPreferences(
        settings.metricUnits, settings.samplingSeconds,
        when (settings.theme) { "Light" -> PublicThemePreference.LIGHT; "Dark" -> PublicThemePreference.DARK; else -> PublicThemePreference.SYSTEM },
        io.github.betterzslf.platform.runMapProviderFor(session?.mapWebType), session?.mapToken, settings.skipImportWarning)
    private val runPreferences by lazy {
        combine(settings.settings, sessions.session) { settings, session -> publicRunPreferences(settings, session) }
            .stateIn(applicationScope, SharingStarted.Eagerly, publicRunPreferences())
    }
    private var contributionInstance: ApplicationContributions? by mutableStateOf(null)
    private val contributionShutdown = Mutex()
    private var closing = false
    var contributionRetirementFailed by mutableStateOf(false)
        private set
    // One explicit product owner per generation. No extension receives this graph.
    val contributions: ApplicationContributions
        get() {
            check(!closing && !contributionRetirementFailed) { "Application contributions are unavailable" }
            return contributionInstance ?: productComposition.create(applicationScope,
                PublicFeatureDependencies(runPreviewSource, runPreferences)).also { contribution ->
                require(contribution.services.all { contribution.navigation.accepts(it.target) }) { "Unregistered service target" }
                require(contribution.offlineEntry?.let { contribution.navigation.accepts(it.target) && contribution.navigation.isOffline(it.target) } != false) { "Invalid offline entry" }
                contributionInstance = contribution
            }
        }
    val navigation get() = contributions.navigation
    private suspend fun shutdownContributions() = contributionShutdown.withLock {
        contributionInstance?.shutdown()
    }
    private var runRuntimeInstance: RunRuntime? = null
    val runRuntime: RunRuntime
        get() {
            check(!closing && !clearingLocalData) { "Application runtime is unavailable" }
            return runRuntimeInstance ?: RunRuntime(applicationScope, platform.storage, repositories.run,
                createLocationTracker(), { Clock.System.now().toEpochMilliseconds() }, sessions.session,
                transportFactory = null, // Products retain explicit local real-GPS recording only.
                sessionRevision = sessions.revision,
            ).also { runRuntimeInstance = it }
        }
    // Public release traffic has its own client and never borrows school authentication.
    private var githubUpdatesInstance: GithubReleaseRepository? = null
    val githubUpdates: GithubReleaseRepository
        get() {
            check(!closing && !clearingLocalData) { "Application updater is unavailable" }
            return githubUpdatesInstance ?: GithubReleaseRepository(platform.httpClient(), productIdentity.updatePolicy).also { githubUpdatesInstance = it }
        }
    private var appUpdaterInstance: NativeAppUpdater? = null
    val appUpdater: NativeAppUpdater
        get() {
            check(!closing && !clearingLocalData) { "Application updater is unavailable" }
            return appUpdaterInstance ?: createNativeAppUpdater(productIdentity.updatePolicy).also { appUpdaterInstance = it }
        }
    private fun closeUpdateOwners(): Boolean {
        val nativeOk = runCatching { appUpdaterInstance?.close() }.isSuccess
        if (nativeOk) appUpdaterInstance = null
        val repositoryOk = runCatching { githubUpdatesInstance?.close() }.isSuccess
        if (repositoryOk) githubUpdatesInstance = null
        return nativeOk && repositoryOk
    }
    var clearingLocalData by mutableStateOf(false)
        private set
    var storageNotice by mutableStateOf<String?>(null)
        private set
    fun clearStorageNotice() { storageNotice = null }
    fun logout() {
        // Campus logout must NOT clear the timetable: the academic binding has its own credentials
        // and survives a campus session ending. Only an explicit local-data wipe removes it.
        stopCampusRestore()
        val sessionOk = runCatching { repositories.auth.logout() }.isSuccess
        if (!sessionOk) {
            storageNotice = AppText.App.SESSION_CLEANUP_FAILED_OLD_SESSION_MAY_REAPPEAR_HINT
        }
    }
    fun clearLocalData() {
        if (clearingLocalData || closing) return
        clearingLocalData = true
        stopCampusRestore()
        applicationScope.launch {
            var retiredProduct = false
            try {
                // Await all product owners BEFORE erasing storage. An unused contribution stays uninitialized.
                val productStopped = try { shutdownContributions(); true }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { false }
                if (!productStopped) {
                    contributionRetirementFailed = true
                    storageNotice = AppText.App.LOCAL_DATA_CLEAR_BLOCKED_BY_ACTIVITY_HINT
                    return@launch
                }
                retiredProduct = true
                contributionRetirementFailed = false
                // Native capture and ambiguous upload cleanup must also become quiescent.
                val stopped = try { runRuntimeInstance?.close(); true }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { false }
                if (!stopped) {
                    storageNotice = AppText.App.LOCAL_DATA_CLEAR_BLOCKED_BY_ACTIVITY_HINT
                    return@launch
                }
                if (!closeUpdateOwners()) {
                    storageNotice = AppText.App.LOCAL_DATA_CLEAR_BLOCKED_BY_UPDATE_HINT
                    return@launch
                }
                currentCoroutineContext().ensureActive()
                check(!closing) { "Application is closing" }
                val scheduleOk = schedule.clearForLogout()
                currentCoroutineContext().ensureActive()
                check(!closing) { "Application is closing" }
                val sessionOk = runCatching { sessions.clear() }.isSuccess
                val storageOk = runCatching { platform.storage.clear() }.isSuccess
                val settingsOk = settings.reset()
                runRuntimeInstance = null
                contributionInstance = null
                // Storage is empty now; re-arm the timetable slot so the academic entry still opens.
                schedule.setOwner(ScheduleSlotKey, force = true)
                storageNotice = if (scheduleOk && sessionOk && storageOk && settingsOk) null else AppText.App.PARTIAL_LOCAL_DATA_CLEAR_FAILED
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { storageNotice = AppText.App.PARTIAL_LOCAL_DATA_CLEAR_FAILED }
            finally {
                if (retiredProduct) contributionInstance = null
                clearingLocalData = false
            }
        }
    }
    private val closeMutex = Mutex()
    private val shutdownResult = CompletableDeferred<Unit>()
    init { watchCampusExpiry() }
    /** Native/UI disposal requests cleanup; tests/product hosts may await shutdown explicitly. */
    fun close() {
        if (closing) return
        closing = true
        applicationScope.cancel() // synchronously invalidates preview leases before asynchronous cleanup
        val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        cleanupScope.launch {
            try { shutdown() }
            catch (_: Exception) { storageNotice = AppText.App.LOCAL_DATA_CLEAR_BLOCKED_BY_ACTIVITY_HINT }
            finally { cleanupScope.cancel() }
        }
    }
    suspend fun shutdown(): Unit = withContext(NonCancellable) {
        closeMutex.withLock {
            if (!shutdownResult.isCompleted) {
                closing = true
                applicationScope.cancel()
                val results = listOf(
                    runCatching { shutdownContributions() },
                    runCatching { runRuntimeInstance?.close() },
                    runCatching { schedule.close() },
                    runCatching { check(closeUpdateOwners()) },
                    runCatching { portalProbeInstance?.close() },
                    runCatching { dormHandshakeInstance?.close() },
                    runCatching { dormTransportInstance?.close() },
                    runCatching { api.close() },
                    runCatching { http.close() },
                )
                val failure = results.firstNotNullOfOrNull { it.exceptionOrNull() }
                if (failure == null) shutdownResult.complete(Unit) else shutdownResult.completeExceptionally(failure)
            }
        }
        shutdownResult.await()
    }
}

@Serializable
sealed interface Route : NavKey {
    @Serializable data object Main : Route
    @Serializable data object Login : Route
    @Serializable data class TabRoot(val index: Int) : Route
    @Serializable data class Page(val kind: String, val id: String = "", val title: String = "") : Route
}

/** A route can be on a stack once; repeated taps never create duplicate keys. */
fun MutableList<NavKey>.pushUnique(route: NavKey, navigation: ProductNavigation = StandardNavigation) {
    if (!navigation.accepts(route)) return
    val existing = indexOf(route)
    if (existing >= 0) {
        while (lastIndex > existing) removeAt(lastIndex)
    } else add(route)
}

/** There is exactly one real root, never a hidden shell behind the login chooser. */
internal fun canonicalRootStack(stack: List<NavKey>, shellAdmitted: Boolean, navigation: ProductNavigation): List<NavKey> {
    val admitted = stack.filter(navigation::accepts)
    val pages = if (shellAdmitted) {
        admitted.filterNot { it == Route.Main || it == Route.Login || it is Route.TabRoot }
    } else {
        // Keep the currently visible offline path (including a password reset receipt), but don't
        // leave protected destinations underneath it for Back or a different account to reveal.
        admitted.takeLastWhile { it != Route.Main && it != Route.Login && it !is Route.TabRoot && navigation.isOffline(it) }
    }
    return listOf(if (shellAdmitted) Route.Main else Route.Login) + pages
}

private fun MutableList<NavKey>.replaceRootStack(routes: List<NavKey>) {
    if (size == routes.size && indices.all { this[it] == routes[it] }) return
    // Apply the whole change at once. NavDisplay must never observe an empty or partially migrated stack.
    Snapshot.withMutableSnapshot {
        clear()
        addAll(routes)
    }
}

/** Back may remove a destination, but not its base or a newer page replacing it. */
internal fun MutableList<NavKey>.popRootPage(expected: NavKey? = lastOrNull()): Boolean {
    if (size <= 1 || lastOrNull() != expected || expected == Route.Login || expected == Route.Main) return false
    removeAt(lastIndex)
    return true
}

fun MutableList<NavKey>.reconcileLoggedOutRoute(navigation: ProductNavigation = StandardNavigation) {
    replaceRootStack(canonicalRootStack(this, shellAdmitted = false, navigation))
}

/** Independent academic binding admits the shell without lending campus request authority. */
fun MutableList<NavKey>.reconcileShellAccess(
    hasCampusSession: Boolean,
    hasAcademicBinding: Boolean,
    navigation: ProductNavigation = StandardNavigation,
) {
    if (!hasCampusSession && !hasAcademicBinding) reconcileLoggedOutRoute(navigation)
    else replaceRootStack(canonicalRootStack(this, shellAdmitted = true, navigation))
}

@Composable
fun App(platform: PlatformServices = remember { createPlatformServices() }, graphProvider: (() -> AppGraph)? = null,
        productComposition: ProductComposition = StandardComposition) {
    var startupAttempt by remember { mutableIntStateOf(0) }
    val initialized = remember(platform, graphProvider, productComposition, startupAttempt) {
        runCatching { graphProvider?.invoke() ?: AppGraph(platform, productComposition) }
    }
    val graph = initialized.getOrNull()
    if (graph == null) {
        // §10.2: the startup-failure surface must use the same shared text styles as the normal
        // graph, otherwise the exception page silently falls back to library typography.
        MiuixTheme(controller = remember { ThemeController(ColorSchemeMode.System, lightColors = ardotLightColors(), darkColors = ardotDarkColors()) },
            textStyles = remember { ardotTextStyles() }) {
            Screen(AppText.App.LOCAL_DATA_TEMPORARILY_UNAVAILABLE_TITLE) { padding ->
                PageList(padding) {
                    item { SectionCard(AppText.App.SESSION_READ_FAILED_TITLE, AppText.App.UNLOCK_OR_RETRY_ORIGINAL_DATA_RETAINED_HINT) }
                    item { TextButton(AppText.Common.RETRY, onClick = { startupAttempt++ }) }
                }
            }
        }
        return
    }
    DisposableEffect(graph, graphProvider) { onDispose { if (graphProvider == null) graph.close() } }
    if (graph.clearingLocalData) {
        MiuixTheme(controller = remember { ThemeController(ColorSchemeMode.System, lightColors = ardotLightColors(), darkColors = ardotDarkColors()) },
            textStyles = remember { ardotTextStyles() }) {
            Screen(AppText.Settings.CLEARING_LOCAL_DATA) { padding ->
                PageList(padding) { item { CircularProgressIndicator() } }
            }
        }
        return
    }
    if (graph.contributionRetirementFailed) {
        MiuixTheme(controller = remember { ThemeController(ColorSchemeMode.System, lightColors = ardotLightColors(), darkColors = ardotDarkColors()) },
            textStyles = remember { ardotTextStyles() }) {
            Screen(AppText.App.LOCAL_DATA_NOTICE) { padding -> PageList(padding) {
                item { SectionCard(AppText.App.LOCAL_DATA_NOTICE, graph.storageNotice.orEmpty(), onClick = graph::clearLocalData) }
            } }
        }
        return
    }
    val session by graph.sessions.session.collectAsState()
    val sessionEpoch by graph.sessions.revision.collectAsState()
    // A confirmed academic binding is an independent way into the app: it has its own credentials
    // and must not require a campus login just to reach the timetable.
    val scheduleState by graph.schedule.state.collectAsState()
    val hasAcademicBinding = scheduleState.boundAccount != null
    val settings by graph.settings.settings.collectAsState()
    val mode = when (settings.theme) {
        "Light" -> if (settings.dynamicColor) ColorSchemeMode.MonetLight else ColorSchemeMode.Light
        "Dark" -> if (settings.dynamicColor) ColorSchemeMode.MonetDark else ColorSchemeMode.Dark
        else -> if (settings.dynamicColor) ColorSchemeMode.MonetSystem else ColorSchemeMode.System
    }
    val theme = remember(mode) { ThemeController(mode, lightColors = ardotLightColors(), darkColors = ardotDarkColors()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { graph.onForeground() }
    // Ardot 24:22 / P00 / P46: five tabs 首页/课表/校园网/服务/我的. v4 invalidates old
    // four-tab saved indices once, then retains all five stacks on recreation.
    val navigation = graph.navigation
    key(NavigationLayoutPolicy.SAVED_STATE_SCHEMA) {
    val root = rememberProductRootBackStack(navigation, session != null || hasAcademicBinding)
    val openRoot: (NavKey) -> Unit = { root.pushUnique(it, navigation) }
    // Keep tab navigation outside the login-gated subtree, including across a 401.
    var selected by rememberSaveable { mutableIntStateOf(0) }
    // Tab order: 0 首页 (landing), 1 课表, 2 校园网, 3 服务, 4 我的.
    val home = rememberProductBackStack(navigation, Route.TabRoot(0))
    val timetable = rememberProductBackStack(navigation, Route.TabRoot(1))
    val campusNetwork = rememberProductBackStack(navigation, Route.TabRoot(2))
    val services = rememberProductBackStack(navigation, Route.TabRoot(3))
    val profile = rememberProductBackStack(navigation, Route.TabRoot(4))
    val tabStacks = listOf(home, timetable, campusNetwork, services, profile)
    val nativeOpenRequest by graph.schedule.native.openRequests.collectAsState()
    LaunchedEffect(nativeOpenRequest, scheduleState) {
        val request = nativeOpenRequest ?: return@LaunchedEffect
        // Only the mounted app consumes the native intent. Campus authentication is unrelated.
        val target = scheduleNativeOpenTarget(graph.schedule.state.value, graph.schedule.ownerRevision,
            request, ScheduleSlotKey, Clock.System.now().toEpochMilliseconds())
        graph.schedule.native.consumeOpenRequest()
        if (target == null) return@LaunchedEffect
        target.detail?.let { graph.schedule.selectTerm(it.termId) }
        // The encoded selection retains its source term/week, not a guessed current-week course id.
        selected = 1
        root.replaceRootStack(listOf(Route.Main))
        timetable.clear()
        timetable.add(Route.TabRoot(1))
        target.detail?.let { detail ->
            timetable.pushUnique(Route.Page("scheduledetail", detail.encode(), AppText.Schedule.DETAILS_TITLE))
        }
    }
    var previousOwner by rememberSaveable { mutableStateOf(session?.userId) }
    LaunchedEffect(sessionEpoch, hasAcademicBinding) {
        val owner = session?.userId
        if (session != null && previousOwner != null && previousOwner != owner) {
            tabStacks.forEachIndexed { index, stack -> stack.clear(); stack.add(Route.TabRoot(index)) }
            selected = 0
            root.replaceRootStack(listOf(Route.Main))
        } else {
            root.reconcileShellAccess(session != null, hasAcademicBinding, navigation)
        }
        if (session != null) previousOwner = owner
    }
    MiuixTheme(controller = theme, textStyles = remember { ardotTextStyles() }) {
        PlatformAppearance(when (settings.theme) { "Dark" -> true; "Light" -> false; else -> null })
        // Only the visible screen's navigation owns Back. With a one-entry root, there is no
        // in-app predictive transition and Android handles leaving the task itself.
        val rootTop = root.lastOrNull()
        val closeRoot: () -> Unit = { root.popRootPage(rootTop) }
        NavDisplay(backStack = root, modifier = Modifier.fillMaxSize().clipToBounds(),
            onBack = closeRoot, transition = NavTransitions.MiuixDefault,
            effects = NavDisplayEffects(cornerClipRadius = 0.dp)) {
            entry<Route.Main> {
                // The timetable is usable without a campus session, so "signed in" is no longer the
                // only way in: a confirmed academic binding also unlocks the shell. Feature pages
                // that genuinely need a campus session still guard themselves.
                if (session != null || hasAcademicBinding) MainShell(graph, selected, { selected = it }, tabStacks,
                    onAccountRecovery = { root.pushUnique(Route.Page("resetpassword", title = AppText.Recovery.RECOVER_PASSWORD_TITLE)) })
            }
            entry<Route.Login>(transition = NavTransitions.None, swipeDismiss = NavSwipeDirection.None) {
                LoginScreen(graph, onDocument = { openRoot(Route.Page("document", it, it)) },
                    onEnter = {
                        // Authentication replaces the base; it never navigates to a second root.
                        if (root.lastOrNull() == Route.Login &&
                            (graph.sessions.session.value != null || graph.schedule.state.value.boundAccount != null)) {
                            root.replaceRootStack(listOf(Route.Main))
                        }
                    },
                    extraEntry = graph.contributions.offlineEntry,
                    onExtraEntry = openRoot,
                    onResetPassword = { openRoot(Route.Page("resetpassword", title = AppText.Recovery.RECOVER_PASSWORD_TITLE)) })
            }
            entry<Route.Page>(swipeDismiss = if (rootTop?.let(navigation::swipeDismiss) == false) NavSwipeDirection.None else NavSwipeDirection.LeftToRight) { page ->
                FeaturePage(graph, page, onOpen = openRoot, onBack = { root.popRootPage(page) })
            }
            navigation.registerEntries(this, openRoot, closeRoot)
        }
        if (session != null && root.lastOrNull() == Route.Main) {
            ScheduleBindingPrompt(graph) {
                selected = 1
                timetable.pushUnique(Route.Page("schedulebind", title = AppText.Schedule.BIND_TITLE))
            }
        }
    }
    }
}

private val BottomNavigationGap = 12.dp

@Composable
private fun MainShell(graph: AppGraph, selected: Int, onSelect: (Int) -> Unit, stacks: List<NavBackStack>, onAccountRecovery: () -> Unit) {
    val stack = NavigationLayoutPolicy.stackFor(stacks, selected)
    val activeTab = NavigationLayoutPolicy.tabIndex(selected)
    val navigation = graph.navigation
    val open: (NavKey) -> Unit = { route ->
        if (route is Route.Page && route.kind == "resetpassword") onAccountRecovery() else stack.pushUnique(route, navigation)
    }
    // Ardot 24:22: five tabs 首页/课表/校园网/服务/我的. 校园跑 moves into the 服务 directory
    // (P46) but its pages stay reachable through the third tab's stack.
    val titles = listOf(AppText.Navigation.HOME, AppText.Navigation.TIMETABLE, AppText.Navigation.CAMPUS_NETWORK,
        AppText.Navigation.SERVICES, AppText.Navigation.PROFILE)
    // MiuixIcons.Glass: the OS4 icon set ships with miuix-glass-icons. The regular set's
    // stroke weight is tuned for opaque cards; on a glass bar it reads heavy next to the material.
    val icons = listOf(MiuixIcons.Glass.HomeOutline, MiuixIcons.Glass.Weeks, MiuixIcons.Glass.Hotspot,
        MiuixIcons.Glass.GridView, MiuixIcons.Glass.Contacts)
    val onTabRoot = stack.lastOrNull() is Route.TabRoot
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val useRail = NavigationLayoutPolicy.useRail(maxWidth.value)
        val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
        val showBottomNavigation = NavigationLayoutPolicy.showBottomBar(onTabRoot, useRail, imeVisible)
        // Both the navigation pill and root-hosted overlays sample the pane, not each other.
        val barBackdrop = if (isRuntimeShaderSupported()) rememberLayerBackdrop() else null
        val glassItems = remember(icons, titles) {
            icons.indices.map { index -> GlassNavigationItem(icon = icons[index], label = titles[index]) }
        }
        val surface = MiuixTheme.colorScheme.surface
        // Keep the root and its captured page full-height. Applying the bottom system inset to the
        // Scaffold itself would shorten the gradient and leave a flat surface strip behind the
        // gesture handle. The inset belongs to the floating bar's outer box instead.
        val bottomSafeArea = if (showBottomNavigation) {
            WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Bottom)
        } else WindowInsets(0, 0, 0, 0)
        Scaffold(
            modifier = Modifier.background(surface),
            containerColor = surface,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            bottomBar = {
                if (showBottomNavigation) {
                    Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                        .windowInsetsPadding(bottomSafeArea)
                        .padding(horizontal = AppUiTokens.PagePadding, vertical = BottomNavigationGap)) {
                        GlassNavigationBar(
                            items = glassItems,
                            selectedIndex = activeTab,
                            onSelect = { index -> onSelect(NavigationLayoutPolicy.selectTab(selected, index)) },
                            backdrop = barBackdrop,
                            modifier = Modifier.fillMaxWidth(),
                            style = GlassStyles.CommonSmallRegular,
                            material = appBarGlassMaterial(),
                            stroke = AppGlassTokens.SurfaceStroke,
                            shadow = AppGlassFloatShadow,
                            selectedColor = MiuixTheme.colorScheme.primary,
                            unselectedColor = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.72f),
                            height = AppGlassTokens.NavigationHeight,
                            defaultWindowInsetsPadding = false,
                        )
                    }
                }
            },
        ) { navigationPadding ->
            // The bottom bar is an overlay; only scroll tails reserve its measured clearance.
            // navigationPadding includes the bar's outer system-safe box, so content consumes the
            // bottom system inset once and lists still receive the complete measured tail gap.
            // Keep this provider in every layout so hiding the bar never remounts the tab host.
            CompositionLocalProvider(LocalNavigationOverlayPadding provides navigationPadding,
                LocalPageBackdrop provides barBackdrop) {
                Row(Modifier.fillMaxSize().clipToBounds()) {
                    // Use a side-by-side rail, not the full-window floating rail which overlays the timetable.
                    if (useRail) AppGlassBackground(Modifier.fillMaxHeight()) {
                        NavigationRail(
                            modifier = Modifier.fillMaxHeight().appGlassSurface(radius = 0.dp),
                            color = androidx.compose.ui.graphics.Color.Transparent,
                            showDivider = false,
                            scrollState = rememberScrollState(),
                            defaultWindowInsetsPadding = true,
                        ) {
                            glassItems.forEachIndexed { index, item ->
                                NavigationRailItem(selected = activeTab == index,
                                    onClick = { onSelect(NavigationLayoutPolicy.selectTab(selected, index)) },
                                    icon = item.icon, label = titles[index])
                            }
                        }
                    }
                    // Record the pane and its base color, never the sampling bar itself.
                    val capture = if (barBackdrop == null) Modifier else Modifier.layerBackdrop(barBackdrop).background(surface)
                    val railConsumedInsets = if (useRail) WindowInsets.displayCutout.union(WindowInsets.navigationBars).only(WindowInsetsSides.Start)
                        else WindowInsets(0, 0, 0, 0)
                    Box(Modifier.weight(1f).fillMaxHeight()
                        // PageFrame/PageBody apply safeDrawing to their foreground content. Consume
                        // the same bottom inset here so the full-height glass backdrop remains
                        // visible while the list tail uses navigationPadding for overlay clearance.
                        .consumeWindowInsets(railConsumedInsets)
                        .consumeWindowInsets(bottomSafeArea)
                        .clipToBounds().then(capture)) {
                        val tabTop = stack.lastOrNull()
                        NavDisplay(backStack = stack, modifier = Modifier.fillMaxSize().clipToBounds(),
                            onBack = { if (stack.size > 1 && stack.lastOrNull() == tabTop && tabTop !is Route.TabRoot) stack.removeLastOrNull() }, transition = NavTransitions.MiuixDefault,
                            effects = NavDisplayEffects(cornerClipRadius = 0.dp)) {
                            entry<Route.TabRoot> { route ->
                                when (route.index) {
                                    0 -> HomePage(graph, open)
                                    1 -> ScheduleRootPage(graph, open)
                                    2 -> CampusNetworkFeaturePage(graph, onBack = null,
                                        onOpenDormSignIn = { open(Route.Page("dormnetwork", title = AppText.Auth.ENTRY_DORM_LINK)) })
                                    3 -> {
                                        val contribution = graph.contributions
                                        val directory = remember(contribution) { ServiceDirectory(contribution) }
                                        ServicesPage(directory.state) { event -> directory.routeFor(event)?.let(open) }
                                    }
                                    4 -> ProfileScreen(graph, open)
                                }
                            }
                            entry<Route.Page>(swipeDismiss = if (stack.lastOrNull()?.let(navigation::swipeDismiss) == false) NavSwipeDirection.None else NavSwipeDirection.LeftToRight) { route ->
                                FeaturePage(graph, route, open) { stack.removeLastOrNull() }
                            }
                            navigation.registerEntries(this, open, { stack.removeLastOrNull() })
                        }
                    }
                }
            }
        }
    }
}
