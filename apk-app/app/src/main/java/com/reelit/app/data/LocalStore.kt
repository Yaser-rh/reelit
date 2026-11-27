package com.reelit.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import java.util.Locale

private val Context.reelitPrefsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "reelit_prefs"
)

class LocalStore(context: Context) {

    companion object {
        private const val TAG = "LocalStore"
        private const val MAX_SEEN_IDS = 2000
        private const val MAX_RECENT_SUBREDDITS = 5

        private val KEY_IS_MUTED = booleanPreferencesKey("is_muted")
        private val KEY_DOH_ENABLED = booleanPreferencesKey("doh_enabled")
        private val KEY_SEEN_IDS_JSON = stringPreferencesKey("seen_ids_json")
        private val KEY_RECENT_SUBS_JSON = stringPreferencesKey("recent_subreddits_json")
        private val KEY_JOINED_TARGETS = stringSetPreferencesKey("joined_targets")

        private val SUBREDDIT_PREFIX_REGEX = Regex("^/?r/", RegexOption.IGNORE_CASE)
    }

    private val dataStore = context.applicationContext.reelitPrefsDataStore
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }
    private val initialLoadComplete = CompletableDeferred<Unit>()

    @Volatile
    private var seenIdLookup: Set<String> = emptySet()

    private val _isMuted = MutableStateFlow(false)
    val isMuted: StateFlow<Boolean> = _isMuted.asStateFlow()

    private val _dohEnabled = MutableStateFlow(false)
    val dohEnabled: StateFlow<Boolean> = _dohEnabled.asStateFlow()

    private val _seenIds = MutableStateFlow<List<String>>(emptyList())
    val seenIds: StateFlow<List<String>> = _seenIds.asStateFlow()

    private val _recentSubreddits = MutableStateFlow<List<String>>(emptyList())
    val recentSubreddits: StateFlow<List<String>> = _recentSubreddits.asStateFlow()

    private val _joinedTargets = MutableStateFlow<Set<String>>(emptySet())
    val joinedTargets: StateFlow<Set<String>> = _joinedTargets.asStateFlow()

    init {
        scope.launch {
            var initialized = false
            var lastSeenIdsRaw: String? = null
            var lastRecentSubsRaw: String? = null
            var lastJoinedRaw: Set<String>? = null

            try {
                dataStore.data
                    .catch { err ->
                        if (err is IOException) {
                            DebugLogger.error(TAG, "Error reading DataStore preferences", err)
                            emit(emptyPreferences())
                        } else {
                            throw err
                        }
                    }
                    .collect { prefs ->
                        _isMuted.value = prefs[KEY_IS_MUTED] ?: false
                        _dohEnabled.value = prefs[KEY_DOH_ENABLED] ?: false

                        val seenIdsRaw = prefs[KEY_SEEN_IDS_JSON]
                        if (!initialized || seenIdsRaw != lastSeenIdsRaw) {
                            lastSeenIdsRaw = seenIdsRaw
                            val decodedSeen = decodeStringList(seenIdsRaw)
                            seenIdLookup = decodedSeen.toHashSet()
                            _seenIds.value = decodedSeen
                        }

                        val recentSubsRaw = prefs[KEY_RECENT_SUBS_JSON]
                        if (!initialized || recentSubsRaw != lastRecentSubsRaw) {
                            lastRecentSubsRaw = recentSubsRaw
                            _recentSubreddits.value = decodeStringList(recentSubsRaw)
                        }

                        val joinedRaw = prefs[KEY_JOINED_TARGETS]
                        if (!initialized || joinedRaw != lastJoinedRaw) {
                            lastJoinedRaw = joinedRaw
                            _joinedTargets.value = joinedRaw
                                ?.map { it.lowercase(Locale.US) }
                                ?.toSet()
                                ?: emptySet()
                        }

                        if (!initialized) {
                            initialized = true
                            initialLoadComplete.complete(Unit)
                        }
                    }
            } finally {
                initialLoadComplete.complete(Unit)
            }
        }
    }

    suspend fun awaitLoaded() {
        initialLoadComplete.await()
    }

    suspend fun setMuted(muted: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_IS_MUTED] = muted
        }
    }

    suspend fun setDohEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_DOH_ENABLED] = enabled
        }
    }

    suspend fun markSeen(postId: String) {
        val cleanId = postId.trim()
        if (cleanId.isEmpty()) return
        if (cleanId in seenIdLookup) return

        dataStore.edit { prefs ->
            val current = decodeStringList(prefs[KEY_SEEN_IDS_JSON]).toMutableList()
            if (cleanId in current) return@edit
            current.add(cleanId)
            val trimmed = if (current.size > MAX_SEEN_IDS) {
                current.subList(current.size - MAX_SEEN_IDS, current.size).toList()
            } else {
                current
            }
            seenIdLookup = trimmed.toHashSet()
            prefs[KEY_SEEN_IDS_JSON] = json.encodeToString(trimmed)
        }
    }

    suspend fun clearSeen() {
        seenIdLookup = emptySet()
        dataStore.edit { prefs ->
            prefs.remove(KEY_SEEN_IDS_JSON)
        }
    }

    fun isSeen(postId: String): Boolean {
        val cleanId = postId.trim()
        if (cleanId.isEmpty()) return false
        return cleanId in seenIdLookup
    }

    suspend fun addRecentSubreddit(sub: String) {
        val clean = sub.trim()
            .replace(SUBREDDIT_PREFIX_REGEX, "")
            .trim('/')
        if (clean.isEmpty()) return

        dataStore.edit { prefs ->
            val current = decodeStringList(prefs[KEY_RECENT_SUBS_JSON])
                .filterNot { it.equals(clean, ignoreCase = true) }
            val updated = (listOf(clean) + current).take(MAX_RECENT_SUBREDDITS)
            prefs[KEY_RECENT_SUBS_JSON] = json.encodeToString(updated)
        }
    }

    suspend fun removeRecentSubreddit(sub: String) {
        val clean = sub.trim()
            .replace(SUBREDDIT_PREFIX_REGEX, "")
            .trim('/')
        if (clean.isEmpty()) return

        dataStore.edit { prefs ->
            val updated = decodeStringList(prefs[KEY_RECENT_SUBS_JSON])
                .filterNot { it.equals(clean, ignoreCase = true) }
            prefs[KEY_RECENT_SUBS_JSON] = json.encodeToString(updated)
        }
    }

    suspend fun clearRecentSubreddits() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_RECENT_SUBS_JSON)
        }
    }

    suspend fun setTargetJoined(key: String, joined: Boolean) {
        val normalized = key.trim().lowercase(Locale.US)
        if (normalized.isEmpty()) return

        dataStore.edit { prefs ->
            val next = (prefs[KEY_JOINED_TARGETS] ?: emptySet()).toMutableSet()
            if (joined) {
                next.add(normalized)
            } else {
                next.remove(normalized)
            }
            prefs[KEY_JOINED_TARGETS] = next
        }
    }

    suspend fun mergeJoinedTargets(keys: Collection<String>) {
        if (keys.isEmpty()) return
        val normalized = keys.mapNotNull { raw ->
            raw.trim().lowercase(Locale.US).takeIf { it.isNotEmpty() }
        }
        if (normalized.isEmpty()) return

        dataStore.edit { prefs ->
            val current = prefs[KEY_JOINED_TARGETS] ?: emptySet()
            val next = current + normalized
            if (next.size != current.size) {
                prefs[KEY_JOINED_TARGETS] = next
            }
        }
    }

    suspend fun replaceJoinedTargets(keys: Collection<String>) {
        val normalized = keys.mapNotNull { raw ->
            raw.trim().lowercase(Locale.US).takeIf { it.isNotEmpty() }
        }.toSet()

        dataStore.edit { prefs ->
            if (normalized.isEmpty()) {
                prefs.remove(KEY_JOINED_TARGETS)
            } else {
                prefs[KEY_JOINED_TARGETS] = normalized
            }
        }
    }

    suspend fun clearJoinedTargets() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_JOINED_TARGETS)
        }
    }

    fun isTargetJoined(key: String): Boolean {
        val normalized = key.trim().lowercase(Locale.US)
        return normalized.isNotEmpty() && normalized in joinedTargets.value
    }

    private fun decodeStringList(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            json.decodeFromString<List<String>>(raw)
        }.getOrDefault(emptyList())
    }
}
