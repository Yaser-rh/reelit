package com.reelit.app.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.reelit.app.R
import com.reelit.app.auth.RedditLoginScreen
import com.reelit.app.data.ReelItem
import com.reelit.app.data.SessionStatus
import com.reelit.app.data.SortOption
import com.reelit.app.ui.sheets.CommentsSheet
import com.reelit.app.ui.sheets.FeedSortSheet
import com.reelit.app.ui.sheets.MoreActionsSheet
import com.reelit.app.ui.sheets.SaveSheet
import com.reelit.app.ui.sheets.StatusSettingsSheet
import com.reelit.app.ui.theme.ReelitColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedScreen(viewModel: FeedViewModel) {
    val uiState by viewModel.uiState.collectAsState()
    val sessionInfo by viewModel.sessionInfo.collectAsState()
    val isMuted by viewModel.isMuted.collectAsState()
    val dohEnabled by viewModel.dohEnabled.collectAsState()
    val seenIds by viewModel.seenIds.collectAsState()
    val recentSubreddits by viewModel.recentSubreddits.collectAsState()
    val joinedTargets by viewModel.joinedTargets.collectAsState()
    val debugLogs by viewModel.debugLogs.collectAsState()

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current

    LaunchedEffect(configuration.screenWidthDp) {
        val widthPx = with(density) { configuration.screenWidthDp.dp.roundToPx() }
        viewModel.updateScreenWidth(widthPx)
    }

    // Active sheet / overlay flags
    var showFeedSortSheet by remember { mutableStateOf(false) }
    var showSaveSheet by remember { mutableStateOf(false) }
    var showMoreSheet by remember { mutableStateOf(false) }
    var showStatusSheet by remember { mutableStateOf(false) }
    var showLoginWebView by remember { mutableStateOf(false) }

    // Cinema mode state
    var isVideoPlaying by remember { mutableStateOf(false) }
    var isScrubbing by remember { mutableStateOf(false) }
    var lastInteractionAt by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var cinemaHidden by remember { mutableStateOf(false) }
    var activeGallerySlideIndex by remember { mutableIntStateOf(0) }
    var pendingDownloadTarget by remember { mutableStateOf<Pair<ReelItem, Int>?>(null) }

    val storagePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        val pending = pendingDownloadTarget
        pendingDownloadTarget = null
        if (granted && pending != null) {
            viewModel.downloadMedia(pending.first, pending.second)
        } else if (!granted) {
            viewModel.showToast("Storage permission denied")
        }
    }

    val anyOverlayOpen = showFeedSortSheet || showSaveSheet || showMoreSheet ||
        showStatusSheet || showLoginWebView || uiState.commentsItem != null

    fun wakeCinema() {
        cinemaHidden = false
        lastInteractionAt = System.currentTimeMillis()
    }

    // Ensure FLAG_KEEP_SCREEN_ON and scrubbing never stick true when feed empties or an overlay opens
    LaunchedEffect(uiState.items.isEmpty(), anyOverlayOpen) {
        if (uiState.items.isEmpty() || anyOverlayOpen) {
            isVideoPlaying = false
            isScrubbing = false
        }
    }

    // Cinema auto-hide timer (3.5s)
    LaunchedEffect(isVideoPlaying, isScrubbing, anyOverlayOpen, lastInteractionAt) {
        if (!isVideoPlaying || isScrubbing || anyOverlayOpen) {
            cinemaHidden = false
            return@LaunchedEffect
        }
        delay(3_500L)
        cinemaHidden = true
    }

    // Keep screen on ONLY while video is actively playing
    DisposableEffect(isVideoPlaying) {
        val window = (context as? Activity)?.window
        if (isVideoPlaying) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // Track foreground lifecycle state so video resumes cleanly when returning to the app
    var isAppResumed by remember { mutableStateOf(true) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    isAppResumed = true
                }
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    isAppResumed = false
                    viewModel.playerPool.pauseAll()
                    isVideoPlaying = false
                    isScrubbing = false
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Back handler: close login -> pop creator profile stack
    BackHandler(enabled = showLoginWebView || uiState.canPopBack) {
        if (showLoginWebView) {
            showLoginWebView = false
        } else {
            viewModel.popCreatorBackStack()
        }
    }

    val pagerState = rememberPagerState(
        initialPage = uiState.currentIndex.coerceAtLeast(0),
        pageCount = { uiState.items.size }
    )

    // Restore exact reel scroll position on back-stack pop or fresh feed load
    LaunchedEffect(uiState.restoreScrollToken) {
        if (uiState.items.isNotEmpty()) {
            val targetPage = uiState.currentIndex.coerceIn(0, uiState.items.lastIndex)
            pagerState.scrollToPage(targetPage)
            activeGallerySlideIndex = 0
        }
    }

    // Notify ViewModel on page settle / scroll
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }
            .distinctUntilChanged()
            .collect { page ->
                isScrubbing = false
                activeGallerySlideIndex = 0
                wakeCinema()
                viewModel.onActivePageChanged(page)
            }
    }

    val activeItem = uiState.items.getOrNull(pagerState.currentPage)
    val topBarAlpha by animateFloatAsState(
        targetValue = if (cinemaHidden) 0f else 1f,
        animationSpec = tween(durationMillis = 350),
        label = "topBarAlpha"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ReelitColors.Background)
    ) {
        // Main Feed Pager wrapped in PullToRefreshBox (enabled at top page or when empty/error)
        PullToRefreshBox(
            isRefreshing = uiState.isRefreshing,
            onRefresh = { viewModel.refreshFeed(isPullToRefresh = true) },
            modifier = Modifier.fillMaxSize()
        ) {
            if (uiState.items.isNotEmpty()) {
                val flingBehavior = PagerDefaults.flingBehavior(
                    state = pagerState,
                    pagerSnapDistance = PagerSnapDistance.atMost(1)
                )

                VerticalPager(
                    state = pagerState,
                    beyondViewportPageCount = 1,
                    flingBehavior = flingBehavior,
                    key = { index -> uiState.items.getOrNull(index)?.id ?: index },
                    modifier = Modifier.fillMaxSize()
                ) { pageIndex ->
                    val item = uiState.items.getOrNull(pageIndex) ?: return@VerticalPager
                    val isCurrentPage = pageIndex == pagerState.currentPage
                    val isActive = isCurrentPage && !anyOverlayOpen && isAppResumed

                    ReelPage(
                        pageIndex = pageIndex,
                        item = item,
                        isCurrentPage = isCurrentPage,
                        isActive = isActive,
                        isMuted = isMuted,
                        cinemaHidden = cinemaHidden,
                        feedType = uiState.target.type,
                        isSubredditJoined = item.subredditKey in joinedTargets,
                        playerPool = viewModel.playerPool,
                        rebindToken = uiState.playerRebindToken,
                        onUserInteraction = { wakeCinema() },
                        onPlayingStateChanged = { playing ->
                            if (pageIndex == pagerState.currentPage) {
                                isVideoPlaying = playing
                            }
                        },
                        onScrubbingChanged = { scrubbing -> isScrubbing = scrubbing },
                        onGallerySlideChanged = { slideIdx ->
                            if (pageIndex == pagerState.currentPage) {
                                activeGallerySlideIndex = slideIdx
                            }
                        },
                        onToggleMute = { viewModel.toggleMute() },
                        onOpenSaveSheet = {
                            wakeCinema()
                            showSaveSheet = true
                        },
                        onOpenMoreSheet = {
                            wakeCinema()
                            showMoreSheet = true
                        },
                        onOpenSubreddit = { sub -> viewModel.openSubredditFromCard(sub) },
                        onToggleJoinSubreddit = { sub -> viewModel.toggleJoinSubreddit(sub) },
                        onOpenAuthor = { author -> viewModel.openCreatorProfile(author) },
                        onPlaybackError = { failedItem, ispEligible ->
                            viewModel.handlePlaybackError(failedItem, ispEligible)
                        }
                    )
                }
            } else if (!uiState.isInitialLoading) {
                // Scrollable empty / error state inside PullToRefreshBox so pull-to-refresh works
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(ReelitColors.OverlayScrim)
                        .verticalScroll(rememberScrollState())
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Text(
                            text = when {
                                uiState.needsReauth -> "Reddit Session Required"
                                !uiState.error.isNullOrBlank() -> "Couldn't Load Feed"
                                else -> "No Reels Found"
                            },
                            color = ReelitColors.ErrorTitle,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = uiState.error ?: "Pull down to refresh or try another feed.",
                            color = ReelitColors.TextSecondary,
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (uiState.needsReauth) {
                                Button(
                                    onClick = { showLoginWebView = true },
                                    colors = ButtonDefaults.buttonColors(containerColor = ReelitColors.Orange)
                                ) {
                                    Text("Sign In with Reddit")
                                }
                            }
                            Button(
                                onClick = { viewModel.refreshFeed() },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (uiState.needsReauth) ReelitColors.GlassButtonBg else ReelitColors.Orange
                                )
                            ) {
                                Text("Retry")
                            }
                        }
                    }
                }
            }
        }

        // Initial loading overlay
        if (uiState.isInitialLoading && uiState.items.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(ReelitColors.OverlayScrim),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    CircularProgressIndicator(color = ReelitColors.Orange)
                    Text(
                        text = "Loading ${uiState.target.displayTitle}...",
                        color = ReelitColors.TextSecondary,
                        fontSize = 14.sp
                    )
                }
            }
        }

        // Top Navigation Bar (fades in Cinema mode)
        if (topBarAlpha > 0.01f) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .alpha(topBarAlpha)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color(0xD1000000), Color.Transparent)
                        )
                    )
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // Top-left: Back button (when in Creator stack) + Feed/Sort pill
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    if (uiState.canPopBack) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(ReelitColors.GlassButtonBg)
                                .border(1.dp, ReelitColors.GlassBorder, CircleShape)
                                .clickable(enabled = !cinemaHidden) {
                                    wakeCinema()
                                    viewModel.popCreatorBackStack()
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(ReelitColors.GlassButtonBg)
                            .border(1.dp, ReelitColors.GlassBorder, RoundedCornerShape(20.dp))
                            .clickable(enabled = !cinemaHidden) {
                                wakeCinema()
                                showFeedSortSheet = true
                            }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Column {
                            Text(
                                text = uiState.target.displayTitle,
                                color = ReelitColors.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val sortSubtitle = if (uiState.sort == SortOption.TOP) {
                                "Top · ${uiState.timeFilter.label}"
                            } else {
                                uiState.sort.label
                            }
                            Text(
                                text = sortSubtitle,
                                color = ReelitColors.TextSecondary,
                                fontSize = 11.sp,
                                maxLines = 1
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = "Choose feed",
                            tint = ReelitColors.TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                // Top-center: Compact source/audio diagnostic badge
                activeItem?.let { current ->
                    Text(
                        text = current.diagnosticBadge(
                            isMuted = isMuted,
                            activeGallerySlideIndex = activeGallerySlideIndex
                        ),
                        color = ReelitColors.OrangeBadgeText,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        modifier = Modifier
                            .padding(horizontal = 6.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(ReelitColors.OrangeBadgeBg)
                            .border(1.dp, ReelitColors.OrangeBadgeBorder, RoundedCornerShape(12.dp))
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    )
                }

                // Top-right: Reelit logo button + session status dot
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clickable(enabled = !cinemaHidden) {
                            wakeCinema()
                            viewModel.refreshCacheSize()
                            showStatusSheet = true
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.reelit_logo),
                        contentDescription = "Account and settings",
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .border(1.dp, ReelitColors.GlassBorder, CircleShape)
                    )
                    val dotColor = when (sessionInfo.status) {
                        SessionStatus.CONNECTED -> ReelitColors.StatusConnected
                        SessionStatus.CHECKING -> ReelitColors.StatusPending
                        SessionStatus.EXPIRED -> ReelitColors.StatusError
                        SessionStatus.GUEST -> ReelitColors.StatusPending
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .size(11.dp)
                            .clip(CircleShape)
                            .background(ReelitColors.Background)
                            .padding(1.5.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                }
            }
        }

        // Floating Toast pill
        AnimatedVisibility(
            visible = !uiState.toastMessage.isNullOrBlank(),
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(250)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 68.dp, start = 24.dp, end = 24.dp)
        ) {
            Text(
                text = uiState.toastMessage ?: "",
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(ReelitColors.MenuSurface)
                    .border(1.dp, ReelitColors.GlassBorder, RoundedCornerShape(20.dp))
                    .padding(horizontal = 16.dp, vertical = 9.dp)
            )
        }

        // Bottom Sheets
        if (showFeedSortSheet) {
            val targetKey = uiState.target.targetKey
            FeedSortSheet(
                currentTarget = uiState.target,
                currentSort = uiState.sort,
                currentTimeFilter = uiState.timeFilter,
                isTargetJoined = targetKey != null && targetKey in joinedTargets,
                isAuthenticated = sessionInfo.isAuthenticated,
                recentSubreddits = recentSubreddits,
                searchQuery = uiState.searchQuery,
                searchResults = uiState.searchResults,
                isSearching = uiState.isSearching,
                onSearchQueryChange = { viewModel.onSearchQueryChange(it) },
                onSelectFeed = { target ->
                    viewModel.clearSearchQuery()
                    viewModel.selectFeed(target, recordRecent = true)
                },
                onSelectSort = { sort, tf ->
                    viewModel.selectSort(sort, tf)
                },
                onToggleJoinCurrentTarget = { viewModel.toggleJoinCurrentTarget() },
                onRemoveRecent = { viewModel.removeRecentSubreddit(it) },
                onClearRecents = { viewModel.clearRecentSubreddits() },
                onDismiss = {
                    showFeedSortSheet = false
                    viewModel.clearSearchQuery()
                }
            )
        }

        if (showSaveSheet && activeItem != null) {
            SaveSheet(
                item = activeItem,
                isDownloading = uiState.isDownloading,
                onDownloadMedia = {
                    showSaveSheet = false
                    if (viewModel.needsStoragePermission()) {
                        pendingDownloadTarget = activeItem to activeGallerySlideIndex
                        storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    } else {
                        viewModel.downloadMedia(activeItem, activeGallerySlideIndex)
                    }
                },
                onToggleRedditSave = {
                    showSaveSheet = false
                    viewModel.toggleSaveItem(activeItem)
                },
                onDismiss = { showSaveSheet = false },
                activeGallerySlideIndex = activeGallerySlideIndex
            )
        }

        if (showMoreSheet && activeItem != null) {
            MoreActionsSheet(
                item = activeItem,
                onOpenComments = {
                    showMoreSheet = false
                    viewModel.openComments(activeItem)
                },
                onRefreshFeed = {
                    showMoreSheet = false
                    viewModel.refreshFeed()
                },
                onOpenOnReddit = {
                    showMoreSheet = false
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(activeItem.permalink)))
                    }
                },
                onOpenSettings = {
                    showMoreSheet = false
                    viewModel.refreshCacheSize()
                    showStatusSheet = true
                },
                onDismiss = { showMoreSheet = false }
            )
        }

        uiState.commentsItem?.let { commentTarget ->
            CommentsSheet(
                item = commentTarget,
                comments = uiState.comments,
                isLoading = uiState.isLoadingComments,
                error = uiState.commentsError,
                onRetry = { viewModel.retryComments() },
                onOpenAuthor = { author ->
                    viewModel.closeComments()
                    viewModel.openCreatorProfile(author)
                },
                onDismiss = { viewModel.closeComments() }
            )
        }

        if (showStatusSheet) {
            StatusSettingsSheet(
                sessionInfo = sessionInfo,
                seenCount = seenIds.size,
                dohEnabled = dohEnabled,
                cacheSizeBytes = uiState.cacheSizeBytes,
                debugLogs = debugLogs,
                onSignIn = {
                    showStatusSheet = false
                    showLoginWebView = true
                },
                onSignOut = {
                    showStatusSheet = false
                    viewModel.signOut()
                },
                onRefreshSession = { viewModel.refreshSession() },
                onResetSeen = { viewModel.resetSeenPosts() },
                onToggleDoh = { viewModel.toggleDoh(it) },
                onClearCache = { viewModel.clearVideoCache() },
                onClearLogs = { viewModel.clearDebugLogs() },
                onDismiss = { showStatusSheet = false }
            )
        }

        // Full-screen In-App Reddit Login WebView Overlay
        if (showLoginWebView) {
            RedditLoginScreen(
                sessionManager = viewModel.sessionManager,
                onLoginSuccess = {
                    showLoginWebView = false
                    viewModel.onWebViewLoginSuccess()
                },
                onClose = { showLoginWebView = false }
            )
        }
    }
}
