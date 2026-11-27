package com.reelit.app.data

import com.reelit.app.auth.SessionManager
import okhttp3.ConnectionPool
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.TimeUnit

class RedditCookieJar(
    private val sessionManager: SessionManager
) : CookieJar {

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (!isRedditHost(url.host)) return emptyList()
        val stored = sessionManager.getRedditCookies()
        val result = ArrayList<Cookie>(stored.size)
        for ((name, value) in stored) {
            if (name.isBlank()) continue
            runCatching {
                Cookie.Builder()
                    .name(name)
                    .value(value)
                    .domain("reddit.com")
                    .path("/")
                    .build()
            }.getOrNull()?.let { result.add(it) }
        }
        return result
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (!isRedditHost(url.host) || cookies.isEmpty()) return
        sessionManager.mergeSetCookies(cookies)
    }

    private fun isRedditHost(host: String): Boolean {
        val lower = host.lowercase(Locale.US)
        return lower == "reddit.com" || lower.endsWith(".reddit.com")
    }
}

class NetworkModule(
    private val sessionManager: SessionManager,
    initialDohEnabled: Boolean = false
) {

    companion object {
        private const val TAG = "Network"
        private const val TIMEOUT_SECONDS = 15L
        private const val CLOUDFLARE_DOH_URL = "https://1.1.1.1/dns-query"
        private const val REDGIFS_REFERER = "https://www.redgifs.com/"
        private val STRIP_REFERER_HOSTS = listOf("v.redd.it", "i.redd.it", "preview.redd.it")
    }

    private val lock = Any()
    private val sharedConnectionPool = ConnectionPool(12, 5, TimeUnit.MINUTES)
    private val sharedDispatcher = Dispatcher().apply {
        maxRequests = 64
        maxRequestsPerHost = 12
    }

    private val bootstrapClient: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(sharedConnectionPool)
        .dispatcher(sharedDispatcher)
        .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    private val cookieJar = RedditCookieJar(sessionManager)

    private val redditHeaderInterceptor = Interceptor { chain ->
        val request = chain.request().newBuilder()
            .header("User-Agent", SessionManager.MOBILE_CHROME_USER_AGENT)
            .build()
        chain.proceed(request)
    }

    private val mediaHeaderInterceptor = Interceptor { chain ->
        val original = chain.request()
        val host = original.url.host
        val builder = original.newBuilder()
            .header("User-Agent", SessionManager.MOBILE_CHROME_USER_AGENT)
        if (shouldStripReferer(host)) {
            builder.removeHeader("Referer")
        } else if (isRedgifsHost(host) && original.header("Referer").isNullOrBlank()) {
            builder.header("Referer", REDGIFS_REFERER)
        }
        chain.proceed(builder.build())
    }

    @Volatile
    private var dohEnabled: Boolean = initialDohEnabled

    @Volatile
    private var redditClient: OkHttpClient

    @Volatile
    private var mediaClient: OkHttpClient

    init {
        val dns = resolveDns(initialDohEnabled)
        redditClient = buildRedditClient(dns)
        mediaClient = buildMediaClient(dns)
    }

    fun getRedditClient(): OkHttpClient = redditClient

    fun getMediaClient(): OkHttpClient = mediaClient

    fun isDohEnabled(): Boolean = dohEnabled

    fun setDohEnabled(enabled: Boolean) {
        synchronized(lock) {
            if (dohEnabled == enabled) return
            dohEnabled = enabled
            val dns = resolveDns(enabled)
            redditClient = buildRedditClient(dns)
            mediaClient = buildMediaClient(dns)
            DebugLogger.log(TAG, "DNS-over-HTTPS ${if (enabled) "enabled (Cloudflare 1.1.1.1)" else "disabled"}")
        }
    }

    private fun resolveDns(useDoh: Boolean): Dns {
        if (!useDoh) return Dns.SYSTEM
        return runCatching {
            DnsOverHttps.Builder()
                .client(bootstrapClient)
                .url(CLOUDFLARE_DOH_URL.toHttpUrl())
                .bootstrapDnsHosts(
                    InetAddress.getByName("1.1.1.1"),
                    InetAddress.getByName("1.0.0.1")
                )
                .build()
        }.getOrElse { err ->
            DebugLogger.error(TAG, "Failed to initialize Cloudflare DoH, falling back to system DNS", err)
            Dns.SYSTEM
        }
    }

    private fun buildRedditClient(dns: Dns): OkHttpClient {
        return OkHttpClient.Builder()
            .connectionPool(sharedConnectionPool)
            .dispatcher(sharedDispatcher)
            .cookieJar(cookieJar)
            .dns(dns)
            .addInterceptor(redditHeaderInterceptor)
            .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private fun buildMediaClient(dns: Dns): OkHttpClient {
        return OkHttpClient.Builder()
            .connectionPool(sharedConnectionPool)
            .dispatcher(sharedDispatcher)
            .cookieJar(CookieJar.NO_COOKIES)
            .dns(dns)
            .addInterceptor(mediaHeaderInterceptor)
            .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private fun shouldStripReferer(host: String): Boolean {
        val lower = host.lowercase(Locale.US)
        return STRIP_REFERER_HOSTS.any { target ->
            lower == target || lower.endsWith(".$target")
        }
    }

    private fun isRedgifsHost(host: String): Boolean {
        val lower = host.lowercase(Locale.US)
        return lower == "redgifs.com" || lower.endsWith(".redgifs.com")
    }
}
