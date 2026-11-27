package com.reelit.app.auth

import android.content.Context
import android.content.SharedPreferences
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
import okhttp3.Cookie
import java.util.Locale

class SessionManager(context: Context) {

    companion object {
        const val MOBILE_CHROME_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.135 Mobile Safari/537.36"

        private const val TAG = "Session"
        private const val ENCRYPTED_PREFS_NAME = "reelit_session_secure"
        private const val FALLBACK_PREFS_NAME = "reelit_session_fallback"

        private const val KEY_COOKIES_JSON = "reddit_cookies_json"
        private const val KEY_USERNAME = "reddit_username"
        private const val KEY_MODHASH = "reddit_modhash"

        private val SESSION_COOKIE_NAMES = setOf("reddit_session", "token_v2", "token")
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

    private fun createSecurePrefs(context: Context): SharedPreferences {
        return try {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                ENCRYPTED_PREFS_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (t: Throwable) {
            DebugLogger.error(TAG, "EncryptedSharedPreferences init failed, using fallback", t)
            context.getSharedPreferences(FALLBACK_PREFS_NAME, Context.MODE_PRIVATE)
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
        return SESSION_COOKIE_NAMES.any { name -> !cookies[name].isNullOrBlank() }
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
                val domain = cookie.domain.lowercase(Locale.US)
                if (!domain.contains("reddit.com")) continue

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

    fun importFromWebViewCookieString(rawCookieHeader: String) {
        if (rawCookieHeader.isBlank()) return
        synchronized(lock) {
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
            cookies["over18"] = "1"
            persistCookiesLocked()
            DebugLogger.log(TAG, "Imported $imported WebView cookies (hasSession=${hasSessionCookieLocked()})")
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

            val effectiveModhash = cleanModhash ?: _sessionInfo.value.modhash
            if (cleanUser != null && !effectiveModhash.isNullOrBlank()) {
                editor.putString(KEY_MODHASH, effectiveModhash)
            } else if (cleanUser == null) {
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
            _sessionInfo.value = _sessionInfo.value.copy(
                status = SessionStatus.EXPIRED,
                modhash = null,
                lastError = reason
            )
        }
    }

    fun markGuest() {
        synchronized(lock) {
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

        runCatching {
            val cookieManager = CookieManager.getInstance()
            cookieManager.removeAllCookies(null)
            cookieManager.flush()
        }.onFailure { err ->
            DebugLogger.error(TAG, "Failed to clear WebView cookies during signOut", err)
        }

        DebugLogger.log(TAG, "Signed out and cleared Reddit session cookies")
    }
}
