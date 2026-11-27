package com.reelit.app.auth

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.reelit.app.data.DebugLogger
import com.reelit.app.ui.theme.ReelitColors
import java.util.concurrent.atomic.AtomicBoolean

private const val REDDIT_LOGIN_URL = "https://www.reddit.com/login"
private const val REDDIT_WWW_ORIGIN = "https://www.reddit.com"
private const val REDDIT_OLD_ORIGIN = "https://old.reddit.com"
private const val LOGIN_TAG = "LoginWebView"

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun RedditLoginScreen(
    sessionManager: SessionManager,
    onLoginSuccess: () -> Unit,
    onClose: () -> Unit
) {
    val latestOnLoginSuccess by rememberUpdatedState(onLoginSuccess)
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val loginCompleted = remember { AtomicBoolean(false) }

    var progress by remember { mutableIntStateOf(0) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    fun checkAndCaptureSessionCookies() {
        if (loginCompleted.get()) return
        val cookieManager = runCatching { CookieManager.getInstance() }.getOrNull() ?: return
        val wwwCookies = cookieManager.getCookie(REDDIT_WWW_ORIGIN).orEmpty()
        val oldCookies = cookieManager.getCookie(REDDIT_OLD_ORIGIN).orEmpty()

        if (!hasAuthCookieInHeader(wwwCookies) && !hasAuthCookieInHeader(oldCookies)) {
            return
        }

        if (!loginCompleted.compareAndSet(false, true)) return

        runCatching {
            cookieManager.setCookie(
                REDDIT_WWW_ORIGIN,
                "over18=1; domain=.reddit.com; path=/; Secure"
            )
            cookieManager.flush()
        }

        if (oldCookies.isNotBlank()) {
            sessionManager.importFromWebViewCookieString(oldCookies)
        }
        if (wwwCookies.isNotBlank()) {
            sessionManager.importFromWebViewCookieString(wwwCookies)
        }

        DebugLogger.log(LOGIN_TAG, "Captured Reddit session cookies from WebView")
        mainHandler.post {
            latestOnLoginSuccess()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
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
                .background(ReelitColors.Background)
        ) {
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
                            setSupportMultipleWindows(false)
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
                        }

                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): Boolean {
                                checkAndCaptureSessionCookies()
                                val scheme = request?.url?.scheme?.lowercase()
                                return scheme != "http" && scheme != "https"
                            }

                            override fun doUpdateVisitedHistory(
                                view: WebView?,
                                url: String?,
                                isReload: Boolean
                            ) {
                                super.doUpdateVisitedHistory(view, url, isReload)
                                checkAndCaptureSessionCookies()
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                checkAndCaptureSessionCookies()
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

private fun hasAuthCookieInHeader(cookieHeader: String): Boolean {
    if (cookieHeader.isBlank()) return false
    for (part in cookieHeader.split(';')) {
        val trimmed = part.trim()
        val eqIdx = trimmed.indexOf('=')
        if (eqIdx <= 0) continue
        val name = trimmed.substring(0, eqIdx).trim()
        val value = trimmed.substring(eqIdx + 1).trim()
        if ((name == "reddit_session" || name == "token_v2") && value.isNotEmpty()) {
            return true
        }
    }
    return false
}
