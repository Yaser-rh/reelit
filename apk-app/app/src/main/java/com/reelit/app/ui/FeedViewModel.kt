package com.reelit.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.reelit.app.ReelitApp
import com.reelit.app.data.CommentNode
import com.reelit.app.data.DebugLogger
import com.reelit.app.data.FeedSnapshot
import com.reelit.app.data.FeedTarget
import com.reelit.app.data.FeedType
import com.reelit.app.data.MediaType
import com.reelit.app.data.RedditAuthException
import com.reelit.app.data.ReelItem
import com.reelit.app.data.SessionInfo
import com.reelit.app.data.SortOption
import com.reelit.app.data.SourceType
import com.reelit.app.data.SubredditResult
import com.reelit.app.data.TimeFilter
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

data class FeedUiState(
    val target: FeedTarget = FeedTarget.HOME,
    val sort: SortOption = SortOption.BEST,
    val timeFilter: TimeFilter = TimeFilter.DAY,
    val items: List<ReelItem> = emptyList(),
    val currentIndex: Int = 0,
    val restoreScrollToken: Long = 0L,
    val after: String? = null,
    val hasMore: Boolean = true,
    val isInitialLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val isLoadingMore: Boolean = false,
    val error: String? = null,
    val needsReauth: Boolean = false,
    val canPopBack: Boolean = false,
    val toastMessage: String? = null,
    val isDownloading: Boolean = false,
    val searchQuery: String = "",
    val searchResults: List<SubredditResult> = emptyList(),
    val isSearching: Boolean = false,
    val commentsItem: ReelItem? = null,
    val comments: List<CommentNode> = emptyList(),
    val isLoadingComments: Boolean = false,
    val commentsError: String? = null,
    val cacheSizeBytes: Long = 0L
)

class FeedViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as ReelitApp
    val sessionManager = app.sessionManager
    val localStore = app.localStore
    val playerPool = app.playerPool
    private val repository = app.redditRepository
    private val redgifsResolver = app.redgifsResolver
    private val networkModule = app.networkModule
    private val mediaDownloader = app.mediaDownloader

    private val _uiState = MutableStateFlow(FeedUiState())
    val uiState: StateFlow<FeedUiState> = _uiState.asStateFlow()

    val sessionInfo: StateFlow<SessionInfo> = sessionManager.sessionInfo
    val isMuted: StateFlow<Boolean> = localStore.isMuted
    val dohEnabled: StateFlow<Boolean> = localStore.dohEnabled
    val seenIds: StateFlow<List<String>> = localStore.seenIds
    val recentSubreddits: StateFlow<List<String>> = localStore.recentSubreddits
    val joinedTargets: StateFlow<Set<String>> = localStore.joinedTargets
    val debugLogs: StateFlow<List<String>> = DebugLogger.logs

    private val feedGen = AtomicLong(0L)
    private val feedStack = ArrayDeque<FeedSnapshot>()
    private val resolvingIds = ConcurrentHashMap.newKeySet<String>()
    private var searchJob: Job? = null
    private var toastJob: Job? = null
    private var commentsJob: Job? = null
    private var screenWidthPx: Int = 1080

    init {
        viewModelScope.launch {
            localStore.dohEnabled.collect { enabled ->
                if (networkModule.isDohEnabled() != enabled) {
                    networkModule.setDohEnabled(enabled)
                }
            }
        }
        bootstrap()
    }

    fun updateScreenWidth(widthPx: Int) {
        if (widthPx > 0) {
            screenWidthPx = widthPx.coerceAtMost(1080)
        }
    }

    private fun bootstrap() {
        viewModelScope.launch {
            val session = repository.verifySession()
            val startTarget = if (session.isAuthenticated) FeedTarget.HOME else FeedTarget.POPULAR
            loadInitialFeed(
                target = startTarget,
                sort = startTarget.defaultSort,
                timeFilter = TimeFilter.DAY,
                clearStack = true
            )
            if (session.isAuthenticated) {
                launch {
                    delay(3_500L)
                    repository.syncUserSubscriptions()
                }
            }
        }
    }

    fun onWebViewLoginSuccess() {
        viewModelScope.launch {
            val session = repository.verifySession()
            if (session.isAuthenticated) {
                showToast("Signed in as u/${session.username}")
                loadInitialFeed(
                    target = FeedTarget.HOME,
                    sort = SortOption.BEST,
                    timeFilter = TimeFilter.DAY,
                    clearStack = true
                )
                launch {
                    delay(2_000L)
                    repository.syncUserSubscriptions()
                }
            } else {
                showToast("Login completed, but session could not be verified")
            }
        }
    }

    fun refreshSession() {
        viewModelScope.launch {
            val session = repository.verifySession()
            if (session.isAuthenticated) {
                showToast("Connected as u/${session.username}")
                repository.syncUserSubscriptions()
            } else {
                showToast("Browsing in Guest Mode")
            }
        }
    }

    fun signOut() {
        viewModelScope.launch {
            sessionManager.signOut()
            localStore.clearJoinedTargets()
            showToast("Signed out")
            loadInitialFeed(
                target = FeedTarget.POPULAR,
                sort = SortOption.HOT,
                timeFilter = TimeFilter.DAY,
                clearStack = true
            )
        }
    }

    fun selectFeed(target: FeedTarget, recordRecent: Boolean = false) {
        if (recordRecent && target.type == FeedType.SUBREDDIT) {
            val clean = target.cleanValue
            if (!clean.equals("popular", ignoreCase = true) && !clean.equals("all", ignoreCase = true)) {
                viewModelScope.launch { localStore.addRecentSubreddit(clean) }
            }
        }
        loadInitialFeed(
            target = target,
            sort = target.defaultSort,
            timeFilter = TimeFilter.DAY,
            clearStack = true
        )
    }

    fun openSubredditFromCard(subreddit: String) {
        val clean = subreddit.trim().replace(Regex("^/?r/", RegexOption.IGNORE_CASE), "")
        if (clean.isBlank()) return
        selectFeed(FeedTarget.subreddit(clean), recordRecent = true)
    }

    fun openCreatorProfile(author: String) {
        val clean = author.trim().replace(Regex("^/?u/", RegexOption.IGNORE_CASE), "")
        if (clean.isBlank() || clean == "[deleted]") return
        val current = _uiState.value
        if (current.target.type == FeedType.USER && current.target.cleanValue.equals(clean, ignoreCase = true)) {
            return
        }
        feedStack.addLast(
            FeedSnapshot(
                target = current.target,
                sort = current.sort,
                timeFilter = current.timeFilter,
                items = current.items,
                currentIndex = current.currentIndex,
                after = current.after,
                hasMore = current.hasMore
            )
        )
        loadInitialFeed(
            target = FeedTarget.user(clean),
            sort = SortOption.NEW,
            timeFilter = TimeFilter.DAY,
            clearStack = false
        )
    }

    fun popCreatorBackStack(): Boolean {
        if (feedStack.isEmpty()) return false
        val snapshot = feedStack.removeLast()
        feedGen.incrementAndGet()
        _uiState.update {
            it.copy(
                target = snapshot.target,
                sort = snapshot.sort,
                timeFilter = snapshot.timeFilter,
                items = snapshot.items,
                currentIndex = snapshot.currentIndex,
                restoreScrollToken = System.nanoTime(),
                after = snapshot.after,
                hasMore = snapshot.hasMore,
                isInitialLoading = false,
                isRefreshing = false,
                isLoadingMore = false,
                error = null,
                needsReauth = false,
                canPopBack = feedStack.isNotEmpty()
            )
        }
        resolveWindowAround(snapshot.currentIndex)
        return true
    }

    fun selectSort(sort: SortOption, timeFilter: TimeFilter?) {
        val current = _uiState.value
        val effectiveSort = current.target.coerceSort(sort)
        val effectiveTime = timeFilter ?: current.timeFilter
        loadInitialFeed(
            target = current.target,
            sort = effectiveSort,
            timeFilter = effectiveTime,
            clearStack = false
        )
    }

    fun refreshFeed(isPullToRefresh: Boolean = false) {
        val current = _uiState.value
        loadInitialFeed(
            target = current.target,
            sort = current.sort,
            timeFilter = current.timeFilter,
            clearStack = false,
            isPullToRefresh = isPullToRefresh
        )
    }

    private fun loadInitialFeed(
        target: FeedTarget,
        sort: SortOption,
        timeFilter: TimeFilter,
        clearStack: Boolean,
        isPullToRefresh: Boolean = false
    ) {
        if (clearStack) {
            feedStack.clear()
        }
        val effectiveSort = target.coerceSort(sort)
        val gen = feedGen.incrementAndGet()

        _uiState.update {
            it.copy(
                target = target,
                sort = effectiveSort,
                timeFilter = timeFilter,
                items = if (isPullToRefresh) it.items else emptyList(),
                currentIndex = 0,
                after = null,
                hasMore = true,
                isInitialLoading = !isPullToRefresh,
                isRefreshing = isPullToRefresh,
                isLoadingMore = false,
                error = null,
                needsReauth = false,
                canPopBack = feedStack.isNotEmpty()
            )
        }

        if (target.type != FeedType.HOME && sessionInfo.value.isAuthenticated) {
            viewModelScope.launch {
                val subscribed = repository.checkTargetSubscribed(target)
                val key = target.targetKey
                if (subscribed != null && key != null) {
                    localStore.setTargetJoined(key, subscribed)
                }
            }
        }

        viewModelScope.launch {
            try {
                val page = repository.fetchFeed(
                    target = target,
                    sort = effectiveSort,
                    timeFilter = timeFilter,
                    after = null,
                    limit = 15,
                    screenWidthPx = screenWidthPx
                )
                if (feedGen.get() != gen) return@launch

                val filtered = applyHomeSeenFilter(target, page.items)
                if (target.type == FeedType.HOME && page.items.isNotEmpty() && filtered.usedFallback) {
                    showToast("Caught up on recent reels! Showing latest.")
                }

                _uiState.update {
                    it.copy(
                        items = filtered.items,
                        currentIndex = 0,
                        restoreScrollToken = System.nanoTime(),
                        after = page.after,
                        hasMore = page.hasMore,
                        isInitialLoading = false,
                        isRefreshing = false,
                        error = if (filtered.items.isEmpty()) "No playable reels found in ${target.displayTitle}" else null
                    )
                }

                if (filtered.items.isNotEmpty()) {
                    onActivePageChanged(0)
                }

                if (filtered.items.size < 5 && page.hasMore && !page.after.isNullOrBlank()) {
                    delay(200L)
                    if (feedGen.get() == gen) {
                        loadMore()
                    }
                }
            } catch (authEx: RedditAuthException) {
                if (feedGen.get() != gen) return@launch
                _uiState.update {
                    it.copy(
                        isInitialLoading = false,
                        isRefreshing = false,
                        needsReauth = true,
                        error = authEx.message ?: "Reddit session expired. Please sign in again."
                    )
                }
            } catch (e: Exception) {
                if (feedGen.get() != gen) return@launch
                DebugLogger.error("Feed", "Initial load failed", e)
                _uiState.update {
                    it.copy(
                        isInitialLoading = false,
                        isRefreshing = false,
                        error = e.message ?: "Failed to load feed"
                    )
                }
            }
        }
    }

    fun loadMore() {
        val state = _uiState.value
        if (state.isLoadingMore || state.isInitialLoading || !state.hasMore || state.after.isNullOrBlank()) return
        val gen = feedGen.get()

        _uiState.update { it.copy(isLoadingMore = true) }

        viewModelScope.launch {
            try {
                val page = repository.fetchFeed(
                    target = state.target,
                    sort = state.sort,
                    timeFilter = state.timeFilter,
                    after = state.after,
                    limit = 25,
                    screenWidthPx = screenWidthPx
                )
                if (feedGen.get() != gen) return@launch

                val existingIds = _uiState.value.items.mapTo(HashSet()) { it.id }
                val dedupedIncoming = page.items.filter { it.id !in existingIds }
                val filtered = applyHomeSeenFilter(state.target, dedupedIncoming, allowEmpty = true)

                val newItems = _uiState.value.items + filtered.items
                _uiState.update {
                    it.copy(
                        items = newItems,
                        after = page.after,
                        hasMore = page.hasMore,
                        isLoadingMore = false
                    )
                }

                if (filtered.items.isEmpty() && page.hasMore && !page.after.isNullOrBlank()) {
                    delay(200L)
                    if (feedGen.get() == gen) {
                        loadMore()
                    }
                } else {
                    resolveWindowAround(_uiState.value.currentIndex)
                }
            } catch (authEx: RedditAuthException) {
                if (feedGen.get() != gen) return@launch
                _uiState.update {
                    it.copy(
                        isLoadingMore = false,
                        needsReauth = true
                    )
                }
                showToast("Session expired — tap logo to sign in")
            } catch (e: Exception) {
                if (feedGen.get() != gen) return@launch
                DebugLogger.error("Feed", "LoadMore failed", e)
                _uiState.update { it.copy(isLoadingMore = false) }
            }
        }
    }

    private data class SeenFilterResult(
        val items: List<ReelItem>,
        val usedFallback: Boolean
    )

    private fun applyHomeSeenFilter(
        target: FeedTarget,
        candidates: List<ReelItem>,
        allowEmpty: Boolean = false
    ): SeenFilterResult {
        if (target.type != FeedType.HOME || candidates.isEmpty()) {
            return SeenFilterResult(candidates, usedFallback = false)
        }
        val fresh = candidates.filter { !localStore.isSeen(it.id) }
        return if (fresh.isNotEmpty() || allowEmpty) {
            SeenFilterResult(fresh, usedFallback = false)
        } else {
            SeenFilterResult(candidates, usedFallback = true)
        }
    }

    fun onActivePageChanged(index: Int) {
        val state = _uiState.value
        if (index < 0 || index >= state.items.size) return

        if (state.currentIndex != index) {
            _uiState.update { it.copy(currentIndex = index) }
        }

        val activeItem = state.items[index]
        if (state.target.type == FeedType.HOME) {
            viewModelScope.launch {
                localStore.markSeen(activeItem.id)
            }
        }

        resolveWindowAround(index)

        if (index >= state.items.size - 4 && state.hasMore && !state.isLoadingMore) {
            loadMore()
        }
    }

    private fun resolveWindowAround(centerIndex: Int) {
        val items = _uiState.value.items
        if (items.isEmpty()) return
        val windowIndices = listOf(centerIndex, centerIndex + 1, centerIndex + 2)
            .filter { it in items.indices }
        val targets = windowIndices
            .map { items[it] }
            .filter { it.mediaType == MediaType.REDGIFS && it.needsResolution && !it.redgifsId.isNullOrBlank() }

        if (targets.isEmpty()) return

        viewModelScope.launch {
            coroutineScope {
                targets.forEach { item ->
                    val redgifsId = item.redgifsId ?: return@forEach
                    if (!resolvingIds.add(item.id)) return@forEach

                    // Mark needsResolution = false immediately so swiping away and back doesn't duplicate
                    updateItemById(item.id) { it.copy(needsResolution = false) }

                    val resolveDeferred: Deferred<com.reelit.app.data.RedgifsResolution> = async {
                        redgifsResolver.resolve(
                            redgifsId = redgifsId,
                            hasCachedVideo = !item.cachedVideoUrl.isNullOrBlank()
                        )
                    }

                    launch {
                        val timedResult = withTimeoutOrNull(6_000L) {
                            runCatching { resolveDeferred.await() }.getOrNull()
                        }

                        if (timedResult != null && !timedResult.videoUrl.isNullOrBlank()) {
                            applyRedgifsDirect(item.id, timedResult)
                        } else if (timedResult == null) {
                            // Timed out: fall back to Reddit preview cache or iframe immediately,
                            // while observing the in-flight resolve for a seamless late upgrade!
                            applyRedgifsFallback(item)
                            val lateResult = runCatching { resolveDeferred.await() }.getOrNull()
                            if (lateResult != null && !lateResult.videoUrl.isNullOrBlank()) {
                                val latest = _uiState.value.items.firstOrNull { it.id == item.id }
                                if (latest != null && latest.sourceType != SourceType.REDGIFS_DIRECT) {
                                    DebugLogger.log("Redgifs", "Late upgrade succeeded for ${item.id} (${lateResult.strategy})")
                                    applyRedgifsDirect(item.id, lateResult)
                                }
                            }
                        } else {
                            // Finished within timeout but returned no direct videoUrl
                            applyRedgifsFallback(item, timedResult.embedUrl)
                        }
                    }
                }
            }
        }
    }

    private fun applyRedgifsDirect(itemId: String, resolved: com.reelit.app.data.RedgifsResolution) {
        updateItemById(itemId) { current ->
            current.copy(
                videoUrl = resolved.videoUrl,
                sdUrl = resolved.sdUrl ?: current.sdUrl,
                hdUrl = resolved.hdUrl ?: current.hdUrl,
                thumbnailUrl = resolved.thumbnailUrl ?: current.thumbnailUrl,
                sourceType = SourceType.REDGIFS_DIRECT,
                hasAudio = resolved.hasAudio,
                isIspFallback = false,
                needsResolution = false,
                width = if (resolved.width > 0) resolved.width else current.width,
                height = if (resolved.height > 0) resolved.height else current.height
            )
        }
    }

    private fun applyRedgifsFallback(item: ReelItem, embedUrlOverride: String? = null) {
        updateItemById(item.id) { current ->
            if (current.sourceType == SourceType.REDGIFS_DIRECT) return@updateItemById current
            if (!current.cachedVideoUrl.isNullOrBlank()) {
                current.copy(
                    videoUrl = current.cachedVideoUrl,
                    hlsUrl = null,
                    sourceType = SourceType.REDDIT_CACHE,
                    isIspFallback = true,
                    hasAudio = false,
                    needsResolution = false
                )
            } else {
                val fallbackEmbed = embedUrlOverride
                    ?: "https://www.redgifs.com/ifr/${current.redgifsId}?autoplay=0"
                current.copy(
                    embedUrl = fallbackEmbed,
                    sourceType = SourceType.REDGIFS_IFRAME,
                    needsResolution = false
                )
            }
        }
    }

    fun handlePlaybackError(item: ReelItem, isRedgifsIspFallbackEligible: Boolean) {
        if (isRedgifsIspFallbackEligible && !item.cachedVideoUrl.isNullOrBlank() && !item.isIspFallback) {
            DebugLogger.log("Media", "Redgifs playback ISP failover -> cachedVideoUrl for ${item.id}")
            updateItemById(item.id) { current ->
                current.copy(
                    videoUrl = current.cachedVideoUrl,
                    hlsUrl = null,
                    sourceType = SourceType.REDDIT_CACHE,
                    isIspFallback = true,
                    hasAudio = false
                )
            }
            showToast("Redgifs blocked by ISP: playing Reddit preview")
        }
    }

    fun toggleMute() {
        val nextMuted = !localStore.isMuted.value
        viewModelScope.launch {
            localStore.setMuted(nextMuted)
        }
        val state = _uiState.value
        val activeItem = state.items.getOrNull(state.currentIndex)
        playerPool.updateMute(state.currentIndex, activeItem, nextMuted)
    }

    fun toggleSaveItem(item: ReelItem) {
        if (!sessionInfo.value.isAuthenticated) {
            showToast("Sign in to Reddit to save posts")
            return
        }
        val targetSaved = !item.saved
        updateItemById(item.id) { it.copy(saved = targetSaved) }

        viewModelScope.launch {
            val result = repository.setSaved(item, targetSaved)
            result.onSuccess {
                showToast(if (targetSaved) "Saved to Reddit" else "Removed from Saved")
            }.onFailure { err ->
                updateItemById(item.id) { it.copy(saved = !targetSaved) }
                showToast(err.message ?: "Could not update saved state")
            }
        }
    }

    fun toggleJoinSubreddit(subreddit: String) {
        if (!sessionInfo.value.isAuthenticated) {
            showToast("Sign in to Reddit to join communities")
            return
        }
        val clean = subreddit.trim().replace(Regex("^/?r/", RegexOption.IGNORE_CASE), "")
        if (clean.isBlank()) return
        val key = "sub:${clean.lowercase()}"
        val targetJoined = !localStore.isTargetJoined(key)

        viewModelScope.launch {
            localStore.setTargetJoined(key, targetJoined)
            val result = repository.setSubscribed(FeedType.SUBREDDIT, clean, targetJoined)
            result.onSuccess {
                showToast(if (targetJoined) "Joined r/$clean" else "Left r/$clean")
            }.onFailure { err ->
                localStore.setTargetJoined(key, !targetJoined)
                showToast(err.message ?: "Failed to update membership")
            }
        }
    }

    fun toggleJoinCurrentTarget() {
        val target = _uiState.value.target
        if (target.type == FeedType.HOME) return
        if (!sessionInfo.value.isAuthenticated) {
            showToast("Sign in to Reddit first")
            return
        }
        val key = target.targetKey ?: return
        val targetJoined = !localStore.isTargetJoined(key)

        viewModelScope.launch {
            localStore.setTargetJoined(key, targetJoined)
            val result = repository.setSubscribed(target.type, target.cleanValue, targetJoined)
            result.onSuccess {
                val msg = when (target.type) {
                    FeedType.USER -> if (targetJoined) "Following u/${target.cleanValue}" else "Unfollowed u/${target.cleanValue}"
                    else -> if (targetJoined) "Joined r/${target.cleanValue}" else "Left r/${target.cleanValue}"
                }
                showToast(msg)
            }.onFailure { err ->
                localStore.setTargetJoined(key, !targetJoined)
                showToast(err.message ?: "Subscription update failed")
            }
        }
    }

    fun downloadMedia(item: ReelItem, activeGallerySlideIndex: Int = 0) {
        if (_uiState.value.isDownloading) return
        _uiState.update { it.copy(isDownloading = true) }
        showToast("Downloading media...")

        viewModelScope.launch {
            val result = mediaDownloader.downloadReel(
                item = item,
                activeGallerySlideIndex = activeGallerySlideIndex,
                onProgress = { status -> DebugLogger.log("Download", status) }
            )
            _uiState.update { it.copy(isDownloading = false) }
            showToast(result.message)
        }
    }

    fun onSearchQueryChange(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        searchJob?.cancel()
        val trimmed = query.trim().replace(Regex("^/?r/", RegexOption.IGNORE_CASE), "")
        if (trimmed.length < 2) {
            _uiState.update { it.copy(searchResults = emptyList(), isSearching = false) }
            return
        }
        searchJob = viewModelScope.launch {
            _uiState.update { it.copy(isSearching = true) }
            delay(220L)
            val results = repository.searchSubreddits(trimmed)
            _uiState.update { it.copy(searchResults = results, isSearching = false) }
        }
    }

    fun clearSearchQuery() {
        searchJob?.cancel()
        _uiState.update { it.copy(searchQuery = "", searchResults = emptyList(), isSearching = false) }
    }

    fun removeRecentSubreddit(sub: String) {
        viewModelScope.launch { localStore.removeRecentSubreddit(sub) }
    }

    fun clearRecentSubreddits() {
        viewModelScope.launch {
            localStore.clearRecentSubreddits()
            showToast("Recent searches cleared")
        }
    }

    fun openComments(item: ReelItem) {
        commentsJob?.cancel()
        _uiState.update {
            it.copy(
                commentsItem = item,
                comments = emptyList(),
                isLoadingComments = true,
                commentsError = null
            )
        }
        commentsJob = viewModelScope.launch {
            try {
                val nodes = repository.fetchComments(item.permalink)
                _uiState.update {
                    it.copy(
                        comments = nodes,
                        isLoadingComments = false,
                        commentsError = null
                    )
                }
            } catch (e: Exception) {
                DebugLogger.error("Comments", "Failed to fetch comments", e)
                _uiState.update {
                    it.copy(
                        isLoadingComments = false,
                        commentsError = e.message ?: "Failed to load comments"
                    )
                }
            }
        }
    }

    fun retryComments() {
        val item = _uiState.value.commentsItem ?: return
        openComments(item)
    }

    fun closeComments() {
        commentsJob?.cancel()
        _uiState.update { it.copy(commentsItem = null, isLoadingComments = false, commentsError = null) }
    }

    fun toggleDoh(enabled: Boolean) {
        viewModelScope.launch {
            localStore.setDohEnabled(enabled)
            networkModule.setDohEnabled(enabled)
            showToast(if (enabled) "DNS-over-HTTPS enabled (1.1.1.1)" else "DNS-over-HTTPS disabled")
        }
    }

    fun resetSeenPosts() {
        viewModelScope.launch {
            localStore.clearSeen()
            showToast("Seen reels history cleared")
        }
    }

    fun refreshCacheSize() {
        _uiState.update { it.copy(cacheSizeBytes = playerPool.getCacheSizeBytes()) }
    }

    fun clearVideoCache() {
        playerPool.clearCache()
        _uiState.update { it.copy(cacheSizeBytes = playerPool.getCacheSizeBytes()) }
        showToast("Video cache cleared")
    }

    fun clearDebugLogs() {
        DebugLogger.clear()
        showToast("Debug logs cleared")
    }

    fun showToast(message: String) {
        toastJob?.cancel()
        _uiState.update { it.copy(toastMessage = message) }
        toastJob = viewModelScope.launch {
            delay(2_600L)
            _uiState.update { if (it.toastMessage == message) it.copy(toastMessage = null) else it }
        }
    }

    private fun updateItemById(id: String, transform: (ReelItem) -> ReelItem) {
        _uiState.update { state ->
            var changed = false
            val updated = state.items.map { item ->
                if (item.id == id) {
                    changed = true
                    transform(item)
                } else {
                    item
                }
            }
            if (changed) state.copy(items = updated) else state
        }
    }
}
