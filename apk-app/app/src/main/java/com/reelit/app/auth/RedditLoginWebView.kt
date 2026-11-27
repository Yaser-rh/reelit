package com.reelit.app.auth

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.reelit.app.ReelitApp
import com.reelit.app.data.DebugLogger
import com.reelit.app.ui.theme.ReelitColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

private const val REDDIT_LOGIN_URL = "https://www.reddit.com/login"
private const val REDDIT_WWW_ORIGIN = "https://www.reddit.com"
private const val REDDIT_OLD_ORIGIN = "https://old.reddit.com"
private const val REDDIT_WWW_ME_URL = "https://www.reddit.com/api/me.json?raw_json=1"
private const val REDDIT_OLD_ME_URL = "https://old.reddit.com/api/me.json?raw_json=1"
private const val LOGIN_TAG = "LoginWebView"
private const val DELAYED_RECHECK_MS = 1200L

private val loginVerifyJson = Json { ignoreUnknownKeys = true }

private data class VerifiedRedditIdentity(
    val username: String,
    val modhash: String?
)

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun RedditLoginScreen(
    sessionManager: SessionManager,
    onLoginSuccess: () -> Unit,
    onClose: () -> Unit
) {
    val latestOnLoginSuccess by rememberUpdatedState(onLoginSuccess)
    val appContext = LocalContext.current.applicationContext
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val loginCompleted = remember { AtomicBoolean(false) }
    val isVerifying = remember { AtomicBoolean(false) }
    val pendingRecheck = remember { AtomicBoolean(false) }
    val isDisposed = remember { AtomicBoolean(false) }
    val pendingDelayedRecheck = remember { AtomicReference<Runnable?>(null) }
    val verificationScope = remember { CoroutineScope(SupervisorJob() + Dispatchers.IO) }
    val activePopupWebViews = remember { mutableSetOf<WebView>() }

    var cookiesCleared by remember { mutableStateOf(false) }
    var showVerifying by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    fun cancelDelayedRecheck() {
        pendingDelayedRecheck.getAndSet(null)?.let { mainHandler.removeCallbacks(it) }
    }

    LaunchedEffect(Unit) {
        sessionManager.clearWebViewCookies {
            if (!isDisposed.get()) {
                cookiesCleared = true
            }
        }
    }

    fun checkAndCaptureSessionCookies(currentUrl: String?) {
        if (loginCompleted.get() || isDisposed.get()) return
        val cookieManager = runCatching { CookieManager.getInstance() }.getOrNull() ?: return
        val wwwCookies = cookieManager.getCookie(REDDIT_WWW_ORIGIN).orEmpty()
        val oldCookies = cookieManager.getCookie(REDDIT_OLD_ORIGIN).orEmpty()

        if (!hasAuthCookieInHeader(wwwCookies) && !hasAuthCookieInHeader(oldCookies)) {
            return
        }

        if (!isVerifying.compareAndSet(false, true)) {
            pendingRecheck.set(true)
            return
        }

        mainHandler.post {
            if (!isDisposed.get() && !loginCompleted.get()) {
                showVerifying = true
            }
        }

        val combinedCookieHeader = mergeCookieHeaders(oldCookies, wwwCookies)
        DebugLogger.log(
            LOGIN_TAG,
            "Authenticated cookie candidate detected on ${currentUrl ?: "unknown"}; verifying identity"
        )

        verificationScope.launch {
            try {
                val reelitApp = appContext as? ReelitApp
                val client = reelitApp?.networkModule?.getRedditClient()
                    ?.newBuilder()
                    ?.cookieJar(CookieJar.NO_COOKIES)
                    ?.build()

                val verified = if (client != null && combinedCookieHeader.isNotBlank()) {
                    verifyRedditIdentity(client, combinedCookieHeader)
                } else {
                    null
                }

                if (verified != null && !isDisposed.get() && loginCompleted.compareAndSet(false, true)) {
                    val latestWwwCookies = runCatching {
                        cookieManager.getCookie(REDDIT_WWW_ORIGIN).orEmpty()
                    }.getOrDefault(wwwCookies).ifBlank { wwwCookies }
                    val latestOldCookies = runCatching {
                        cookieManager.getCookie(REDDIT_OLD_ORIGIN).orEmpty()
                    }.getOrDefault(oldCookies).ifBlank { oldCookies }

                    if (isDisposed.get()) return@launch

                    cancelDelayedRecheck()

                    runCatching {
                        cookieManager.setCookie(
                            REDDIT_WWW_ORIGIN,
                            "over18=1; domain=.reddit.com; path=/; Secure"
                        )
                        cookieManager.flush()
                    }

                    sessionManager.replaceFromWebViewCookieHeaders(latestOldCookies, latestWwwCookies)
                    sessionManager.updateIdentity(verified.username, verified.modhash)

                    DebugLogger.log(
                        LOGIN_TAG,
                        "Verified Reddit session for u/${verified.username} (hasModhash=${!verified.modhash.isNullOrBlank()})"
                    )
                    mainHandler.post {
                        showVerifying = false
                        if (!isDisposed.get()) {
                            latestOnLoginSuccess()
                        }
                    }
                } else {
                    if (!isDisposed.get() && !loginCompleted.get()) {
                        DebugLogger.log(
                            LOGIN_TAG,
                            "Session verification returned guest/unauthenticated; keeping login open"
                        )
                    }
                    isVerifying.set(false)
                    val shouldRecheck = pendingRecheck.compareAndSet(true, false)
                    mainHandler.post {
                        if (!isDisposed.get()) {
                            showVerifying = false
                            if (shouldRecheck && !loginCompleted.get()) {
                                checkAndCaptureSessionCookies(webViewRef?.url ?: currentUrl)
                            }
                        }
                    }
                }
            } catch (ce: CancellationException) {
                isVerifying.set(false)
                throw ce
            } catch (t: Throwable) {
                DebugLogger.error(LOGIN_TAG, "Failed to verify Reddit login cookies", t)
                isVerifying.set(false)
                val shouldRecheck = pendingRecheck.compareAndSet(true, false)
                mainHandler.post {
                    if (!isDisposed.get()) {
                        showVerifying = false
                        if (shouldRecheck && !loginCompleted.get()) {
                            checkAndCaptureSessionCookies(webViewRef?.url ?: currentUrl)
                        }
                    }
                }
            }
        }
    }

    fun scheduleDelayedRecheck(url: String?) {
        cancelDelayedRecheck()
        if (isDisposed.get() || loginCompleted.get()) return
        val runnable = Runnable {
            pendingDelayedRecheck.set(null)
            if (!isDisposed.get() && !loginCompleted.get()) {
                checkAndCaptureSessionCookies(webViewRef?.url ?: url)
            }
        }
        pendingDelayedRecheck.set(runnable)
        mainHandler.postDelayed(runnable, DELAYED_RECHECK_MS)
    }

    DisposableEffect(Unit) {
        onDispose {
            isDisposed.set(true)
            cancelDelayedRecheck()
            verificationScope.cancel()
            activePopupWebViews.toList().forEach { pv ->
                runCatching {
                    pv.stopLoading()
                    pv.webViewClient = WebViewClient()
                    pv.destroy()
                }
            }
            activePopupWebViews.clear()
            webViewRef?.let { wv ->
                runCatching {
                    wv.stopLoading()
                    wv.webChromeClient = null
                    wv.webViewClient = WebViewClient()
                    wv.destroy()
                }
            }
            webViewRef = null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ReelitColors.Background)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(ReelitColors.SheetSurface)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onClose) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Close login",
                    tint = ReelitColors.TextPrimary
                )
            }

            Text(
                text = "Sign in to Reddit",
                color = ReelitColors.TextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp)
            )

            if (showVerifying) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(end = 6.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = ReelitColors.Orange
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Verifying...",
                        color = ReelitColors.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            IconButton(
                onClick = {
                    webViewRef?.reload()
                }
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "Refresh login page",
                    tint = ReelitColors.TextPrimary
                )
            }
        }

        if (progress in 1..99) {
            LinearProgressIndicator(
                progress = { progress / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
                color = ReelitColors.Orange,
                trackColor = ReelitColors.ScrubberTrack
            )
        } else {
            HorizontalDivider(
                thickness = 1.dp,
                color = ReelitColors.GlassBorder
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(ReelitColors.Background),
            contentAlignment = Alignment.Center
        ) {
            if (!cookiesCleared) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(28.dp),
                        strokeWidth = 2.5.dp,
                        color = ReelitColors.Orange
                    )
                    Text(
                        text = "Preparing sign-in...",
                        color = ReelitColors.TextSecondary,
                        fontSize = 13.sp
                    )
                }
            } else {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { context ->
                        WebView(context).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            setBackgroundColor(android.graphics.Color.BLACK)

                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                useWideViewPort = true
                                loadWithOverviewMode = true
                                setSupportMultipleWindows(true)
                                javaScriptCanOpenWindowsAutomatically = true
                                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                userAgentString = SessionManager.MOBILE_CHROME_USER_AGENT
                            }

                            val cookieManager = CookieManager.getInstance()
                            cookieManager.setAcceptCookie(true)
                            cookieManager.setAcceptThirdPartyCookies(this, true)

                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    progress = newProgress
                                }

                                override fun onCreateWindow(
                                    view: WebView?,
                                    isDialog: Boolean,
                                    isUserGesture: Boolean,
                                    resultMsg: Message?
                                ): Boolean {
                                    val parentWebView = view ?: return false
                                    val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false

                                    val handled = AtomicBoolean(false)
                                    val tempWebView = WebView(parentWebView.context)
                                    activePopupWebViews.add(tempWebView)

                                    fun forwardAndDestroy(popupView: WebView?, targetUrl: String?) {
                                        if (!handled.compareAndSet(false, true)) return
                                        val url = targetUrl?.trim().orEmpty()
                                        if (
                                            !isDisposed.get() &&
                                            (url.startsWith("http://", ignoreCase = true) ||
                                                url.startsWith("https://", ignoreCase = true))
                                        ) {
                                            parentWebView.loadUrl(url)
                                        }
                                        popupView?.let { pv ->
                                            runCatching {
                                                pv.stopLoading()
                                                pv.webViewClient = WebViewClient()
                                            }
                                            mainHandler.post {
                                                if (activePopupWebViews.remove(pv)) {
                                                    runCatching { pv.destroy() }
                                                }
                                            }
                                        }
                                    }

                                    tempWebView.settings.apply {
                                        javaScriptEnabled = true
                                        domStorageEnabled = true
                                        userAgentString = SessionManager.MOBILE_CHROME_USER_AGENT
                                    }
                                    tempWebView.webViewClient = object : WebViewClient() {
                                        override fun shouldOverrideUrlLoading(
                                            popupView: WebView?,
                                            request: WebResourceRequest?
                                        ): Boolean {
                                            forwardAndDestroy(popupView, request?.url?.toString())
                                            return true
                                        }

                                        override fun onPageStarted(
                                            popupView: WebView?,
                                            url: String?,
                                            favicon: Bitmap?
                                        ) {
                                            if (!url.isNullOrBlank() && url != "about:blank") {
                                                forwardAndDestroy(popupView, url)
                                            }
                                        }
                                    }

                                    transport.webView = tempWebView
                                    resultMsg.sendToTarget()
                                    return true
                                }
                            }

                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean {
                                    val url = request?.url?.toString()
                                    checkAndCaptureSessionCookies(url)
                                    val scheme = request?.url?.scheme?.lowercase(Locale.US)
                                    return scheme != "http" && scheme != "https"
                                }

                                override fun doUpdateVisitedHistory(
                                    view: WebView?,
                                    url: String?,
                                    isReload: Boolean
                                ) {
                                    super.doUpdateVisitedHistory(view, url, isReload)
                                    checkAndCaptureSessionCookies(url)
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    checkAndCaptureSessionCookies(url)
                                    scheduleDelayedRecheck(url)
                                }
                            }

                            webViewRef = this
                            loadUrl(REDDIT_LOGIN_URL)
                        }
                    }
                )
            }
        }
    }
}

private fun hasAuthCookieInHeader(cookieHeader: String): Boolean {
    if (cookieHeader.isBlank()) return false
    for (part in cookieHeader.split(';')) {
        val trimmed = part.trim()
        val eqIdx = trimmed.indexOf('=')
        if (eqIdx <= 0) continue
        val name = trimmed.substring(0, eqIdx).trim()
        val value = trimmed.substring(eqIdx + 1).trim()
        if (SessionManager.isAuthenticatedCookie(name, value)) {
            return true
        }
    }
    return false
}

private fun mergeCookieHeaders(vararg headers: String): String {
    val merged = LinkedHashMap<String, String>()
    for (header in headers) {
        if (header.isBlank()) continue
        for (part in header.split(';')) {
            val trimmed = part.trim()
            val eqIdx = trimmed.indexOf('=')
            if (eqIdx <= 0) continue
            val name = trimmed.substring(0, eqIdx).trim()
            val value = trimmed.substring(eqIdx + 1).trim()
            if (name.isNotEmpty() && value.isNotEmpty()) {
                merged[name] = value
            }
        }
    }
    return merged.entries.joinToString("; ") { (k, v) -> "$k=$v" }
}

private fun fetchMeIdentity(
    client: OkHttpClient,
    url: String,
    cookieHeader: String
): VerifiedRedditIdentity? {
    return runCatching {
        val request = Request.Builder()
            .url(url)
            .header("Cookie", cookieHeader)
            .header("Accept", "application/json")
            .get()
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            val body = response.body?.string().orEmpty()
            if (body.isBlank()) return@use null

            val root = loginVerifyJson.parseToJsonElement(body) as? JsonObject ?: return@use null
            val data = root["data"] as? JsonObject ?: return@use null
            val username = (data["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (username.isBlank()) return@use null
            val modhash = (data["modhash"] as? JsonPrimitive)?.contentOrNull
                ?.trim()
                ?.takeIf { it.isNotBlank() }

            VerifiedRedditIdentity(username = username, modhash = modhash)
        }
    }.getOrNull()
}

private fun verifyRedditIdentity(
    client: OkHttpClient,
    cookieHeader: String
): VerifiedRedditIdentity? {
    val wwwIdentity = fetchMeIdentity(
        client = client,
        url = REDDIT_WWW_ME_URL,
        cookieHeader = cookieHeader
    )
    if (wwwIdentity != null && !wwwIdentity.modhash.isNullOrBlank()) {
        return wwwIdentity
    }

    val oldIdentity = fetchMeIdentity(
        client = client,
        url = REDDIT_OLD_ME_URL,
        cookieHeader = cookieHeader
    )
    if (wwwIdentity != null) {
        return wwwIdentity.copy(modhash = wwwIdentity.modhash ?: oldIdentity?.modhash)
    }
    return oldIdentity
}
