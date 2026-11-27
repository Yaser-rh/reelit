package com.reelit.app.auth

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.CookieManager
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.reelit.app.data.DebugLogger
import com.reelit.app.data.SessionInfo
import com.reelit.app.data.SessionStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import okhttp3.Cookie
import java.security.KeyStore
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class SessionManager(context: Context) {

    companion object {
        const val MOBILE_CHROME_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.135 Mobile Safari/537.36"

        private const val TAG = "Session"
        private const val ENCRYPTED_PREFS_NAME = "reelit_session_secure"
        private const val FALLBACK_PREFS_NAME = "reelit_session_fallback"
        private const val MASTER_KEY_ALIAS = "_androidx_security_master_key_"

        private const val KEY_COOKIES_JSON = "reddit_cookies_json"
        private const val KEY_USERNAME = "reddit_username"
        private const val KEY_MODHASH = "reddit_modhash"

        private val jwtJson = Json { ignoreUnknownKeys = true }

        fun isAuthenticatedCookie(name: String, value: String): Boolean {
            val trimmedName = name.trim()
            val trimmedValue = value.trim()
            if (trimmedName.isEmpty() || trimmedValue.isEmpty()) return false

            return when (trimmedName) {
                "reddit_session" -> true
                "token_v2", "token" -> isAuthenticatedRedditJwt(trimmedValue)
                else -> false
            }
        }

        private fun isAuthenticatedRedditJwt(token: String): Boolean {
            return runCatching {
                val parts = token.split('.')
                if (parts.size != 3) return false
                val payloadSegment = parts[1]
                if (payloadSegment.isBlank()) return false

                val decodedBytes = Base64.decode(
                    payloadSegment,
                    Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
                )
                val payloadString = String(decodedBytes, Charsets.UTF_8)
                val payload = jwtJson.parseToJsonElement(payloadString) as? JsonObject ?: return false

                val lof = (payload["lof"] as? JsonPrimitive)?.booleanOrNull
                if (lof == true) return false

                val sub = (payload["sub"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                sub.isNotBlank() && sub.startsWith("t2_") && sub != "t2_0"
            }.getOrDefault(false)
        }
    }

    private val appContext = context.applicationContext
    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val prefs: SharedPreferences = createSecurePrefs(appContext)
    private val cookies = LinkedHashMap<String, String>()

    private val _sessionInfo: MutableStateFlow<SessionInfo>
    val sessionInfo: StateFlow<SessionInfo>

    init {
        val loadedCookies = loadPersistedCookies()
        cookies.putAll(loadedCookies)
        cookies["over18"] = "1"

        val cachedUsername = prefs.getString(KEY_USERNAME, null)?.takeIf { it.isNotBlank() }
        val cachedModhash = prefs.getString(KEY_MODHASH, null)?.takeIf { it.isNotBlank() }

        val initialStatus = if (hasSessionCookieLocked()) {
            SessionStatus.CHECKING
        } else {
            SessionStatus.GUEST
        }

        _sessionInfo = MutableStateFlow(
            SessionInfo(
                status = initialStatus,
                username = if (initialStatus == SessionStatus.GUEST) null else cachedUsername,
                modhash = if (initialStatus == SessionStatus.GUEST) null else cachedModhash,
                lastError = null
            )
        )
        sessionInfo = _sessionInfo.asStateFlow()
    }

    private fun openEncryptedPrefs(context: Context): SharedPreferences {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            context,
            ENCRYPTED_PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    private fun createSecurePrefs(context: Context): SharedPreferences {
        return try {
            openEncryptedPrefs(context)
        } catch (firstErr: Throwable) {
            DebugLogger.error(
                TAG,
                "EncryptedSharedPreferences init failed, clearing corrupted store and retrying once",
                firstErr
            )
            runCatching {
                context.deleteSharedPreferences(ENCRYPTED_PREFS_NAME)
            }.onFailure { deleteErr ->
                DebugLogger.error(TAG, "Failed to delete corrupted encrypted prefs", deleteErr)
            }
            runCatching {
                val keyStore = KeyStore.getInstance("AndroidKeyStore")
                keyStore.load(null)
                if (keyStore.containsAlias(MASTER_KEY_ALIAS)) {
                    keyStore.deleteEntry(MASTER_KEY_ALIAS)
                }
            }.onFailure { keyErr ->
                DebugLogger.error(TAG, "Failed to remove corrupted master key alias", keyErr)
            }

            try {
                openEncryptedPrefs(context)
            } catch (retryErr: Throwable) {
                DebugLogger.error(TAG, "EncryptedSharedPreferences retry failed, using fallback", retryErr)
                context.getSharedPreferences(FALLBACK_PREFS_NAME, Context.MODE_PRIVATE)
            }
        }
    }

    private fun loadPersistedCookies(): Map<String, String> {
        val raw = prefs.getString(KEY_COOKIES_JSON, null) ?: return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, String>>(raw)
        }.getOrElse { err ->
            DebugLogger.error(TAG, "Failed to decode persisted cookies", err)
            emptyMap()
        }
    }

    private fun persistCookiesLocked() {
        cookies["over18"] = "1"
        val encoded = runCatching { json.encodeToString(cookies.toMap()) }.getOrNull() ?: return
        prefs.edit().putString(KEY_COOKIES_JSON, encoded).apply()
    }

    private fun hasSessionCookieLocked(): Boolean {
        return cookies.entries.any { (name, value) -> isAuthenticatedCookie(name, value) }
    }

    fun getRedditCookies(): Map<String, String> = synchronized(lock) {
        cookies["over18"] = "1"
        cookies.toMap()
    }

    fun mergeSetCookies(newCookies: List<Cookie>) {
        if (newCookies.isEmpty()) return
        val now = System.currentTimeMillis()
        var changed = false

        synchronized(lock) {
            for (cookie in newCookies) {
                val domain = cookie.domain.lowercase(Locale.US).trimStart('.')
                if (domain != "reddit.com" && !domain.endsWith(".reddit.com")) continue

                val name = cookie.name.trim()
                if (name.isEmpty()) continue

                if (name.equals("over18", ignoreCase = true)) {
                    if (cookies["over18"] != "1") {
                        cookies["over18"] = "1"
                        changed = true
                    }
                    continue
                }

                val isExpired = cookie.expiresAt <= now
                if (isExpired || cookie.value.isEmpty()) {
                    if (cookies.remove(name) != null) {
                        changed = true
                    }
                } else if (cookies[name] != cookie.value) {
                    cookies[name] = cookie.value
                    changed = true
                }
            }

            if (changed) {
                persistCookiesLocked()
            }
        }
    }

    private fun importCookieHeaderLocked(rawCookieHeader: String): Int {
        val parts = rawCookieHeader.split(';')
        var imported = 0
        for (part in parts) {
            val trimmed = part.trim()
            if (trimmed.isEmpty()) continue
            val eqIndex = trimmed.indexOf('=')
            if (eqIndex <= 0) continue

            val name = trimmed.substring(0, eqIndex).trim()
            val value = trimmed.substring(eqIndex + 1).trim()
            if (name.isEmpty()) continue

            if (name.equals("over18", ignoreCase = true)) {
                cookies["over18"] = "1"
            } else if (value.isNotEmpty()) {
                cookies[name] = value
                imported++
            }
        }
        return imported
    }

    fun importFromWebViewCookieString(rawCookieHeader: String) {
        if (rawCookieHeader.isBlank()) return
        synchronized(lock) {
            val imported = importCookieHeaderLocked(rawCookieHeader)
            cookies["over18"] = "1"
            persistCookiesLocked()
            DebugLogger.log(TAG, "Imported $imported WebView cookies (hasSession=${hasSessionCookieLocked()})")
        }
    }

    fun replaceFromWebViewCookieHeaders(vararg rawCookieHeaders: String) {
        if (rawCookieHeaders.none { it.isNotBlank() }) return
        synchronized(lock) {
            cookies.clear()
            cookies["over18"] = "1"
            var imported = 0
            for (header in rawCookieHeaders) {
                if (header.isBlank()) continue
                imported += importCookieHeaderLocked(header)
            }
            cookies["over18"] = "1"
            persistCookiesLocked()
            DebugLogger.log(
                TAG,
                "Replaced WebView cookies ($imported imported, hasSession=${hasSessionCookieLocked()})"
            )
        }
    }

    fun hasSessionCookie(): Boolean = synchronized(lock) {
        hasSessionCookieLocked()
    }

    fun getModhash(): String? = synchronized(lock) {
        _sessionInfo.value.modhash ?: prefs.getString(KEY_MODHASH, null)?.takeIf { it.isNotBlank() }
    }

    fun updateIdentity(username: String?, modhash: String?) {
        val cleanUser = username?.trim()?.takeIf { it.isNotBlank() }
        val cleanModhash = modhash?.trim()?.takeIf { it.isNotBlank() }

        synchronized(lock) {
            val editor = prefs.edit()
            if (cleanUser != null) {
                editor.putString(KEY_USERNAME, cleanUser)
            } else {
                editor.remove(KEY_USERNAME)
            }

            val sameUser = cleanUser != null &&
                cleanUser.equals(_sessionInfo.value.username, ignoreCase = true)
            val effectiveModhash = when {
                cleanUser == null -> null
                cleanModhash != null -> cleanModhash
                sameUser -> _sessionInfo.value.modhash
                else -> null
            }
            if (!effectiveModhash.isNullOrBlank()) {
                editor.putString(KEY_MODHASH, effectiveModhash)
            } else {
                editor.remove(KEY_MODHASH)
            }
            editor.apply()

            _sessionInfo.value = if (cleanUser != null) {
                SessionInfo(
                    status = SessionStatus.CONNECTED,
                    username = cleanUser,
                    modhash = effectiveModhash,
                    lastError = null
                )
            } else {
                SessionInfo(
                    status = SessionStatus.GUEST,
                    username = null,
                    modhash = null,
                    lastError = null
                )
            }
        }
    }

    fun updateModhashIfPresent(modhash: String?) {
        val clean = modhash?.trim()?.takeIf { it.isNotBlank() } ?: return
        synchronized(lock) {
            if (_sessionInfo.value.modhash == clean) return
            prefs.edit().putString(KEY_MODHASH, clean).apply()
            _sessionInfo.value = _sessionInfo.value.copy(modhash = clean)
        }
    }

    fun markExpired(reason: String) {
        synchronized(lock) {
            DebugLogger.log(TAG, "Session expired: $reason")
            prefs.edit().remove(KEY_MODHASH).apply()
            _sessionInfo.value = _sessionInfo.value.copy(
                status = SessionStatus.EXPIRED,
                modhash = null,
                lastError = reason
            )
        }
    }

    fun markGuest() {
        synchronized(lock) {
            prefs.edit().remove(KEY_MODHASH).apply()
            _sessionInfo.value = SessionInfo(
                status = SessionStatus.GUEST,
                username = null,
                modhash = null,
                lastError = null
            )
        }
    }

    fun markChecking() {
        synchronized(lock) {
            _sessionInfo.value = _sessionInfo.value.copy(
                status = SessionStatus.CHECKING,
                lastError = null
            )
        }
    }

    fun clearWebViewCookies(onComplete: () -> Unit = {}) {
        val completed = AtomicBoolean(false)
        val finishOnce = {
            if (completed.compareAndSet(false, true)) {
                onComplete()
            }
        }
        val clearAction = Runnable {
            runCatching {
                val cookieManager = CookieManager.getInstance()
                cookieManager.removeAllCookies {
                    runCatching { cookieManager.flush() }
                    finishOnce()
                }
            }.onFailure { err ->
                DebugLogger.error(TAG, "Failed to clear WebView cookies", err)
                finishOnce()
            }
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            clearAction.run()
        } else {
            Handler(Looper.getMainLooper()).post(clearAction)
        }
    }

    fun signOut() {
        synchronized(lock) {
            cookies.clear()
            cookies["over18"] = "1"
            prefs.edit()
                .remove(KEY_COOKIES_JSON)
                .remove(KEY_USERNAME)
                .remove(KEY_MODHASH)
                .apply()

            _sessionInfo.value = SessionInfo(
                status = SessionStatus.GUEST,
                username = null,
                modhash = null,
                lastError = null
            )
        }

        clearWebViewCookies {
            DebugLogger.log(TAG, "Cleared WebView cookies during signOut")
        }

        DebugLogger.log(TAG, "Signed out and cleared Reddit session cookies")
    }
}
