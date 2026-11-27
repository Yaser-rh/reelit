package com.reelit.app.data

import com.reelit.app.data.RedditClassifier.asObjectOrNull
import com.reelit.app.data.RedditClassifier.boolOrNull
import com.reelit.app.data.RedditClassifier.int
import com.reelit.app.data.RedditClassifier.obj
import com.reelit.app.data.RedditClassifier.str
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resumeWithException

class RedgifsResolver(
    private val networkModule: NetworkModule
) {

    companion object {
        private const val TAG = "Redgifs"
        private const val TOKEN_URL = "https://api.redgifs.com/v2/auth/temporary"
        private const val TOKEN_TTL_MS = 50L * 60L * 1000L

        private const val API_TIMEOUT_MS = 4000L
        private const val PROBE_TIMEOUT_MS = 2000L
        private const val IFRAME_SCRAPE_TIMEOUT_MS = 2500L
        private const val WATCH_SCRAPE_TIMEOUT_MS = 2000L
        private const val REDGIFS_REFERER = "https://www.redgifs.com/"

        private val IFRAME_PATTERNS = listOf(
            Regex("""<source\s+[^>]*src=["'](https?://[^"']+\.mp4[^"']*)["']""", RegexOption.IGNORE_CASE),
            Regex("""<video\s+[^>]*src=["'](https?://[^"']+\.mp4[^"']*)["']""", RegexOption.IGNORE_CASE),
            Regex(""""videoUrl"\s*:\s*"(https?://[^"]+\.mp4[^"]*)"""", RegexOption.IGNORE_CASE),
            Regex(""""contentUrl"\s*:\s*"(https?://[^"]+\.mp4[^"]*)"""", RegexOption.IGNORE_CASE),
            Regex("""https?://[a-zA-Z0-9_\-.]+\.redgifs\.com/[a-zA-Z0-9_\-]+\.mp4""", RegexOption.IGNORE_CASE)
        )

        private val WATCH_PATTERNS = listOf(
            Regex("""<meta\s+property=["']og:video["']\s+content=["'](https?://[^"']+\.mp4[^"']*)["']""", RegexOption.IGNORE_CASE),
            Regex("""<meta\s+name=["']twitter:player:stream["']\s+content=["'](https?://[^"']+\.mp4[^"']*)["']""", RegexOption.IGNORE_CASE),
            Regex(""""videoUrl"\s*:\s*"(https?://[^"]+\.mp4[^"]*)"""", RegexOption.IGNORE_CASE),
            Regex(""""contentUrl"\s*:\s*"(https?://[^"]+\.mp4[^"]*)"""", RegexOption.IGNORE_CASE),
            Regex("""https?://[a-zA-Z0-9_\-.]+\.redgifs\.com/[a-zA-Z0-9_\-]+\.mp4""", RegexOption.IGNORE_CASE)
        )

        private val UNICODE_SLASH_REGEX = Regex("""\\u002[fF]""")
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val tokenMutex = Mutex()

    @Volatile
    private var cachedToken: String? = null

    @Volatile
    private var tokenExpiresAtMs: Long = 0L

    suspend fun resolve(redgifsId: String, hasCachedVideo: Boolean = false): RedgifsResolution =
        withContext(Dispatchers.IO) {
            val gifId = RedditClassifier.extractRedgifsId(redgifsId) ?: redgifsId.trim()
            if (gifId.isBlank()) {
                return@withContext RedgifsResolution(
                    embedUrl = "https://www.redgifs.com/ifr/?autoplay=0",
                    isEmbedFallback = true,
                    strategy = "iframe_fallback"
                )
            }

            val lowerId = gifId.lowercase(Locale.US)
            val encodedId = URLEncoder.encode(gifId, "UTF-8").replace("+", "%20")
            val encodedLowerId = URLEncoder.encode(lowerId, "UTF-8").replace("+", "%20")

            // Strategy 1: Official Redgifs v2 API with temporary bearer token
            resolveViaApi(encodedLowerId)?.let { resolution ->
                DebugLogger.log(TAG, "Resolved $gifId via api")
                return@withContext resolution
            }

            // Preserve original ID case first, then lowercase fallback (deduped)
            val candidateIds = buildList {
                add(encodedId)
                if (encodedLowerId != encodedId) {
                    add(encodedLowerId)
                }
            }

            // Strategy 2: Parallel CDN probe — Phase A (mobile first)
            val mobileCandidates = candidateIds.flatMap { id ->
                listOf(
                    "https://media.redgifs.com/$id-mobile.mp4",
                    "https://files.redgifs.com/$id-mobile.mp4"
                )
            }.distinct()
            raceCdnCandidates(mobileCandidates)?.let { validMobile ->
                DebugLogger.log(TAG, "Resolved $gifId via cdn_probe_mobile")
                return@withContext RedgifsResolution(
                    videoUrl = validMobile,
                    sdUrl = validMobile,
                    hdUrl = validMobile.replace("-mobile.mp4", ".mp4"),
                    hasAudio = true,
                    isEmbedFallback = false,
                    strategy = "cdn_probe_mobile"
                )
            }

            // Strategy 2: Phase B (HD only if Phase A fails)
            val hdCandidates = candidateIds.flatMap { id ->
                listOf(
                    "https://media.redgifs.com/$id.mp4",
                    "https://files.redgifs.com/$id.mp4"
                )
            }.distinct()
            raceCdnCandidates(hdCandidates)?.let { validHd ->
                DebugLogger.log(TAG, "Resolved $gifId via cdn_probe_hd")
                return@withContext RedgifsResolution(
                    videoUrl = validHd,
                    sdUrl = null,
                    hdUrl = validHd,
                    hasAudio = true,
                    isEmbedFallback = false,
                    strategy = "cdn_probe_hd"
                )
            }

            // Strategy 3: HTML scrape (SKIPPED when Reddit cached preview exists)
            if (!hasCachedVideo) {
                scrapeHtml(
                    url = "https://www.redgifs.com/ifr/$encodedId",
                    patterns = IFRAME_PATTERNS,
                    timeoutMs = IFRAME_SCRAPE_TIMEOUT_MS,
                    strategy = "iframe_scrape"
                )?.let { resolution ->
                    DebugLogger.log(TAG, "Resolved $gifId via iframe_scrape")
                    return@withContext resolution
                }

                scrapeHtml(
                    url = "https://www.redgifs.com/watch/$encodedId",
                    patterns = WATCH_PATTERNS,
                    timeoutMs = WATCH_SCRAPE_TIMEOUT_MS,
                    strategy = "scrape"
                )?.let { resolution ->
                    DebugLogger.log(TAG, "Resolved $gifId via scrape")
                    return@withContext resolution
                }
            }

            // Final fallback: responsive iframe embed URL
            DebugLogger.log(TAG, "Fallback to iframe for $gifId (hasCachedVideo=$hasCachedVideo)")
            RedgifsResolution(
                videoUrl = null,
                embedUrl = "https://www.redgifs.com/ifr/$encodedId?autoplay=0",
                isEmbedFallback = true,
                strategy = "iframe_fallback"
            )
        }

    private fun clientWithTimeout(timeoutMs: Long): OkHttpClient {
        return networkModule.getMediaClient().newBuilder()
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()
    }

    private suspend fun OkHttpClient.executeCancellable(request: Request): Response =
        suspendCancellableCoroutine { continuation ->
            val call = newCall(request)
            continuation.invokeOnCancellation {
                call.cancel()
            }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(e)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    if (continuation.isActive) {
                        continuation.resume(response) { _, value, _ ->
                            runCatching { value.close() }
                        }
                    } else {
                        runCatching { response.close() }
                    }
                }
            })
        }

    private suspend fun invalidateToken(failedToken: String) {
        tokenMutex.withLock {
            if (cachedToken == failedToken) {
                cachedToken = null
                tokenExpiresAtMs = 0L
            }
        }
    }

    private suspend fun getTemporaryToken(): String? {
        val now = System.currentTimeMillis()
        val existing = cachedToken
        if (existing != null && now < tokenExpiresAtMs) {
            return existing
        }

        return tokenMutex.withLock {
            val recheckNow = System.currentTimeMillis()
            val recheckToken = cachedToken
            if (recheckToken != null && recheckNow < tokenExpiresAtMs) {
                return@withLock recheckToken
            }

            try {
                val request = Request.Builder()
                    .url(TOKEN_URL)
                    .get()
                    .header("Accept", "application/json")
                    .build()

                clientWithTimeout(API_TIMEOUT_MS).executeCancellable(request).use { response ->
                    if (!response.isSuccessful) return@withLock null
                    val body = response.body?.string().orEmpty()
                    if (body.isBlank()) return@withLock null
                    val parsed = json.parseToJsonElement(body).asObjectOrNull()
                    val token = parsed?.str("token")?.takeIf { it.isNotBlank() }
                    if (token != null) {
                        cachedToken = token
                        tokenExpiresAtMs = System.currentTimeMillis() + TOKEN_TTL_MS
                        return@withLock token
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                DebugLogger.error(TAG, "Temporary token fetch failed", e)
            }
            null
        }
    }

    private suspend fun resolveViaApi(encodedLowerId: String): RedgifsResolution? {
        repeat(2) { attempt ->
            val token = getTemporaryToken() ?: return null
            try {
                val request = Request.Builder()
                    .url("https://api.redgifs.com/v2/gifs/$encodedLowerId")
                    .get()
                    .header("Authorization", "Bearer $token")
                    .header("Accept", "application/json")
                    .build()

                var unauthorized = false
                clientWithTimeout(API_TIMEOUT_MS).executeCancellable(request).use { response ->
                    if (response.code == 401) {
                        unauthorized = true
                        return@use
                    }
                    if (!response.isSuccessful) return null
                    val body = response.body?.string().orEmpty()
                    if (body.isBlank()) return null

                    val root = json.parseToJsonElement(body).asObjectOrNull() ?: return null
                    val gif = root.obj("gif") ?: return null
                    val urls = gif.obj("urls") ?: return null

                    val sdUrl = urls.str("sd").takeIf { it.isNotBlank() }?.let(RedditClassifier::cleanUrl)
                    val hdUrl = urls.str("hd").takeIf { it.isNotBlank() }?.let(RedditClassifier::cleanUrl)
                    val candidate = sdUrl ?: hdUrl ?: return null
                    val thumbUrl = (urls.str("thumbnail").takeIf { it.isNotBlank() }
                        ?: urls.str("poster").takeIf { it.isNotBlank() })
                        ?.let(RedditClassifier::cleanUrl)

                    return RedgifsResolution(
                        videoUrl = candidate,
                        sdUrl = sdUrl,
                        hdUrl = hdUrl,
                        thumbnailUrl = thumbUrl,
                        width = gif.int("width"),
                        height = gif.int("height"),
                        hasAudio = gif.boolOrNull("hasAudio") != false,
                        isEmbedFallback = false,
                        strategy = "api"
                    )
                }
                if (unauthorized) {
                    DebugLogger.log(TAG, "Redgifs v2 API returned 401 (attempt=${attempt + 1}), refreshing token")
                    invalidateToken(token)
                    if (attempt == 0) {
                        return@repeat
                    }
                    return null
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                DebugLogger.error(TAG, "Redgifs v2 API failed", e)
                return null
            }
        }
        return null
    }

    private suspend fun raceCdnCandidates(candidates: List<String>): String? = coroutineScope {
        if (candidates.isEmpty()) return@coroutineScope null

        val winner = CompletableDeferred<String?>()
        val remaining = AtomicInteger(candidates.size)

        val jobs = candidates.map { candidate ->
            async(Dispatchers.IO) {
                val ok = verifyVideoUrl(candidate)
                if (ok) {
                    winner.complete(candidate)
                } else if (remaining.decrementAndGet() == 0) {
                    winner.complete(null)
                }
            }
        }

        val result = winner.await()
        jobs.forEach { it.cancel() }
        result
    }

    private suspend fun verifyVideoUrl(url: String): Boolean {
        val client = clientWithTimeout(PROBE_TIMEOUT_MS)
        val rangedRequest = Request.Builder()
            .url(url)
            .get()
            .header("Range", "bytes=0-1024")
            .header("Referer", REDGIFS_REFERER)
            .build()

        val shouldTryHead = try {
            client.executeCancellable(rangedRequest).use { response ->
                if ((response.isSuccessful || response.code == 206) &&
                    responseLooksLikeVideo(response)
                ) {
                    return true
                }
                response.code == 405 || response.code == 416 || response.code == 501
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            return false
        }

        if (!shouldTryHead) return false

        val headRequest = Request.Builder()
            .url(url)
            .head()
            .header("Referer", REDGIFS_REFERER)
            .build()
        return try {
            client.executeCancellable(headRequest).use { headRes ->
                headRes.isSuccessful && responseLooksLikeVideo(headRes)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            false
        }
    }

    private fun responseLooksLikeVideo(response: Response): Boolean {
        val contentType = (response.header("Content-Type") ?: "").lowercase(Locale.US)
        if (contentType.contains("text/html") || contentType.contains("application/xhtml")) {
            return false
        }
        if (contentType.contains("video") || contentType.contains("octet-stream")) {
            return true
        }
        return response.code == 206
    }

    private suspend fun scrapeHtml(
        url: String,
        patterns: List<Regex>,
        timeoutMs: Long,
        strategy: String
    ): RedgifsResolution? {
        return try {
            val request = Request.Builder()
                .url(url)
                .get()
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .build()

            clientWithTimeout(timeoutMs).executeCancellable(request).use { response ->
                if (!response.isSuccessful) return null
                val html = response.body?.string().orEmpty()
                if (html.isBlank()) return null

                for (pattern in patterns) {
                    val match = pattern.find(html) ?: continue
                    val raw = match.groupValues.getOrNull(1)?.takeIf { it.isNotBlank() }
                        ?: match.value
                    val unescaped = RedditClassifier.cleanUrl(
                        raw
                            .replace(UNICODE_SLASH_REGEX, "/")
                            .replace("\\/", "/")
                    )
                    if (unescaped.startsWith("https://", ignoreCase = true)) {
                        return RedgifsResolution(
                            videoUrl = unescaped,
                            hdUrl = unescaped,
                            hasAudio = true,
                            isEmbedFallback = false,
                            strategy = strategy
                        )
                    }
                }
                null
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            DebugLogger.error(TAG, "Scrape failed ($strategy)", e)
            null
        }
    }
}
