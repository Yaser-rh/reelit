package com.reelit.app.ui

import android.annotation.SuppressLint
import android.os.Build
import android.view.LayoutInflater
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import com.reelit.app.R
import com.reelit.app.auth.SessionManager
import com.reelit.app.data.FeedType
import com.reelit.app.data.GallerySlide
import com.reelit.app.data.MediaType
import com.reelit.app.data.ReelItem
import com.reelit.app.data.ReelitFormatters
import com.reelit.app.data.SourceType
import com.reelit.app.media.ReelPlayerPool
import com.reelit.app.ui.theme.ReelitColors
import kotlinx.coroutines.delay

@OptIn(UnstableApi::class)
@Composable
fun ReelPage(
    pageIndex: Int,
    item: ReelItem,
    isCurrentPage: Boolean,
    isActive: Boolean,
    isMuted: Boolean,
    cinemaHidden: Boolean,
    feedType: FeedType,
    isSubredditJoined: Boolean,
    playerPool: ReelPlayerPool,
    rebindToken: Long = 0L,
    onUserInteraction: () -> Unit,
    onPlayingStateChanged: (Boolean) -> Unit,
    onScrubbingChanged: (Boolean) -> Unit,
    onGallerySlideChanged: (Int) -> Unit,
    onToggleMute: () -> Unit,
    onOpenSaveSheet: () -> Unit,
    onOpenMoreSheet: () -> Unit,
    onOpenSubreddit: (String) -> Unit,
    onToggleJoinSubreddit: (String) -> Unit,
    onOpenAuthor: (String) -> Unit,
    onPlaybackError: (ReelItem, Boolean) -> Unit
) {
    var userPaused by remember(item.id) { mutableStateOf(false) }
    var flashIcon by remember(item.id) { mutableStateOf<ImageVector?>(null) }
    var flashToken by remember(item.id) { mutableLongStateOf(0L) }
    var titleExpanded by remember(item.id) { mutableStateOf(false) }
    val latestItem by rememberUpdatedState(item)
    val latestCinemaHidden by rememberUpdatedState(cinemaHidden)
    val latestIsActive by rememberUpdatedState(isActive)
    val latestPageIndex by rememberUpdatedState(pageIndex)

    val chromeAlpha by animateFloatAsState(
        targetValue = if (cinemaHidden) 0f else 1f,
        animationSpec = tween(durationMillis = 350),
        label = "cinemaChromeAlpha"
    )

    // Reset pause flash icon cleanly
    LaunchedEffect(flashToken) {
        if (flashToken > 0L) {
            delay(550L)
            flashIcon = null
        }
    }

    // Reset userPaused ONLY when swiping off the page (preserve pause across sheets/background)
    LaunchedEffect(isCurrentPage) {
        if (!isCurrentPage) {
            userPaused = false
        }
    }

    val radialBackground = remember {
        Brush.radialGradient(
            colors = listOf(ReelitColors.FeedRadialCenter, ReelitColors.Background)
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(radialBackground)
    ) {
        // Subtle ambient backdrop ONLY on Android 12+ (API 31+) where Modifier.blur is supported
        val backdropUrl = remember(item.id, item.thumbnailUrl, item.imageUrl, item.gallerySlides) {
            when (item.mediaType) {
                MediaType.IMAGE -> item.thumbnailUrl ?: item.imageUrl
                MediaType.GALLERY -> item.gallerySlides.firstOrNull()?.safePosterUrl
                MediaType.VIDEO, MediaType.REDGIFS -> item.thumbnailUrl
                MediaType.TEXT -> null
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && isActive && !backdropUrl.isNullOrBlank()) {
            AsyncImage(
                model = backdropUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(0.22f)
                    .blur(8.dp)
            )
        }

        // Main media surface
        var positionMs by remember(item.id) { mutableLongStateOf(0L) }
        var bufferedMs by remember(item.id) { mutableLongStateOf(0L) }
        var durationMs by remember(item.id) { mutableLongStateOf(0L) }
        var isScrubbing by remember(item.id) { mutableStateOf(false) }
        var scrubFraction by remember(item.id) { mutableFloatStateOf(0f) }

        LaunchedEffect(isActive) {
            if (!isActive && isScrubbing) {
                isScrubbing = false
                onScrubbingChanged(false)
            }
        }

        when (item.mediaType) {
            MediaType.VIDEO, MediaType.REDGIFS -> {
                if (item.sourceType == SourceType.REDGIFS_IFRAME && !item.embedUrl.isNullOrBlank()) {
                    RedgifsIframeFallback(
                        embedUrl = item.embedUrl,
                        isActive = isActive,
                        modifier = Modifier.fillMaxSize()
                    )
                    LaunchedEffect(isActive) {
                        if (isActive) onPlayingStateChanged(false)
                    }
                } else {
                    val player = remember(pageIndex) { playerPool.playerForPage(pageIndex) }
                    var firstFrameRendered by remember(item.id, item.videoUrl, item.hlsUrl, rebindToken) {
                        mutableStateOf(false)
                    }
                    var isBuffering by remember(item.id, rebindToken) { mutableStateOf(true) }
                    var hasPlaybackError by remember(item.id, item.videoUrl, item.hlsUrl, rebindToken) {
                        mutableStateOf(false)
                    }

                    DisposableEffect(pageIndex, item.id) {
                        onDispose {
                            playerPool.unbindPageIfMatches(pageIndex, item.id)
                        }
                    }

                    // Bind/update ExoPlayer slot whenever active state, source URL, mute, pause, or rebind changes
                    LaunchedEffect(
                        pageIndex,
                        item.id,
                        item.videoUrl,
                        item.hlsUrl,
                        item.sourceType,
                        isActive,
                        isMuted,
                        userPaused,
                        rebindToken
                    ) {
                        playerPool.bindPage(
                            pageIndex = pageIndex,
                            item = item,
                            isActive = isActive,
                            isMuted = isMuted,
                            userPaused = userPaused,
                            onPlaybackError = onPlaybackError
                        )
                        if (playerPool.isSlotBoundTo(pageIndex, item.id)) {
                            val st = player.playbackState
                            isBuffering = st == Player.STATE_BUFFERING
                            if (st == Player.STATE_READY && player.videoSize.width > 0) {
                                firstFrameRendered = true
                            }
                            hasPlaybackError = playerPool.hasTerminalError(pageIndex, item.id)
                            if (isActive) {
                                onPlayingStateChanged(player.isPlaying)
                            }
                        }
                    }

                    // Listen for player state & first frame, syncing immediately on attach
                    DisposableEffect(player, pageIndex, item.id, isActive, rebindToken) {
                        if (playerPool.isSlotBoundTo(pageIndex, item.id)) {
                            val st = player.playbackState
                            isBuffering = st == Player.STATE_BUFFERING
                            if (st == Player.STATE_READY && player.videoSize.width > 0) {
                                firstFrameRendered = true
                            }
                            hasPlaybackError = playerPool.hasTerminalError(pageIndex, item.id)
                            if (isActive) {
                                onPlayingStateChanged(player.isPlaying)
                            }
                        }

                        val listener = object : Player.Listener {
                            override fun onRenderedFirstFrame() {
                                if (!playerPool.isSlotBoundTo(pageIndex, item.id)) return
                                firstFrameRendered = true
                                hasPlaybackError = false
                            }

                            override fun onPlaybackStateChanged(playbackState: Int) {
                                if (!playerPool.isSlotBoundTo(pageIndex, item.id)) return
                                isBuffering = playbackState == Player.STATE_BUFFERING
                                if (playbackState == Player.STATE_READY) {
                                    hasPlaybackError = false
                                    if (player.videoSize.width > 0) {
                                        firstFrameRendered = true
                                    }
                                }
                                if (isActive) {
                                    onPlayingStateChanged(player.isPlaying)
                                }
                            }

                            override fun onIsPlayingChanged(isPlaying: Boolean) {
                                if (!playerPool.isSlotBoundTo(pageIndex, item.id)) return
                                if (isPlaying) {
                                    hasPlaybackError = false
                                }
                                if (isActive) {
                                    onPlayingStateChanged(isPlaying)
                                }
                            }

                            override fun onPlayerError(error: PlaybackException) {
                                if (!playerPool.isSlotBoundTo(pageIndex, item.id)) return
                                val terminal = playerPool.hasTerminalError(pageIndex, item.id)
                                hasPlaybackError = terminal
                                if (terminal) {
                                    isBuffering = false
                                    if (isActive) {
                                        onPlayingStateChanged(false)
                                    }
                                }
                            }
                        }
                        player.addListener(listener)
                        onDispose {
                            player.removeListener(listener)
                        }
                    }

                    // Poll scrubber position smoothly while active
                    LaunchedEffect(isActive, player, item.id, rebindToken) {
                        if (!isActive) return@LaunchedEffect
                        while (true) {
                            if (!isScrubbing && playerPool.isSlotBoundTo(pageIndex, item.id)) {
                                val rawDuration = player.duration
                                if (rawDuration > 0L && rawDuration != androidx.media3.common.C.TIME_UNSET) {
                                    durationMs = rawDuration
                                }
                                positionMs = player.currentPosition.coerceAtLeast(0L)
                                bufferedMs = player.bufferedPosition.coerceAtLeast(0L)
                            }
                            delay(160L)
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(item.id) {
                                detectTapGestures(
                                    onTap = {
                                        if (latestCinemaHidden) {
                                            onUserInteraction()
                                        } else {
                                            onUserInteraction()
                                            if (latestIsActive && (!latestItem.videoUrl.isNullOrBlank() || !latestItem.hlsUrl.isNullOrBlank())) {
                                                userPaused = !userPaused
                                                playerPool.setActivePlayWhenReady(latestPageIndex, !userPaused)
                                                flashIcon = if (userPaused) Icons.Default.Pause else Icons.Default.PlayArrow
                                                flashToken = System.nanoTime()
                                            }
                                        }
                                    }
                                )
                            }
                    ) {
                        if (!item.videoUrl.isNullOrBlank() || !item.hlsUrl.isNullOrBlank()) {
                            AndroidView(
                                factory = { ctx ->
                                    (LayoutInflater.from(ctx).inflate(R.layout.reel_player_view, null) as PlayerView).apply {
                                        layoutParams = ViewGroup.LayoutParams(
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                            ViewGroup.LayoutParams.MATCH_PARENT
                                        )
                                        this.player = player
                                    }
                                },
                                update = { view ->
                                    if (view.player !== player) {
                                        view.player = player
                                    }
                                },
                                onRelease = { view ->
                                    view.player = null
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                        }

                        // Poster thumbnail until video renders its first frame (prevents black flash)
                        if (!firstFrameRendered && !item.thumbnailUrl.isNullOrBlank()) {
                            AsyncImage(
                                model = item.thumbnailUrl,
                                contentDescription = item.title,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                        }

                        // Playback error overlay with Retry button, or buffering spinner
                        if (isActive && hasPlaybackError && item.sourceType != SourceType.REDGIFS_PENDING) {
                            Column(
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(ReelitColors.MenuSurface)
                                    .border(1.dp, ReelitColors.GlassBorder, RoundedCornerShape(20.dp))
                                    .padding(horizontal = 24.dp, vertical = 18.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text(
                                    text = "Couldn't play video",
                                    color = ReelitColors.TextPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Button(
                                    onClick = {
                                        onUserInteraction()
                                        hasPlaybackError = false
                                        isBuffering = true
                                        userPaused = false
                                        playerPool.retryPage(pageIndex)
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = ReelitColors.Orange),
                                    shape = RoundedCornerShape(14.dp)
                                ) {
                                    Text(
                                        text = "Retry",
                                        color = Color.White,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        } else if (isActive && (item.sourceType == SourceType.REDGIFS_PENDING || (isBuffering && !userPaused))) {
                            CircularProgressIndicator(
                                color = ReelitColors.Orange,
                                strokeWidth = 3.dp,
                                modifier = Modifier
                                    .size(38.dp)
                                    .align(Alignment.Center)
                            )
                        }
                    }
                }
            }

            MediaType.GALLERY -> {
                GalleryMediaContent(
                    pageIndex = pageIndex,
                    itemId = item.id,
                    slides = item.gallerySlides,
                    isActive = isActive,
                    isMuted = isMuted,
                    userPaused = userPaused,
                    playerPool = playerPool,
                    rebindToken = rebindToken,
                    onPlayingStateChanged = onPlayingStateChanged,
                    onTogglePause = {
                        if (latestCinemaHidden) {
                            onUserInteraction()
                        } else {
                            onUserInteraction()
                            userPaused = !userPaused
                            flashIcon = if (userPaused) Icons.Default.Pause else Icons.Default.PlayArrow
                            flashToken = System.nanoTime()
                        }
                    },
                    onResetPause = { userPaused = false },
                    onSlideChanged = onGallerySlideChanged,
                    onUserInteraction = onUserInteraction
                )
            }

            MediaType.IMAGE -> {
                LaunchedEffect(isActive) {
                    if (isActive) onPlayingStateChanged(false)
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(item.id) {
                            detectTapGestures(onTap = { onUserInteraction() })
                        },
                    contentAlignment = Alignment.Center
                ) {
                    AsyncImage(
                        model = item.imageUrl ?: item.thumbnailUrl,
                        contentDescription = item.title,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            MediaType.TEXT -> {
                LaunchedEffect(isActive) {
                    if (isActive) onPlayingStateChanged(false)
                }
                TextPostCard(
                    item = item,
                    onUserInteraction = onUserInteraction
                )
            }
        }

        // Center Play/Pause tap flash
        AnimatedVisibility(
            visible = flashIcon != null,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(300)),
            modifier = Modifier.align(Alignment.Center)
        ) {
            flashIcon?.let { icon ->
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(Color(0x99000000)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(38.dp)
                    )
                }
            }
        }

        // Bottom info gradient + metadata overlay (fades in Cinema Mode)
        if (chromeAlpha > 0.01f) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .alpha(chromeAlpha)
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.Transparent,
                            0.40f to Color(0x66000000),
                            1.0f to Color(0xD9000000)
                        )
                    )
                    .navigationBarsPadding()
                    .padding(
                        start = 16.dp,
                        end = 76.dp,
                        top = 40.dp,
                        bottom = if (item.isVideoLike && item.sourceType != SourceType.REDGIFS_IFRAME) 46.dp else 18.dp
                    )
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Subreddit orange pill
                        Text(
                            text = item.subredditPrefixed,
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(ReelitColors.SubredditPillBg)
                                .clickable(enabled = !cinemaHidden) {
                                    onUserInteraction()
                                    onOpenSubreddit(item.subreddit)
                                }
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        )

                        // Contextual + Join / Joined pill ONLY on Subreddit feeds
                        if (feedType == FeedType.SUBREDDIT) {
                            Text(
                                text = if (isSubredditJoined) "Joined ✓" else "+ Join",
                                color = if (isSubredditJoined) ReelitColors.StatusConnectedText else Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (isSubredditJoined) ReelitColors.JoinedBg else ReelitColors.GlassButtonBg)
                                    .border(
                                        width = 1.dp,
                                        color = if (isSubredditJoined) ReelitColors.JoinedBorder else ReelitColors.GlassBorder,
                                        shape = RoundedCornerShape(12.dp)
                                    )
                                    .clickable(enabled = !cinemaHidden) {
                                        onUserInteraction()
                                        onToggleJoinSubreddit(item.subreddit)
                                    }
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }

                        if (item.over18) {
                            Text(
                                text = "18+",
                                color = ReelitColors.NsfwText,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(ReelitColors.NsfwBg)
                                    .border(1.dp, ReelitColors.NsfwBorder, RoundedCornerShape(8.dp))
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }

                    // Author + stats row
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "u/${item.author}",
                            color = ReelitColors.CreatorText,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clickable(enabled = !cinemaHidden && item.author != "[deleted]") {
                                onUserInteraction()
                                onOpenAuthor(item.author)
                            }
                        )
                        val metaSuffix = buildString {
                            append("· ")
                            append(ReelitFormatters.formatCount(item.score))
                            append(" pts")
                            val rel = ReelitFormatters.formatRelativeTime(item.createdUtc)
                            if (rel.isNotEmpty()) {
                                append(" · ")
                                append(rel)
                            }
                        }
                        Text(
                            text = metaSuffix,
                            color = ReelitColors.TextSecondary,
                            fontSize = 12.sp
                        )
                    }

                    // Title (tap to expand/collapse)
                    if (item.mediaType != MediaType.TEXT) {
                        Text(
                            text = item.title,
                            color = ReelitColors.TextPrimary,
                            fontSize = 14.sp,
                            lineHeight = 19.sp,
                            maxLines = if (titleExpanded) 8 else 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable(enabled = !cinemaHidden) {
                                onUserInteraction()
                                titleExpanded = !titleExpanded
                            }
                        )
                    }
                }
            }

            // Right Action Column (Sound, Save, More)
            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .alpha(chromeAlpha)
                    .navigationBarsPadding()
                    .padding(end = 12.dp, bottom = 78.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (item.isVideoLike && item.sourceType != SourceType.REDGIFS_IFRAME) {
                    val isSilent = item.isGif || !item.hasAudio
                    ActionCircleButton(
                        icon = if (isSilent || isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                        label = when {
                            isSilent -> "No Sound"
                            isMuted -> "Muted"
                            else -> "Sound"
                        },
                        enabled = !cinemaHidden && !isSilent,
                        highlighted = !isSilent && !isMuted,
                        onClick = {
                            onUserInteraction()
                            // Unmuting a paused video resumes playback per CURRENT_BUGS invariant
                            if (isMuted && userPaused) {
                                userPaused = false
                                playerPool.setActivePlayWhenReady(pageIndex, true)
                            }
                            onToggleMute()
                        }
                    )
                }

                ActionCircleButton(
                    icon = if (item.saved) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                    label = if (item.saved) "Saved" else "Save",
                    enabled = !cinemaHidden,
                    highlighted = item.saved,
                    onClick = {
                        onUserInteraction()
                        onOpenSaveSheet()
                    }
                )

                ActionCircleButton(
                    icon = Icons.Default.MoreHoriz,
                    label = "More",
                    enabled = !cinemaHidden,
                    highlighted = false,
                    onClick = {
                        onUserInteraction()
                        onOpenMoreSheet()
                    }
                )
            }

            // Interactive Video Scrubber at bottom
            if (item.isVideoLike && item.sourceType != SourceType.REDGIFS_IFRAME && isActive) {
                val player = remember(pageIndex) { playerPool.playerForPage(pageIndex) }
                VideoScrubberBar(
                    positionMs = if (isScrubbing && durationMs > 0L) (scrubFraction * durationMs).toLong() else positionMs,
                    bufferedMs = bufferedMs,
                    durationMs = durationMs,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .alpha(chromeAlpha)
                        .navigationBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    onScrubStart = { fraction ->
                        isScrubbing = true
                        scrubFraction = fraction
                        onScrubbingChanged(true)
                        onUserInteraction()
                    },
                    onScrubMove = { fraction ->
                        scrubFraction = fraction
                    },
                    onScrubEnd = { fraction ->
                        val targetMs = if (durationMs > 0L) (fraction * durationMs).toLong() else 0L
                        if (durationMs > 0L) {
                            player.seekTo(targetMs)
                            positionMs = targetMs
                        }
                        isScrubbing = false
                        onScrubbingChanged(false)
                        onUserInteraction()
                    },
                    onScrubCancel = {
                        isScrubbing = false
                        onScrubbingChanged(false)
                    }
                )
            }
        }
    }
}

@Composable
private fun ActionCircleButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    highlighted: Boolean,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(CircleShape)
                .background(if (highlighted) ReelitColors.Orange else ReelitColors.GlassButtonBg)
                .border(
                    width = 1.dp,
                    color = if (highlighted) ReelitColors.Orange else ReelitColors.GlassBorder,
                    shape = CircleShape
                )
                .clickable(enabled = enabled, onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = Color.White,
                modifier = Modifier.size(22.dp)
            )
        }
        Text(
            text = label,
            color = ReelitColors.TextPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun VideoScrubberBar(
    positionMs: Long,
    bufferedMs: Long,
    durationMs: Long,
    modifier: Modifier = Modifier,
    onScrubStart: (Float) -> Unit,
    onScrubMove: (Float) -> Unit,
    onScrubEnd: (Float) -> Unit,
    onScrubCancel: () -> Unit
) {
    var widthPx by remember { mutableFloatStateOf(1f) }
    val safeDuration = durationMs.coerceAtLeast(0L)
    val latestDuration by rememberUpdatedState(safeDuration)
    val latestOnScrubStart by rememberUpdatedState(onScrubStart)
    val latestOnScrubMove by rememberUpdatedState(onScrubMove)
    val latestOnScrubEnd by rememberUpdatedState(onScrubEnd)
    val latestOnScrubCancel by rememberUpdatedState(onScrubCancel)

    val playFraction = if (safeDuration > 0L) (positionMs.toFloat() / safeDuration).coerceIn(0f, 1f) else 0f
    val bufferedFraction = if (safeDuration > 0L) (bufferedMs.toFloat() / safeDuration).coerceIn(0f, 1f) else 0f
    var lastDragFraction by remember { mutableFloatStateOf(playFraction) }
    var isDragging by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            if (isDragging) {
                isDragging = false
                latestOnScrubCancel()
            }
        }
    }

    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = ReelitFormatters.formatDuration(positionMs),
                color = ReelitColors.ScrubberTime,
                fontSize = 11.sp
            )
            Text(
                text = ReelitFormatters.formatDuration(safeDuration),
                color = ReelitColors.ScrubberTime,
                fontSize = 11.sp
            )
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
                .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        if (latestDuration > 0L) {
                            val f = (offset.x / widthPx).coerceIn(0f, 1f)
                            latestOnScrubStart(f)
                            latestOnScrubEnd(f)
                        }
                    }
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            if (latestDuration > 0L) {
                                val f = (offset.x / widthPx).coerceIn(0f, 1f)
                                lastDragFraction = f
                                isDragging = true
                                latestOnScrubStart(f)
                            }
                        },
                        onHorizontalDrag = { change, _ ->
                            if (isDragging && latestDuration > 0L) {
                                change.consume()
                                val f = (change.position.x / widthPx).coerceIn(0f, 1f)
                                lastDragFraction = f
                                latestOnScrubMove(f)
                            }
                        },
                        onDragEnd = {
                            if (isDragging) {
                                isDragging = false
                                if (latestDuration > 0L) {
                                    latestOnScrubEnd(lastDragFraction)
                                } else {
                                    latestOnScrubCancel()
                                }
                            }
                        },
                        onDragCancel = {
                            if (isDragging) {
                                isDragging = false
                                if (latestDuration > 0L) {
                                    latestOnScrubEnd(lastDragFraction)
                                } else {
                                    latestOnScrubCancel()
                                }
                            }
                        }
                    )
                },
            contentAlignment = Alignment.CenterStart
        ) {
            // Track background
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(ReelitColors.ScrubberTrack)
            )
            // Buffered range
            Box(
                modifier = Modifier
                    .fillMaxWidth(bufferedFraction)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(ReelitColors.ScrubberBuffered)
            )
            // Active orange fill
            Box(
                modifier = Modifier
                    .fillMaxWidth(playFraction)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(ReelitColors.Orange)
            )
            // Thumb dot positioned cleanly across the full track width
            val thumbTravel = (maxWidth - 12.dp).coerceAtLeast(0.dp)
            val thumbOffset = ((maxWidth - 12.dp) * playFraction).coerceIn(0.dp, thumbTravel)
            Box(
                modifier = Modifier
                    .offset(x = thumbOffset)
                    .size(12.dp)
                    .clip(CircleShape)
                    .background(Color.White)
            )
        }
    }
}

@Composable
private fun GalleryMediaContent(
    pageIndex: Int,
    itemId: String,
    slides: List<GallerySlide>,
    isActive: Boolean,
    isMuted: Boolean,
    userPaused: Boolean,
    playerPool: ReelPlayerPool,
    rebindToken: Long,
    onPlayingStateChanged: (Boolean) -> Unit,
    onTogglePause: () -> Unit,
    onResetPause: () -> Unit,
    onSlideChanged: (Int) -> Unit,
    onUserInteraction: () -> Unit
) {
    if (slides.isEmpty()) {
        LaunchedEffect(isActive) {
            if (isActive) onPlayingStateChanged(false)
        }
        return
    }
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { slides.size })

    LaunchedEffect(pagerState.currentPage) {
        onResetPause()
    }

    LaunchedEffect(pagerState.currentPage, isActive) {
        if (isActive) {
            onSlideChanged(pagerState.currentPage)
            val currentSlide = slides.getOrNull(pagerState.currentPage)
            if (currentSlide?.mp4Url.isNullOrBlank()) {
                onPlayingStateChanged(false)
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        HorizontalPager(
            state = pagerState,
            beyondViewportPageCount = 1,
            modifier = Modifier.fillMaxSize()
        ) { slideIndex ->
            val slide = slides[slideIndex]
            val isSlideActive = isActive && pagerState.currentPage == slideIndex

            if (!slide.mp4Url.isNullOrBlank()) {
                GalleryMp4Slide(
                    pageIndex = pageIndex,
                    itemId = itemId,
                    slide = slide,
                    isSlideActive = isSlideActive,
                    isMuted = isMuted,
                    userPaused = userPaused,
                    playerPool = playerPool,
                    rebindToken = rebindToken,
                    onPlayingStateChanged = onPlayingStateChanged,
                    onTap = onTogglePause,
                    onResetPause = onResetPause,
                    onUserInteraction = onUserInteraction
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(slide.id) {
                            detectTapGestures(onTap = { onUserInteraction() })
                        },
                    contentAlignment = Alignment.Center
                ) {
                    AsyncImage(
                        model = slide.url,
                        contentDescription = slide.caption,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }

        // Gallery dots indicator
        if (slides.size > 1) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 56.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0x66000000))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val maxVisible = slides.size.coerceAtMost(12)
                for (i in 0 until maxVisible) {
                    val selected = pagerState.currentPage == i || (i == maxVisible - 1 && pagerState.currentPage >= maxVisible)
                    Box(
                        modifier = Modifier
                            .width(if (selected) 18.dp else 6.dp)
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(if (selected) ReelitColors.Orange else ReelitColors.GalleryDotInactive)
                    )
                }
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun GalleryMp4Slide(
    pageIndex: Int,
    itemId: String,
    slide: GallerySlide,
    isSlideActive: Boolean,
    isMuted: Boolean,
    userPaused: Boolean,
    playerPool: ReelPlayerPool,
    rebindToken: Long,
    onPlayingStateChanged: (Boolean) -> Unit,
    onTap: () -> Unit,
    onResetPause: () -> Unit,
    onUserInteraction: () -> Unit
) {
    val mp4Url = slide.mp4Url ?: return
    val mediaKey = remember(itemId, slide.id) { "${itemId}_${slide.id}" }
    val player = remember(pageIndex) { playerPool.playerForPage(pageIndex) }
    val latestOnTap by rememberUpdatedState(onTap)

    var firstFrameRendered by remember(mediaKey, mp4Url, rebindToken) { mutableStateOf(false) }
    var isBuffering by remember(mediaKey, mp4Url, rebindToken) { mutableStateOf(true) }
    var hasPlaybackError by remember(mediaKey, mp4Url, rebindToken) { mutableStateOf(false) }

    LaunchedEffect(pageIndex, mediaKey, mp4Url, isSlideActive, isMuted, userPaused, rebindToken) {
        if (isSlideActive) {
            playerPool.bindDirectMedia(
                pageIndex = pageIndex,
                mediaKey = mediaKey,
                url = mp4Url,
                isActive = true,
                isMuted = isMuted,
                userPaused = userPaused,
                hasAudio = false
            )
            if (playerPool.isSlotBoundTo(pageIndex, mediaKey)) {
                val st = player.playbackState
                isBuffering = st == Player.STATE_BUFFERING
                if (st == Player.STATE_READY && player.videoSize.width > 0) {
                    firstFrameRendered = true
                }
                hasPlaybackError = playerPool.hasTerminalError(pageIndex, mediaKey)
                onPlayingStateChanged(player.isPlaying)
            }
        } else {
            firstFrameRendered = false
            isBuffering = true
            hasPlaybackError = false
            playerPool.unbindPageIfMatches(pageIndex, mediaKey)
        }
    }

    DisposableEffect(player, pageIndex, mediaKey, isSlideActive, rebindToken) {
        if (isSlideActive && playerPool.isSlotBoundTo(pageIndex, mediaKey)) {
            val st = player.playbackState
            isBuffering = st == Player.STATE_BUFFERING
            if (st == Player.STATE_READY && player.videoSize.width > 0) {
                firstFrameRendered = true
            }
            hasPlaybackError = playerPool.hasTerminalError(pageIndex, mediaKey)
            onPlayingStateChanged(player.isPlaying)
        }
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                if (!playerPool.isSlotBoundTo(pageIndex, mediaKey)) return
                firstFrameRendered = true
                hasPlaybackError = false
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (!playerPool.isSlotBoundTo(pageIndex, mediaKey)) return
                isBuffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) {
                    hasPlaybackError = false
                    if (player.videoSize.width > 0) {
                        firstFrameRendered = true
                    }
                }
                if (isSlideActive) {
                    onPlayingStateChanged(player.isPlaying)
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!playerPool.isSlotBoundTo(pageIndex, mediaKey)) return
                if (isPlaying) {
                    hasPlaybackError = false
                }
                if (isSlideActive) {
                    onPlayingStateChanged(isPlaying)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (!playerPool.isSlotBoundTo(pageIndex, mediaKey)) return
                val terminal = playerPool.hasTerminalError(pageIndex, mediaKey)
                hasPlaybackError = terminal
                if (terminal) {
                    isBuffering = false
                    if (isSlideActive) {
                        onPlayingStateChanged(false)
                    }
                }
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
        }
    }

    DisposableEffect(pageIndex, mediaKey) {
        onDispose {
            playerPool.unbindPageIfMatches(pageIndex, mediaKey)
        }
    }

    val attachedPlayer = if (isSlideActive) player else null

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(slide.id) {
                detectTapGestures(onTap = { latestOnTap() })
            }
    ) {
        AndroidView(
            factory = { ctx ->
                (LayoutInflater.from(ctx).inflate(R.layout.reel_player_view, null) as PlayerView).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    this.player = attachedPlayer
                }
            },
            update = { view ->
                if (view.player !== attachedPlayer) {
                    view.player = attachedPlayer
                }
            },
            onRelease = { view ->
                view.player = null
            },
            modifier = Modifier.fillMaxSize()
        )

        if ((!firstFrameRendered || !isSlideActive) && !slide.safePosterUrl.isNullOrBlank()) {
            AsyncImage(
                model = slide.safePosterUrl,
                contentDescription = slide.caption,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        }

        if (isSlideActive && hasPlaybackError) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(20.dp))
                    .background(ReelitColors.MenuSurface)
                    .border(1.dp, ReelitColors.GlassBorder, RoundedCornerShape(20.dp))
                    .padding(horizontal = 24.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Couldn't play video",
                    color = ReelitColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Button(
                    onClick = {
                        onUserInteraction()
                        hasPlaybackError = false
                        isBuffering = true
                        onResetPause()
                        playerPool.retryPage(pageIndex)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ReelitColors.Orange),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(
                        text = "Retry",
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        } else if (isSlideActive && isBuffering && !userPaused) {
            CircularProgressIndicator(
                color = ReelitColors.Orange,
                strokeWidth = 3.dp,
                modifier = Modifier
                    .size(38.dp)
                    .align(Alignment.Center)
            )
        }
    }
}

@Composable
private fun TextPostCard(
    item: ReelItem,
    onUserInteraction: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(item.id) {
                detectTapGestures(onTap = { onUserInteraction() })
            }
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(start = 20.dp, end = 20.dp, top = 68.dp, bottom = 88.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(ReelitColors.TextCardSurface)
                .border(1.dp, ReelitColors.GlassBorder, RoundedCornerShape(24.dp))
                .padding(20.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = item.title,
                color = ReelitColors.TextPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                lineHeight = 24.sp
            )
            if (item.selfText.isNotBlank()) {
                Text(
                    text = remember(item.selfText) { renderBasicMarkdown(item.selfText) },
                    color = ReelitColors.TextSecondary,
                    fontSize = 14.sp,
                    lineHeight = 21.sp
                )
            }
        }
    }
}

private val MARKDOWN_HEADING_REGEX = Regex("^(#{1,6})\\s+(.*)$")
private val MARKDOWN_QUOTE_REGEX = Regex("^>\\s?(.*)$")
private val MARKDOWN_INLINE_REGEX = Regex(
    "\\[([^\\]]+)\\]\\(([^)\\s]+)\\)|\\*\\*([^*]+)\\*\\*|~~([^~]+)~~|`([^`]+)`|\\*([^*]+)\\*"
)

private fun AnnotatedString.Builder.appendInlineMarkdown(line: String) {
    var cursor = 0
    for (match in MARKDOWN_INLINE_REGEX.findAll(line)) {
        if (match.range.first > cursor) {
            append(line.substring(cursor, match.range.first))
        }
        when {
            match.groups[1] != null -> {
                withStyle(
                    SpanStyle(
                        color = ReelitColors.DownloadBlue,
                        textDecoration = TextDecoration.Underline
                    )
                ) {
                    append(match.groups[1]!!.value)
                }
            }
            match.groups[3] != null -> {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = Color.White)) {
                    append(match.groups[3]!!.value)
                }
            }
            match.groups[4] != null -> {
                withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                    append(match.groups[4]!!.value)
                }
            }
            match.groups[5] != null -> {
                withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        color = Color(0xFFE2E8F0),
                        background = Color(0x33FFFFFF)
                    )
                ) {
                    append(match.groups[5]!!.value)
                }
            }
            match.groups[6] != null -> {
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    append(match.groups[6]!!.value)
                }
            }
            else -> append(match.value)
        }
        cursor = match.range.last + 1
    }
    if (cursor < line.length) {
        append(line.substring(cursor))
    }
}

private fun renderBasicMarkdown(raw: String): AnnotatedString {
    val lines = raw.replace("\r\n", "\n").split('\n')
    return buildAnnotatedString {
        lines.forEachIndexed { index, line ->
            if (index > 0) append('\n')
            val headingMatch = MARKDOWN_HEADING_REGEX.matchEntire(line)
            val quoteMatch = if (headingMatch == null) MARKDOWN_QUOTE_REGEX.matchEntire(line) else null
            when {
                headingMatch != null -> {
                    val level = headingMatch.groupValues[1].length
                    val content = headingMatch.groupValues[2]
                    withStyle(
                        SpanStyle(
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            fontSize = if (level == 1) 17.sp else 15.sp
                        )
                    ) {
                        appendInlineMarkdown(content)
                    }
                }
                quoteMatch != null -> {
                    withStyle(SpanStyle(color = ReelitColors.Orange, fontWeight = FontWeight.Bold)) {
                        append("│ ")
                    }
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic, color = ReelitColors.TextSecondary)) {
                        appendInlineMarkdown(quoteMatch.groupValues[1])
                    }
                }
                else -> appendInlineMarkdown(line)
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun RedgifsIframeFallback(
    embedUrl: String,
    isActive: Boolean,
    modifier: Modifier = Modifier
) {
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    LaunchedEffect(isActive, webViewRef) {
        val webView = webViewRef ?: return@LaunchedEffect
        if (isActive) {
            webView.onResume()
        } else {
            webView.onPause()
        }
    }

    AndroidView(
        factory = { ctx ->
            WebView(ctx).apply {
                setBackgroundColor(android.graphics.Color.BLACK)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                settings.userAgentString = SessionManager.MOBILE_CHROME_USER_AGENT
                webViewClient = WebViewClient()
                tag = embedUrl
                loadUrl(embedUrl)
                if (!isActive) {
                    onPause()
                }
                webViewRef = this
            }
        },
        update = { view ->
            if (view.tag != embedUrl) {
                view.tag = embedUrl
                view.loadUrl(embedUrl)
            }
        },
        onRelease = { view ->
            view.onPause()
            view.stopLoading()
            view.webViewClient = WebViewClient()
            view.destroy()
            webViewRef = null
        },
        modifier = modifier
    )
}
