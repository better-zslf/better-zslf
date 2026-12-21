package io.github.betterzslf.platform

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContextWrapper
import android.content.res.Configuration
import android.view.WindowInsetsController
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import io.github.betterzslf.core.storage.KeyValueStore
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp

object AndroidPlatform {
    internal lateinit var context: Context
    internal var versionName: String = "development"
    internal val debuggable: Boolean
        get() = ::context.isInitialized &&
            (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
    fun initialize(context: Context, versionName: String) {
        this.context = context.applicationContext
        LocationAndroidContext.initialize(context)
        this.versionName = versionName
    }
}

internal actual val isDeveloperBuild: Boolean get() = AndroidPlatform.debuggable

actual fun createPlatformServices(): PlatformServices = object : PlatformServices {
    override val storage: KeyValueStore = newAndroidEncryptedStore(AndroidPlatform.context)
    override val versionName: String = AndroidPlatform.versionName
    override val description: String = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
    override fun httpClient() = HttpClient(OkHttp)
    override fun openUrl(url: String) {
        val uri = Uri.parse(url)
        if (uri.scheme != "https") return
        runCatching {
            AndroidPlatform.context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /** Plain HTTP, but only to the allowlisted campus gateway the school itself returned. */
    override fun openPortalGateway(url: String): Boolean {
        if (!io.github.betterzslf.feature.campusnet.campusPortalAddressAllowed(url)) return false
        val uri = Uri.parse(url)
        return runCatching {
            AndroidPlatform.context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
    }

    override fun copyToClipboard(text: String): Boolean = runCatching {
        val manager = AndroidPlatform.context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return@runCatching false
        manager.setPrimaryClip(ClipData.newPlainText(AndroidPlatform.context.getString(android.R.string.ok), text))
        true
    }.getOrDefault(false)
}

@Composable
actual fun PlatformAppearance(dark: Boolean?) {
    val view = LocalView.current
    val systemDark = LocalConfiguration.current.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    val resolvedDark = dark ?: systemDark
    SideEffect {
        var context: Context = view.context
        while (context is ContextWrapper && context !is Activity) context = context.baseContext
        val window = (context as? Activity)?.window
        val flags = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window?.insetsController?.setSystemBarsAppearance(if (resolvedDark) 0 else flags, flags)
        window?.isNavigationBarContrastEnforced = false
    }
}

internal actual val supportsHtmlPanelImages: Boolean = true

@Composable
actual fun HtmlPanel(html: String, modifier: Modifier, onLoadState: (HtmlPanelLoadState) -> Unit) {
    // Changing HTML owns a new native document. A common retry also remounts this whole key group.
    key(html) {
        val callback = rememberUpdatedState(onLoadState)
        val renderer = remember { AndroidArticleRenderer { callback.value(it) } }
        DisposableEffect(renderer) { onDispose { renderer.invalidate() } }
        AndroidView(modifier = modifier, factory = renderer::createView,
            update = { renderer.render(it, html) }, onRelease = renderer::release)
    }
}

private const val ARTICLE_BASE_URL = "https://zslf.zsc.edu.cn/"

private class AndroidArticleRenderer(private var onLoadState: ((HtmlPanelLoadState) -> Unit)?) {
    private var ownedView: WebView? = null
    private var started = false
    private var failed = false
    private var disposed = false

    @SuppressLint("SetJavaScriptEnabled")
    fun createView(context: Context): WebView = WebView(context).apply {
        ownedView = this
        settings.javaScriptEnabled = false
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        // Protocol documents render the fetched HTML locally. Do not let embedded images/media
        // make independent requests via WebView, bypassing the campus transport's service hours.
        settings.blockNetworkLoads = true
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                // Only an intentional link tap may leave the offline viewer, never a document redirect.
                if (owns(view) && request.isForMainFrame && request.hasGesture() && request.method == "GET" && request.url.scheme == "https") {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, request.url)) }
                }
                return true
            }

            override fun onPageFinished(view: WebView, url: String?) {
                if (started && !failed && (url == ARTICLE_BASE_URL || url == "about:blank")) report(view, HtmlPanelLoadState.READY)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) reportFailure(view)
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                if (request.isForMainFrame) reportFailure(view)
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                reportFailure(view) // Only an owned, live document may notify its session.
                return true // Also consume late callbacks for an already disposed view.
            }
        }
    }

    fun render(view: WebView, html: String) {
        if (!owns(view) || started) return
        started = true
        report(view, HtmlPanelLoadState.LOADING)
        runCatching { view.loadDataWithBaseURL(ARTICLE_BASE_URL, articleDocument(html), "text/html", "UTF-8", null) }
            .onFailure { reportFailure(view) }
    }

    private fun owns(view: WebView) = !disposed && view === ownedView
    private fun report(view: WebView, state: HtmlPanelLoadState) {
        if (owns(view)) onLoadState?.invoke(state)
    }
    private fun reportFailure(view: WebView) {
        if (!owns(view)) return
        failed = true
        report(view, HtmlPanelLoadState.FAILED)
    }

    fun invalidate() { disposed = true; onLoadState = null }
    fun release(view: WebView) {
        if (view !== ownedView) return
        invalidate()
        ownedView = null
        view.stopLoading()
        view.webViewClient = ReleasedArticleClient
        view.tag = null
        view.destroy()
    }
}

/** A detached/destroyed view must not return WebViewClient's default false for a late renderer exit. */
private object ReleasedArticleClient : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean = true
}

private fun articleDocument(html: String) = """<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width,initial-scale=1"><meta name="color-scheme" content="light dark"><style>body{font:16px/1.8 sans-serif;padding:16px;overflow-wrap:anywhere}img,video,table{max-width:100%;height:auto}</style></head><body>$html</body></html>"""
