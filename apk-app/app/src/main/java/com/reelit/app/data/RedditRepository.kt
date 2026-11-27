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

    suspend fun fetchJson(
        url: String,
        isAuthEndpoint: Boolean = false,
        bustCache: Boolean = false,
        markExpiredOnAuthError: Boolean = true
    ): JsonElement = withContext(Dispatchers.IO) {
        val normalizedPrimary = normalizeUrl(url)
        val primaryUrl = appendQueryParams(normalizedPrimary, bustCache = bustCache)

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
                val fallbackUrl = appendQueryParams(swapped, bustCache = bustCache)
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
            if (code == 401) {
                if (markExpiredOnAuthError && (sessionManager.sessionInfo.value.isAuthenticated || sessionManager.hasSessionCookie())) {
                    sessionManager.markExpired("Reddit returned HTTP 401. Please sign in again.")
                }
                throw RedditAuthException(
                    "Reddit returned HTTP 401. Sign in to continue.",
                    401
                )
            }

            if (code == 403) {
                val errorBody = res.body?.string().orEmpty()
                val errObj = runCatching { json.parseToJsonElement(errorBody).asObjectOrNull() }.getOrNull()
                val reason = errObj?.str("reason").orEmpty()
                val message = errObj?.str("message").orEmpty()
                val reasonLower = reason.lowercase(Locale.US)
                val messageLower = message.lowercase(Locale.US)

                val isCommunityRestriction = reasonLower in setOf(
                    "private", "quarantined", "banned", "gated", "gold_only", "employees_only"
                ) || messageLower.contains("private") ||
                    messageLower.contains("quarantined") ||
                    messageLower.contains("banned") ||
                    messageLower.contains("restricted")

                val isExplicitAuthFailure = isAuthEndpoint ||
                    reasonLower == "user_required" ||
                    messageLower.contains("unauthorized") ||
                    messageLower.contains("session") ||
                    messageLower.contains("login")

                if (isExplicitAuthFailure && !isCommunityRestriction) {
                    if (markExpiredOnAuthError && (sessionManager.sessionInfo.value.isAuthenticated || sessionManager.hasSessionCookie())) {
                        sessionManager.markExpired("Reddit returned HTTP 403. Please sign in again.")
                    }
                    throw RedditAuthException(
                        "Reddit returned HTTP 403. Sign in to continue.",
                        403
                    )
                }

                val detail = when {
                    reason.isNotBlank() && message.isNotBlank() -> "$message ($reason)"
                    reason.isNotBlank() -> "Access denied ($reason)"
                    message.isNotBlank() -> message
                    looksLikeHtml(res, errorBody) -> "Reddit blocked this request (HTTP 403)."
                    else -> "Access denied to this community or resource (HTTP 403)."
                }
                DebugLogger.log(TAG, "HTTP 403 on $normalizedPrimary (non-auth): $detail")
                throw IOException(detail)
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

            if (looksLikeHtml(res, body)) {
                val redirectedToLogin = isLoginRedirect(res, body)
                DebugLogger.log(
                    TAG,
                    "HTML response instead of JSON for $normalizedPrimary (finalUrl=${res.request.url}, loginRedirect=$redirectedToLogin)"
                )
                if (redirectedToLogin && isAuthEndpoint) {
                    if (markExpiredOnAuthError && (sessionManager.sessionInfo.value.isAuthenticated || sessionManager.hasSessionCookie())) {
                        sessionManager.markExpired("Reddit redirected to login. Please sign in again.")
                    }
                    throw RedditAuthException("Reddit redirected to login. Sign in to continue.", 401)
                }
                val htmlErrMsg = if (redirectedToLogin) {
                    "Reddit requires sign-in to view this page."
                } else {
                    "Reddit returned an HTML block or challenge page instead of JSON."
                }
                throw IOException(htmlErrMsg)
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
            val element = fetchJson("https://www.reddit.com/api/me.json", isAuthEndpoint = true)
            val data = element.asObjectOrNull()?.obj("data")
            val username = data?.str("name")?.takeIf { it.isNotBlank() }
            var modhash = data?.str("modhash")?.takeIf { it.isNotBlank() }

            if (username != null && modhash == null) {
                modhash = runCatching {
                    fetchJson(
                        "https://old.reddit.com/api/me.json",
                        isAuthEndpoint = false,
                        markExpiredOnAuthError = false
                    )
                        .asObjectOrNull()
                        ?.obj("data")
                        ?.str("modhash")
                        ?.takeIf { it.isNotBlank() }
                }.getOrElse { err ->
                    if (err is CancellationException) throw err
                    DebugLogger.error(TAG, "old.reddit.com/api/me.json modhash lookup failed", err)
                    null
                }
            }

            if (username != null) {
                sessionManager.updateIdentity(username, modhash)
                DebugLogger.log(TAG, "Verified Reddit session as u/$username")
            } else if (sessionManager.hasSessionCookie()) {
                sessionManager.markExpired("Reddit session expired. Please sign in again.")
            } else {
                sessionManager.markGuest()
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: RedditAuthException) {
            // markExpired already triggered by fetchJson
        } catch (t: Throwable) {
            DebugLogger.error(TAG, "verifySession failed", t)
            if (!previousInfo.username.isNullOrBlank()) {
                sessionManager.updateIdentity(previousInfo.username, previousInfo.modhash)
            } else if (sessionManager.hasSessionCookie()) {
                sessionManager.markExpired("Unable to verify session: ${t.message ?: "network error"}")
            } else {
                sessionManager.markGuest()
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

        val element = fetchJson(url, bustCache = true)
        val data = element.asObjectOrNull()?.obj("data")
        val children = data?.arr("children").orEmpty()
        val nextAfter = data?.strOrNull("after")?.takeIf { !it.equals("null", ignoreCase = true) }

        val items = ArrayList<ReelItem>(children.size)
        val isAuthenticated = sessionManager.sessionInfo.value.isAuthenticated
        val discoveredHomeSubs = if (target.type == FeedType.HOME && isAuthenticated) HashSet<String>() else null

        for (child in children) {
            val childObj = child.asObjectOrNull() ?: continue
            val item = RedditClassifier.classifyPost(childObj, screenWidthPx) ?: continue
            items.add(item)
            if (discoveredHomeSubs != null && item.userIsSubscriber && item.subreddit.isNotBlank()) {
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
            val apiPath = if (save) "/api/save" else "/api/unsave"

            val formBuilder = FormBody.Builder()
                .add("id", item.fullname)
                .add("api_type", "json")
            if (modhash.isNotBlank()) {
                formBuilder.add("uh", modhash)
            }

            executeAuthenticatedPost(
                apiPath = apiPath,
                formBody = formBuilder.build(),
                modhash = modhash,
                authErrorMessage = "Sign in to save posts",
                actionFailureMessage = "Failed to ${if (save) "save" else "unsave"} post"
            )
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

            val postResult = executeAuthenticatedPost(
                apiPath = "/api/subscribe",
                formBody = formBuilder.build(),
                modhash = modhash,
                authErrorMessage = "Sign in to join or follow",
                actionFailureMessage = "Failed to ${if (subscribe) "join" else "leave"} $srName"
            )
            if (postResult.isFailure) {
                return@withContext postResult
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
            var completedAllPages = false

            for (page in 0 until MAX_SUBSCRIPTION_PAGES) {
                val url = buildString {
                    append("https://www.reddit.com/subreddits/mine/subscriber.json?limit=100")
                    if (!after.isNullOrBlank()) {
                        append("&after=")
                        append(urlEncode(after!!))
                    }
                }

                val root = fetchJson(url, isAuthEndpoint = true).asObjectOrNull() ?: break
                val data = root.obj("data") ?: break
                val children = data.arr("children").orEmpty()
                if (children.isEmpty()) {
                    completedAllPages = true
                    break
                }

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
                if (after == null) {
                    completedAllPages = true
                    break
                }
            }

            if (completedAllPages) {
                localStore.replaceJoinedTargets(collected)
                DebugLogger.log(TAG, "Synced ${collected.size} user subscriptions (replaced)")
            } else if (collected.isNotEmpty()) {
                localStore.mergeJoinedTargets(collected)
                DebugLogger.log(TAG, "Synced ${collected.size} user subscriptions (merged partial)")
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
                    val url = "https://www.reddit.com/r/${encodePathSegment(clean)}/about.json"
                    val data = fetchJson(url).asObjectOrNull()?.obj("data")
                    data?.boolOrNull("user_is_subscriber")
                }
                FeedType.USER -> {
                    val url = "https://www.reddit.com/user/${encodePathSegment(clean)}/about.json"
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
            withoutQuery.startsWith("http://", ignoreCase = true) ->
                "https://" + withoutQuery.substring(7)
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

        parseCommentList(children, fallbackDepth = 0, seenIds = HashSet())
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
                append(encodePathSegment(cleanUser))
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
                    append(encodePathSegment(cleanSub))
                    if (effectiveSort != SortOption.HOT) {
                        append('/')
                        append(encodePathSegment(effectiveSort.apiValue))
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
        fallbackDepth: Int,
        seenIds: MutableSet<String> = HashSet()
    ): List<CommentNode> {
        val nodes = ArrayList<CommentNode>(children.size)
        for (child in children) {
            val childObj = child.asObjectOrNull() ?: continue
            if (childObj.str("kind") != "t1") continue
            val data = childObj.obj("data") ?: continue

            val id = data.str("id")
            if (id.isBlank() || !seenIds.add(id)) continue

            val depth = data.intOrNull("depth") ?: fallbackDepth

            // In Reddit JSON, `replies` is either "" (JsonPrimitive) or a Listing JsonObject
            val repliesObj = data["replies"] as? JsonObject
            val replyChildren = repliesObj?.obj("data")?.arr("children").orEmpty()
            val nestedReplies = if (replyChildren.isNotEmpty()) {
                parseCommentList(replyChildren, fallbackDepth = depth + 1, seenIds = seenIds)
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

    private fun executeAuthenticatedPost(
        apiPath: String,
        formBody: FormBody,
        modhash: String,
        authErrorMessage: String,
        actionFailureMessage: String
    ): Result<Unit> {
        val hosts = listOf("https://www.reddit.com", "https://old.reddit.com")
        var lastError: Throwable? = null

        for ((index, host) in hosts.withIndex()) {
            val isPrimary = index == 0
            val requestBuilder = Request.Builder()
                .url("$host$apiPath")
                .post(formBody)
                .header("Accept", "application/json")
                .header("Origin", host)
                .header("Referer", "$host/")
            if (modhash.isNotBlank()) {
                requestBuilder.header("X-Modhash", modhash)
            }

            try {
                networkModule.getRedditClient().newCall(requestBuilder.build()).execute().use { res ->
                    val code = res.code
                    val resText = res.body?.string().orEmpty()
                    val redirectedToLogin = isLoginRedirect(res, resText)
                    val isHtml = looksLikeHtml(res, resText)

                    val shouldFallback = isPrimary && (
                        code == 401 || code == 403 || code == 404 || code >= 500 || isHtml || redirectedToLogin
                    )
                    if (shouldFallback) {
                        DebugLogger.log(
                            TAG,
                            "POST $host$apiPath returned HTTP $code (html=$isHtml, loginRedirect=$redirectedToLogin), falling back to old.reddit.com"
                        )
                        return@use
                    }

                    if (code == 401 || code == 403 || redirectedToLogin || isHtml) {
                        val authCode = if (code == 401 || code == 403) code else 401
                        sessionManager.markExpired("$authErrorMessage (HTTP $authCode)")
                        return Result.failure(
                            RedditAuthException("$authErrorMessage (HTTP $authCode)", authCode)
                        )
                    }

                    if (!res.isSuccessful) {
                        return Result.failure(IOException("$actionFailureMessage (HTTP $code)"))
                    }

                    if (resText.isNotBlank()) {
                        val parsedObj = runCatching {
                            json.parseToJsonElement(resText).asObjectOrNull()
                        }.getOrNull()
                        val errors = parsedObj?.obj("json")?.arr("errors")
                        if (errors != null && errors.isNotEmpty()) {
                            val errCodes = mutableListOf<String>()
                            val detail = errors.mapNotNull { entry ->
                                val arr = entry.asArrayOrNull()
                                val errCode = (arr?.getOrNull(0) as? JsonPrimitive)?.content.orEmpty()
                                val errMsg = (arr?.getOrNull(1) as? JsonPrimitive)?.content.orEmpty()
                                if (errCode.isNotBlank()) errCodes.add(errCode.uppercase(Locale.US))
                                errMsg.takeIf { it.isNotBlank() } ?: errCode.takeIf { it.isNotBlank() }
                            }.joinToString(", ")

                            if (errCodes.any { it == "USER_REQUIRED" || it == "WRONG_PASSWORD" || it == "BAD_MODHASH" }) {
                                if (isPrimary) {
                                    DebugLogger.log(
                                        TAG,
                                        "POST $host$apiPath returned auth error ($detail), falling back to old.reddit.com"
                                    )
                                    return@use
                                }
                                sessionManager.markExpired("$authErrorMessage ($detail)")
                                return Result.failure(
                                    RedditAuthException("$authErrorMessage ($detail)", 401)
                                )
                            }
                            return Result.failure(
                                IOException("Reddit API Error: ${detail.ifBlank { actionFailureMessage }}")
                            )
                        }
                    }

                    return Result.success(Unit)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                lastError = t
                if (isPrimary) {
                    DebugLogger.error(TAG, "POST $host$apiPath failed, trying fallback", t)
                } else {
                    return Result.failure(t)
                }
            }
        }

        return Result.failure(lastError ?: IOException(actionFailureMessage))
    }

    private suspend fun ensureModhash(): String {
        sessionManager.getModhash()?.takeIf { it.isNotBlank() }?.let { return it }
        val endpoints = listOf(
            "https://www.reddit.com/api/me.json",
            "https://old.reddit.com/api/me.json"
        )
        for (endpoint in endpoints) {
            try {
                val root = fetchJson(
                    endpoint,
                    isAuthEndpoint = false,
                    markExpiredOnAuthError = false
                ).asObjectOrNull()
                val modhash = root?.obj("data")?.str("modhash").orEmpty()
                if (modhash.isNotBlank()) {
                    sessionManager.updateModhashIfPresent(modhash)
                    return modhash
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Best-effort modhash lookup; let executeAuthenticatedPost handle actual auth failure
            }
        }
        return ""
    }

    private fun looksLikeHtml(res: Response, body: String): Boolean {
        val contentType = res.header("Content-Type").orEmpty().lowercase(Locale.US)
        if (contentType.contains("text/html") || contentType.contains("application/xhtml")) {
            return true
        }
        return body.trimStart().startsWith("<")
    }

    private fun isLoginRedirect(res: Response, body: String): Boolean {
        val finalPath = res.request.url.encodedPath.lowercase(Locale.US)
        if (finalPath.contains("/login") || finalPath.contains("/account/login")) {
            return true
        }
        val lowerSnippet = body.take(2048).lowercase(Locale.US)
        return lowerSnippet.contains("action=\"/login") ||
            lowerSnippet.contains("/login?") ||
            lowerSnippet.contains("reddit.com/login")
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

    private fun appendQueryParams(url: String, bustCache: Boolean = false): String {
        val sb = StringBuilder(url)
        if (!url.contains("raw_json=1")) {
            sb.append(if (sb.indexOf("?") >= 0) "&" else "?")
            sb.append("raw_json=1")
        }
        if (bustCache) {
            sb.append(if (sb.indexOf("?") >= 0) "&" else "?")
            sb.append("_t=")
            sb.append(System.currentTimeMillis())
        }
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

    private fun encodePathSegment(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")
}
