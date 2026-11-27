package com.reelit.app.data

import com.reelit.app.auth.SessionManager
import com.reelit.app.data.RedditClassifier.arr
import com.reelit.app.data.RedditClassifier.asArrayOrNull
import com.reelit.app.data.RedditClassifier.asObjectOrNull
import com.reelit.app.data.RedditClassifier.bool
import com.reelit.app.data.RedditClassifier.boolOrNull
import com.reelit.app.data.RedditClassifier.int
import com.reelit.app.data.RedditClassifier.intOrNull
import com.reelit.app.data.RedditClassifier.long
import com.reelit.app.data.RedditClassifier.obj
import com.reelit.app.data.RedditClassifier.str
import com.reelit.app.data.RedditClassifier.strOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.FormBody
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale

class RedditAuthException(
    message: String,
    val httpCode: Int = 401
) : IOException(message)

class RedditRepository(
    private val networkModule: NetworkModule,
    private val sessionManager: SessionManager,
    private val localStore: LocalStore
) {

    companion object {
        private const val TAG = "RedditRepo"
        private const val MAX_SUBSCRIPTION_PAGES = 4
        private val DOUBLE_SLASH_REGEX = Regex("([^:])//+")
        private val TARGET_PREFIX_REGEX = Regex("^/?(?:r|u)/", RegexOption.IGNORE_CASE)
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    suspend fun fetchJson(url: String): JsonElement = withContext(Dispatchers.IO) {
        val normalizedPrimary = normalizeUrl(url)
        val primaryUrl = appendQueryParams(normalizedPrimary)

        var response: Response? = null
        var lastError: Throwable? = null

        try {
            response = executeGet(primaryUrl)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            lastError = t
            DebugLogger.error(TAG, "Primary fetch failed for $normalizedPrimary", t)
        }

        val shouldFallback = response == null || response.code == 404 || response.code >= 500
        if (shouldFallback) {
            val swapped = swapRedditHost(normalizedPrimary)
            if (swapped != null) {
                val fallbackUrl = appendQueryParams(swapped)
                try {
                    DebugLogger.log(TAG, "Falling back to $swapped")
                    val fallbackRes = executeGet(fallbackUrl)
                    if (fallbackRes.isSuccessful || response == null) {
                        response?.close()
                        response = fallbackRes
                    } else {
                        fallbackRes.close()
                    }
                } catch (ce: CancellationException) {
                    response?.close()
                    throw ce
                } catch (t: Throwable) {
                    if (lastError == null) lastError = t
                    DebugLogger.error(TAG, "Fallback fetch failed for $swapped", t)
                }
            }
        }

        val finalResponse = response ?: throw IOException(
            "Network error connecting to Reddit: ${lastError?.message ?: "Unknown error"}",
            lastError
        )

        finalResponse.use { res ->
            val code = res.code
            if (code == 401 || code == 403) {
                if (sessionManager.sessionInfo.value.isAuthenticated || sessionManager.hasSessionCookie()) {
                    sessionManager.markExpired("Reddit returned HTTP $code. Please sign in again.")
                }
                throw RedditAuthException(
                    "Reddit returned HTTP $code. Sign in to continue.",
                    code
                )
            }

            if (code == 429) {
                throw IOException("Reddit rate limit reached (HTTP 429). Please wait a few seconds.")
            }

            if (!res.isSuccessful) {
                throw IOException("Reddit request failed: HTTP $code ${res.message}")
            }

            val body = res.body?.string().orEmpty()
            if (body.isBlank()) {
                throw IOException("Empty response from Reddit ($normalizedPrimary)")
            }

            val parsed = try {
                json.parseToJsonElement(body)
            } catch (e: Exception) {
                throw IOException("Invalid JSON from Reddit: ${e.message}", e)
            }

            val obj = parsed.asObjectOrNull()
            if (obj != null) {
                val errorEl = obj["error"]
                if (errorEl != null && errorEl !is JsonNull) {
                    val errText = if (errorEl is JsonPrimitive) errorEl.content else errorEl.toString()
                    if (errText.isNotBlank() && errText != "0" && errText != "false") {
                        val detail = obj.str("message").ifBlank { errText }
                        throw IOException("Reddit API Error: $detail")
                    }
                }

                val modhash = obj.obj("data")?.str("modhash")
                sessionManager.updateModhashIfPresent(modhash)
            }

            parsed
        }
    }

    suspend fun verifySession(): SessionInfo = withContext(Dispatchers.IO) {
        if (!sessionManager.hasSessionCookie()) {
            sessionManager.markGuest()
            return@withContext sessionManager.sessionInfo.value
        }

        val previousInfo = sessionManager.sessionInfo.value
        sessionManager.markChecking()

        try {
            val element = fetchJson("https://www.reddit.com/api/me.json")
            val data = element.asObjectOrNull()?.obj("data")
            val username = data?.str("name")?.takeIf { it.isNotBlank() }
            val modhash = data?.str("modhash")?.takeIf { it.isNotBlank() }

            if (username != null) {
                sessionManager.updateIdentity(username, modhash)
                DebugLogger.log(TAG, "Verified Reddit session as u/$username")
            } else {
                sessionManager.markExpired("Reddit session expired. Please sign in again.")
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: RedditAuthException) {
            // markExpired already triggered by fetchJson
        } catch (t: Throwable) {
            DebugLogger.error(TAG, "verifySession failed", t)
            if (!previousInfo.username.isNullOrBlank()) {
                sessionManager.updateIdentity(previousInfo.username, previousInfo.modhash)
            } else {
                sessionManager.markExpired("Unable to verify session: ${t.message ?: "network error"}")
            }
        }

        sessionManager.sessionInfo.value
    }

    suspend fun fetchFeed(
        target: FeedTarget,
        sort: SortOption,
        timeFilter: TimeFilter,
        after: String?,
        limit: Int = 25,
        screenWidthPx: Int = 1080
    ): FeedPageResult = withContext(Dispatchers.IO) {
        val url = buildFeedUrl(
            target = target,
            sort = sort,
            timeFilter = timeFilter,
            after = after,
            limit = limit
        )

        val element = fetchJson(url)
        val data = element.asObjectOrNull()?.obj("data")
        val children = data?.arr("children").orEmpty()
        val nextAfter = data?.strOrNull("after")?.takeIf { !it.equals("null", ignoreCase = true) }

        val items = ArrayList<ReelItem>(children.size)
        val discoveredHomeSubs = if (target.type == FeedType.HOME) HashSet<String>() else null

        for (child in children) {
            val childObj = child.asObjectOrNull() ?: continue
            val item = RedditClassifier.classifyPost(childObj, screenWidthPx) ?: continue
            items.add(item)
            if (discoveredHomeSubs != null && item.subreddit.isNotBlank()) {
                discoveredHomeSubs.add(item.subredditKey)
            }
        }

        if (!discoveredHomeSubs.isNullOrEmpty()) {
            localStore.mergeJoinedTargets(discoveredHomeSubs)
        }

        FeedPageResult(
            items = items,
            after = nextAfter,
            hasMore = !nextAfter.isNullOrBlank() && children.isNotEmpty()
        )
    }

    suspend fun setSaved(item: ReelItem, save: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val modhash = ensureModhash()
            val endpoint = if (save) {
                "https://www.reddit.com/api/save"
            } else {
                "https://www.reddit.com/api/unsave"
            }

            val body = FormBody.Builder()
                .add("id", item.fullname)
                .add("uh", modhash)
                .build()

            val request = Request.Builder()
                .url(endpoint)
                .post(body)
                .header("Accept", "application/json")
                .build()

            networkModule.getRedditClient().newCall(request).execute().use { res ->
                if (res.code == 401 || res.code == 403) {
                    sessionManager.markExpired("Sign in to save posts (HTTP ${res.code})")
                    return@withContext Result.failure(
                        RedditAuthException("Sign in to save posts (HTTP ${res.code})", res.code)
                    )
                }
                if (!res.isSuccessful) {
                    return@withContext Result.failure(
                        IOException("Failed to ${if (save) "save" else "unsave"} post (HTTP ${res.code})")
                    )
                }
            }

            Result.success(Unit)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            DebugLogger.error(TAG, "setSaved($save) failed for ${item.id}", t)
            Result.failure(t)
        }
    }

    suspend fun setSubscribed(
        targetType: FeedType,
        name: String,
        subscribe: Boolean
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val rawTrimmed = name.trim()
            val cleanName = rawTrimmed.replace(TARGET_PREFIX_REGEX, "").trim('/')
            if (cleanName.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("Target name is empty"))
            }

            val isUser = targetType == FeedType.USER ||
                rawTrimmed.startsWith("u/", ignoreCase = true) ||
                rawTrimmed.startsWith("/u/", ignoreCase = true) ||
                cleanName.startsWith("u_", ignoreCase = true)

            val srName = if (isUser && !cleanName.startsWith("u_", ignoreCase = true)) {
                "u_$cleanName"
            } else {
                cleanName
            }

            val modhash = ensureModhash()
            val formBuilder = FormBody.Builder()
                .add("action", if (subscribe) "sub" else "unsub")
                .add("sr_name", srName)
                .add("api_type", "json")
                .add("skip_initial_defaults", "true")
            if (modhash.isNotBlank()) {
                formBuilder.add("uh", modhash)
            }

            val request = Request.Builder()
                .url("https://www.reddit.com/api/subscribe")
                .post(formBuilder.build())
                .header("Accept", "application/json")
                .build()

            networkModule.getRedditClient().newCall(request).execute().use { res ->
                if (res.code == 401 || res.code == 403) {
                    sessionManager.markExpired("Sign in to join or follow (HTTP ${res.code})")
                    return@withContext Result.failure(
                        RedditAuthException("Sign in to join or follow (HTTP ${res.code})", res.code)
                    )
                }
                if (!res.isSuccessful) {
                    return@withContext Result.failure(
                        IOException("Failed to ${if (subscribe) "join" else "leave"} $srName (HTTP ${res.code})")
                    )
                }

                val resText = res.body?.string().orEmpty()
                if (resText.isNotBlank()) {
                    val errors = runCatching {
                        json.parseToJsonElement(resText)
                            .asObjectOrNull()
                            ?.obj("json")
                            ?.arr("errors")
                    }.getOrNull()

                    if (errors != null && errors.isNotEmpty()) {
                        val detail = errors.mapNotNull { entry ->
                            val arr = entry.asArrayOrNull()
                            val msg = arr?.getOrNull(1) as? JsonPrimitive
                            val code = arr?.getOrNull(0) as? JsonPrimitive
                            msg?.content?.takeIf { it.isNotBlank() } ?: code?.content
                        }.joinToString(", ")
                        return@withContext Result.failure(
                            IOException("Reddit API Error: ${detail.ifBlank { "Subscription failed" }}")
                        )
                    }
                }
            }

            val canonicalName = if (isUser && cleanName.startsWith("u_", ignoreCase = true)) {
                cleanName.substring(2)
            } else {
                cleanName
            }
            val key = if (isUser) {
                "user:${canonicalName.lowercase(Locale.US)}"
            } else {
                "sub:${canonicalName.lowercase(Locale.US)}"
            }
            localStore.setTargetJoined(key, subscribe)

            Result.success(Unit)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            DebugLogger.error(TAG, "setSubscribed($subscribe) failed for $name", t)
            Result.failure(t)
        }
    }

    suspend fun syncUserSubscriptions() = withContext(Dispatchers.IO) {
        if (!sessionManager.hasSessionCookie()) return@withContext
        try {
            var after: String? = null
            val collected = HashSet<String>()

            for (page in 0 until MAX_SUBSCRIPTION_PAGES) {
                val url = buildString {
                    append("https://www.reddit.com/subreddits/mine/subscriber.json?limit=100")
                    if (!after.isNullOrBlank()) {
                        append("&after=")
                        append(urlEncode(after!!))
                    }
                }

                val root = fetchJson(url).asObjectOrNull() ?: break
                val data = root.obj("data") ?: break
                val children = data.arr("children").orEmpty()
                if (children.isEmpty()) break

                for (child in children) {
                    val displayName = child.asObjectOrNull()?.obj("data")?.str("display_name")
                    if (displayName.isNullOrBlank()) continue
                    if (displayName.startsWith("u_", ignoreCase = true)) {
                        collected.add("user:${displayName.substring(2).lowercase(Locale.US)}")
                    } else {
                        collected.add("sub:${displayName.lowercase(Locale.US)}")
                    }
                }

                after = data.strOrNull("after")?.takeIf { !it.equals("null", ignoreCase = true) }
                if (after == null) break
            }

            if (collected.isNotEmpty()) {
                localStore.mergeJoinedTargets(collected)
                DebugLogger.log(TAG, "Synced ${collected.size} user subscriptions")
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            DebugLogger.error(TAG, "syncUserSubscriptions failed", t)
        }
    }

    suspend fun checkTargetSubscribed(target: FeedTarget): Boolean? = withContext(Dispatchers.IO) {
        val clean = target.cleanValue
        val key = target.targetKey ?: return@withContext null
        if (clean.isBlank()) return@withContext null

        try {
            val isSubscribed: Boolean? = when (target.type) {
                FeedType.HOME -> null
                FeedType.SUBREDDIT -> {
                    val url = "https://www.reddit.com/r/${urlEncode(clean)}/about.json"
                    val data = fetchJson(url).asObjectOrNull()?.obj("data")
                    data?.boolOrNull("user_is_subscriber")
                }
                FeedType.USER -> {
                    val url = "https://www.reddit.com/user/${urlEncode(clean)}/about.json"
                    val subMeta = fetchJson(url).asObjectOrNull()?.obj("data")?.obj("subreddit")
                    subMeta?.boolOrNull("user_is_subscriber")
                }
            }

            if (isSubscribed != null) {
                localStore.setTargetJoined(key, isSubscribed)
            }
            isSubscribed
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            DebugLogger.error(TAG, "checkTargetSubscribed failed for ${target.displayTitle}", t)
            null
        }
    }

    suspend fun searchSubreddits(query: String, limit: Int = 8): List<SubredditResult> =
        withContext(Dispatchers.IO) {
            val clean = query.trim().replace(TARGET_PREFIX_REGEX, "").trim('/')
            if (clean.isEmpty()) return@withContext emptyList()

            // Primary: autocomplete v2
            try {
                val url = "https://www.reddit.com/api/subreddit_autocomplete_v2.json" +
                    "?query=${urlEncode(clean)}&include_over_18=true&include_profiles=false&limit=$limit"
                val children = fetchJson(url).asObjectOrNull()?.obj("data")?.arr("children").orEmpty()
                val results = parseSubredditResults(children, skipProfiles = true)
                if (results.isNotEmpty()) return@withContext results
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                DebugLogger.error(TAG, "subreddit_autocomplete_v2 failed, trying fallback", t)
            }

            // Fallback: /subreddits/search.json
            try {
                val fallbackUrl = "https://old.reddit.com/subreddits/search.json" +
                    "?q=${urlEncode(clean)}&limit=$limit"
                val children = fetchJson(fallbackUrl).asObjectOrNull()?.obj("data")?.arr("children").orEmpty()
                parseSubredditResults(children, skipProfiles = true)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                DebugLogger.error(TAG, "subreddits/search fallback failed", t)
                emptyList()
            }
        }

    suspend fun fetchComments(permalink: String): List<CommentNode> = withContext(Dispatchers.IO) {
        val cleanPermalink = permalink.trim()
        if (cleanPermalink.isEmpty()) return@withContext emptyList()

        val withoutQuery = cleanPermalink.substringBefore('?').substringBefore('#').trimEnd('/')
        val baseUrl = when {
            withoutQuery.startsWith("http://", ignoreCase = true) ||
                withoutQuery.startsWith("https://", ignoreCase = true) -> withoutQuery
            withoutQuery.startsWith("/") -> "https://www.reddit.com$withoutQuery"
            else -> "https://www.reddit.com/$withoutQuery"
        }
        val endpoint = if (baseUrl.endsWith(".json", ignoreCase = true)) {
            "$baseUrl?raw_json=1"
        } else {
            "$baseUrl.json?raw_json=1"
        }

        val root = fetchJson(endpoint)
        val listings = root.asArrayOrNull() ?: return@withContext emptyList()
        val commentsListing = listings.getOrNull(1)?.asObjectOrNull() ?: return@withContext emptyList()
        val children = commentsListing.obj("data")?.arr("children").orEmpty()

        parseCommentList(children, fallbackDepth = 0)
    }

    private fun buildFeedUrl(
        target: FeedTarget,
        sort: SortOption,
        timeFilter: TimeFilter,
        after: String?,
        limit: Int
    ): String {
        val effectiveSort = target.coerceSort(sort)

        if (target.type == FeedType.USER) {
            val cleanUser = target.cleanValue
            return buildString {
                append("https://old.reddit.com/user/")
                append(urlEncode(cleanUser))
                append("/submitted/.json?limit=")
                append(limit)
                append("&raw_json=1&sort=")
                append(urlEncode(effectiveSort.apiValue))
                if (effectiveSort == SortOption.TOP) {
                    append("&t=")
                    append(urlEncode(timeFilter.apiValue))
                }
                if (!after.isNullOrBlank()) {
                    append("&after=")
                    append(urlEncode(after))
                }
            }
        }

        val path = when (target.type) {
            FeedType.SUBREDDIT -> {
                val cleanSub = target.cleanValue
                buildString {
                    append("/r/")
                    append(urlEncode(cleanSub))
                    if (effectiveSort != SortOption.HOT) {
                        append('/')
                        append(urlEncode(effectiveSort.apiValue))
                    }
                }
            }
            FeedType.HOME -> when (effectiveSort) {
                SortOption.BEST -> "/best"
                SortOption.NEW, SortOption.TOP, SortOption.RISING -> "/${effectiveSort.apiValue}"
                SortOption.HOT -> ""
            }
            FeedType.USER -> ""
        }

        return buildString {
            append("https://old.reddit.com")
            append(path)
            append("/.json?limit=")
            append(limit)
            append("&raw_json=1")
            if (effectiveSort == SortOption.TOP) {
                append("&t=")
                append(urlEncode(timeFilter.apiValue))
            }
            if (!after.isNullOrBlank()) {
                append("&after=")
                append(urlEncode(after))
            }
        }
    }

    private fun parseSubredditResults(
        children: List<JsonElement>,
        skipProfiles: Boolean
    ): List<SubredditResult> {
        val results = ArrayList<SubredditResult>(children.size)
        for (child in children) {
            val data = child.asObjectOrNull()?.obj("data") ?: continue
            val displayName = data.str("display_name")
            if (displayName.isBlank()) continue
            if (skipProfiles && data.str("name").startsWith("t2_")) continue

            val prefixed = data.str("display_name_prefixed").ifBlank { "r/$displayName" }
            val rawIcon = data.str("community_icon").ifBlank { data.str("icon_img") }
            val cleanIcon = rawIcon
                .takeIf { it.isNotBlank() }
                ?.let { RedditClassifier.cleanUrl(it).substringBefore('?') }
                ?.takeIf { it.startsWith("http", ignoreCase = true) }

            results.add(
                SubredditResult(
                    displayName = displayName,
                    displayNamePrefixed = prefixed,
                    subscribers = data.intOrNull("subscribers"),
                    title = data.str("title"),
                    over18 = data.bool("over_18") || data.bool("over18"),
                    iconUrl = cleanIcon
                )
            )
        }
        return results
    }

    private fun parseCommentList(
        children: List<JsonElement>,
        fallbackDepth: Int
    ): List<CommentNode> {
        val nodes = ArrayList<CommentNode>(children.size)
        for (child in children) {
            val childObj = child.asObjectOrNull() ?: continue
            if (childObj.str("kind") != "t1") continue
            val data = childObj.obj("data") ?: continue

            val id = data.str("id")
            if (id.isBlank()) continue

            val depth = data.intOrNull("depth") ?: fallbackDepth

            // In Reddit JSON, `replies` is either "" (JsonPrimitive) or a Listing JsonObject
            val repliesObj = data["replies"] as? JsonObject
            val replyChildren = repliesObj?.obj("data")?.arr("children").orEmpty()
            val nestedReplies = if (replyChildren.isNotEmpty()) {
                parseCommentList(replyChildren, fallbackDepth = depth + 1)
            } else {
                emptyList()
            }

            nodes.add(
                CommentNode(
                    id = id,
                    name = data.str("name").ifBlank { "t1_$id" },
                    author = data.str("author").ifBlank { "[deleted]" },
                    body = data.str("body"),
                    score = data.int("score"),
                    scoreHidden = data.bool("score_hidden"),
                    createdUtc = data.long("created_utc"),
                    isSubmitter = data.bool("is_submitter"),
                    stickied = data.bool("stickied"),
                    distinguished = data.strOrNull("distinguished"),
                    authorFlairText = data.strOrNull("author_flair_text"),
                    depth = depth,
                    replies = nestedReplies
                )
            )
        }
        return nodes
    }

    private suspend fun ensureModhash(): String {
        sessionManager.getModhash()?.takeIf { it.isNotBlank() }?.let { return it }
        return try {
            val root = fetchJson("https://www.reddit.com/api/me.json").asObjectOrNull()
            val data = root?.obj("data")
            val modhash = data?.str("modhash").orEmpty()
            if (modhash.isNotBlank()) {
                sessionManager.updateModhashIfPresent(modhash)
            }
            modhash
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            ""
        }
    }

    private fun executeGet(url: String): Response {
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/json")
            .header("Cache-Control", "no-cache")
            .build()
        return networkModule.getRedditClient().newCall(request).execute()
    }

    private fun normalizeUrl(url: String): String {
        return url.trim().replace(DOUBLE_SLASH_REGEX, "$1/")
    }

    private fun appendQueryParams(url: String): String {
        val sb = StringBuilder(url)
        if (!url.contains("raw_json=1")) {
            sb.append(if (sb.indexOf("?") >= 0) "&" else "?")
            sb.append("raw_json=1")
        }
        sb.append(if (sb.indexOf("?") >= 0) "&" else "?")
        sb.append("_t=")
        sb.append(System.currentTimeMillis())
        return sb.toString()
    }

    private fun swapRedditHost(url: String): String? {
        return when {
            url.contains("old.reddit.com", ignoreCase = true) ->
                url.replace("old.reddit.com", "www.reddit.com", ignoreCase = true)
            url.contains("www.reddit.com", ignoreCase = true) ->
                url.replace("www.reddit.com", "old.reddit.com", ignoreCase = true)
            else -> null
        }
    }

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")
}
