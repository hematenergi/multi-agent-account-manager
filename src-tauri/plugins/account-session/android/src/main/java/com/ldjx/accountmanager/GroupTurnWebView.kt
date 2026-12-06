package com.ldjx.accountmanager

import android.app.Activity
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

internal data class GroupTurnSpec(
    val uuid: String,
    val entryUrl: String,
    val allowedHosts: List<String>,
    val proxyUrl: String?,
    val timezoneInitScript: String?,
)

/** Main-thread bridge for the single active group turn's profiled WebView. */
internal object GroupTurnWebViews {
    private const val EVAL_WATCHDOG_MS = 10_000L

    private data class Session(
        val spec: GroupTurnSpec,
        val view: WebView,
        var ready: Boolean = false,
        var committed: Boolean = false,
        var dead: Boolean = false,
    )

    private val uiHandler = Handler(Looper.getMainLooper())
    private val uiExecutor = Executor { uiHandler.post(it) }
    private val visibleOwners = mutableSetOf<Any>()
    private var session: Session? = null
    private var clearing = false

    // ProxyController affects every WebView in the process. Keep visible
    // account pages out until the group's clear callback has completed.
    fun acquireVisible(owner: Any): Boolean {
        if (session != null || clearing) return false
        visibleOwners.add(owner)
        return true
    }

    fun releaseVisible(owner: Any) {
        visibleOwners.remove(owner)
    }

    private fun allowed(spec: GroupTurnSpec, uri: Uri?): Boolean =
        AccountSessionCoordinator.hostMatchesAllowed(uri, spec.allowedHosts)

    fun ensure(activity: Activity, spec: GroupTurnSpec, cb: (Result<String>) -> Unit) {
        val proxy = spec.proxyUrl?.trim()?.trimEnd('/')?.takeIf(String::isNotEmpty)
        var view: WebView? = null
        try {
            check(session == null && !clearing && visibleOwners.isEmpty()) {
                "An Android WebView session or proxy change is already active"
            }
            check(allowed(spec, Uri.parse(spec.entryUrl))) { "Group WebView entry URL is not allowed" }
            check(WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                "System WebView does not support MULTI_PROFILE"
            }
            check(proxy == null || WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                "System WebView does not support the account proxy"
            }

            RecentAccountPages.clear()
            val created = WebView(MutableContextWrapper(activity.applicationContext))
            view = created
            WebViewCompat.setProfile(created, spec.uuid)
            check(WebViewCompat.getProfile(created).name == spec.uuid) {
                "Android WebView profile verification failed"
            }
            val cookies = WebViewCompat.getProfile(created).cookieManager
            cookies.setAcceptCookie(true)
            cookies.setAcceptThirdPartyCookies(created, true)
            created.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                javaScriptCanOpenWindowsAutomatically = false
                allowFileAccess = false
                allowContentAccess = false
                mediaPlaybackRequiresUserGesture = false
                useWideViewPort = true
                loadWithOverviewMode = true
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                userAgentString = userAgentString
                    .replace("; wv)", ")")
                    .replace(Regex("""Version/\d+(?:\.\d+)*\s+"""), "")
            }
            val active = Session(spec, created)
            created.webViewClient = client(active)
            val decor = activity.window.decorView as ViewGroup
            decor.addView(created, ViewGroup.LayoutParams(1, 1))
            created.visibility = View.INVISIBLE
            session = active

            if (proxy == null) {
                active.ready = true
                cb(Result.success(""))
            } else {
                val config = ProxyConfig.Builder()
                    .addProxyRule(proxy)
                    .addBypassRule("localhost")
                    .addBypassRule("127.0.0.1")
                    .addBypassRule("[::1]")
                    .addBypassRule("tauri.localhost")
                    .addBypassRule("*.localhost")
                    .build()
                ProxyController.getInstance().setProxyOverride(config, uiExecutor) {
                    if (session === active) {
                        active.ready = true
                        cb(Result.success(""))
                    } else {
                        cb(Result.failure(IllegalStateException("Group WebView was released during proxy setup")))
                    }
                }
            }
        } catch (failure: Throwable) {
            if (view != null) {
                if (session?.view === view) session = null
                destroy(view)
            }
            cb(Result.failure(failure))
        }
    }

    private fun client(active: Session) = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (request.isForMainFrame) return !allowed(active.spec, request.url)
            return request.url?.scheme?.lowercase() !in setOf("https", "about", "blob", "data")
        }

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            if (!request.isForMainFrame || allowed(active.spec, request.url)) return null
            return WebResourceResponse(
                "text/plain", "UTF-8", 403, "Forbidden", emptyMap(),
                ByteArrayInputStream(byteArrayOf()),
            )
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
            active.committed = false
            if (!allowed(active.spec, url?.let(Uri::parse))) view.stopLoading()
        }

        override fun onPageCommitVisible(view: WebView, url: String) {
            active.committed = allowed(active.spec, Uri.parse(url)) &&
                runCatching { WebViewCompat.getProfile(view).name == active.spec.uuid }.getOrDefault(false)
            if (!active.committed) {
                view.stopLoading()
                return
            }
            active.spec.timezoneInitScript?.takeIf(String::isNotBlank)?.let { script ->
                evaluate(active.spec.uuid, script) {}
            }
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            active.dead = true
            if (session === active) destroy(view)
            return true
        }
    }

    fun navigate(uuid: String, url: String): Result<Unit> = runCatching {
        val active = requireSession(uuid)
        check(allowed(active.spec, Uri.parse(url))) { "Group WebView navigation is not allowed" }
        active.committed = false
        active.view.loadUrl(url)
    }

    fun evaluate(uuid: String, script: String, cb: (Result<String>) -> Unit) {
        val active = session
        val url = currentUrl(uuid)
        if (url.isFailure || active == null) {
            cb(Result.failure(url.exceptionOrNull() ?: IllegalStateException("Group WebView unavailable")))
            return
        }
        // Navigation can commit between the UI-thread check and renderer execution.
        val guardedScript = "if (window.location.href === ${JSONObject.quote(url.getOrThrow())}) {\n$script\n}"
        val done = AtomicBoolean(false)
        val watchdog = Runnable {
            if (done.compareAndSet(false, true)) {
                cb(Result.failure(IllegalStateException("evaluateJavascript timed out")))
            }
        }
        uiHandler.postDelayed(watchdog, EVAL_WATCHDOG_MS)
        try {
            active.view.evaluateJavascript(guardedScript) { value ->
                if (done.compareAndSet(false, true)) {
                    uiHandler.removeCallbacks(watchdog)
                    cb(Result.success(value ?: "null"))
                }
            }
        } catch (failure: Throwable) {
            if (done.compareAndSet(false, true)) {
                uiHandler.removeCallbacks(watchdog)
                cb(Result.failure(failure))
            }
        }
    }

    fun currentUrl(uuid: String): Result<String> = runCatching {
        val active = requireSession(uuid)
        val url = active.view.url
        check(active.committed && url != null && allowed(active.spec, Uri.parse(url))) {
            "Group WebView has no committed, allowed HTTPS page"
        }
        url
    }

    fun release(uuid: String, cb: (Result<Unit>) -> Unit) {
        val active = session
        if (active?.spec?.uuid != uuid) {
            cb(Result.success(Unit))
            return
        }
        val proxyApplied = !active.spec.proxyUrl.isNullOrBlank()
        clearing = proxyApplied
        session = null
        if (!active.dead) destroy(active.view)
        try {
            if (proxyApplied) {
                ProxyController.getInstance().clearProxyOverride(uiExecutor) {
                    clearing = false
                    cb(Result.success(Unit))
                }
            } else {
                cb(Result.success(Unit))
            }
        } catch (failure: Throwable) {
            cb(Result.failure(failure))
        }
    }

    private fun requireSession(uuid: String): Session =
        checkNotNull(session?.takeIf { it.spec.uuid == uuid && it.ready && !it.dead }) {
            "Group WebView not found or renderer is gone"
        }

    private fun destroy(view: WebView) {
        (view.parent as? ViewGroup)?.removeView(view)
        view.destroy()
    }
}
