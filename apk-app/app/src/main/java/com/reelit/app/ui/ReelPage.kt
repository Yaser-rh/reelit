package com.reelit.app.ui

import android.annotation.SuppressLint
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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import com.reelit.app.R
import com.reelit.app.ReelitApp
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
    isActive: Boolean,
    isMuted: Boolean,
    cinemaHidden: Boolean,
    feedType: FeedType,
    isSubredditJoined: Boolean,
    playerPool: ReelPlayerPool,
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

    // Reset userPaused when swiping away
    LaunchedEffect(isActive) {
        if (!isActive) {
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
        // Subtle ambient backdrop ONLY for the active reel (saves GPU off-screen)
        val backdropUrl = remember(item.id, item.thumbnailUrl, item.imageUrl, item.gallerySlides) {
            when (item.mediaType) {
                MediaType.IMAGE -> item.thumbnailUrl ?: item.imageUrl
                MediaType.GALLERY -> item.gallerySlides.firstOrNull()?.safePosterUrl
                MediaType.VIDEO, MediaType.REDGIFS -> item.thumbnailUrl
                MediaType.TEXT -> null
            }
        }
        if (isActive && !backdropUrl.isNullOrBlank()) {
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

        when (item.mediaType) {
            MediaType.VIDEO, MediaType.REDGIFS -> {
                if (item.sourceType == SourceType.REDGIFS_IFRAME && !item.embedUrl.isNullOrBlank()) {
                    RedgifsIframeFallback(
                        embedUrl = item.embedUrl,
                        modifier = Modifier.fillMaxSize()
                    )
                    LaunchedEffect(isActive) {
                        if (isActive) onPlayingStateChanged(false)
                    }
                } else {
                    val player = remember(pageIndex) { playerPool.playerForPage(pageIndex) }
                    var firstFrameRendered by remember(item.id, item.videoUrl, item.hlsUrl) {
                        mutableStateOf(false)
                    }
                    var isBuffering by remember(item.id) { mutableStateOf(true) }

                    // Bind/update ExoPlayer slot whenever active state, source URL, mute, or pause changes
                    LaunchedEffect(
                        pageIndex,
                        item.id,
                        item.videoUrl,
                        item.hlsUrl,
                        item.sourceType,
                        isActive,
                        isMuted,
                        userPaused
                    ) {
                        playerPool.bindPage(
                            pageIndex = pageIndex,
                            item = item,
                            isActive = isActive,
                            isMuted = isMuted,
                            userPaused = userPaused,
                            onPlaybackError = onPlaybackError
                        )
                    }

                    // Listen for player state & first frame
                    DisposableEffect(player, item.id, isActive) {
                        val listener = object : Player.Listener {
                            override fun onRenderedFirstFrame() {
                                firstFrameRendered = true
                            }

                            override fun onPlaybackStateChanged(playbackState: Int) {
                                isBuffering = playbackState == Player.STATE_BUFFERING
                                if (playbackState == Player.STATE_READY && player.videoSize.width > 0) {
                                    firstFrameRendered = true
                                }
                                if (isActive) {
                                    onPlayingStateChanged(player.isPlaying)
                                }
                            }

                            override fun onIsPlayingChanged(isPlaying: Boolean) {
                                if (isActive) {
                                    onPlayingStateChanged(isPlaying)
                                }
                            }
                        }
                        player.addListener(listener)
                        onDispose {
                            player.removeListener(listener)
                        }
                    }

                    // Poll scrubber position smoothly while active
                    LaunchedEffect(isActive, player, item.id) {
                        if (!isActive) return@LaunchedEffect
                        while (true) {
                            if (!isScrubbing) {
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
                            .pointerInput(item.id, isActive) {
                                detectTapGestures(
                                    onTap = {
                                        onUserInteraction()
                                        if (isActive && (!item.videoUrl.isNullOrBlank() || !item.hlsUrl.isNullOrBlank())) {
                                            userPaused = !userPaused
                                            playerPool.setActivePlayWhenReady(pageIndex, !userPaused)
                                            flashIcon = if (userPaused) Icons.Default.Pause else Icons.Default.PlayArrow
                                            flashToken = System.nanoTime()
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

                        // Buffering / Redgifs resolving spinner
                        if (isActive && (item.sourceType == SourceType.REDGIFS_PENDING || (isBuffering && !userPaused))) {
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
                LaunchedEffect(isActive) {
                    if (isActive) onPlayingStateChanged(false)
                }
                GalleryMediaContent(
                    slides = item.gallerySlides,
                    isActive = isActive,
                    isMuted = isMuted,
                    userPaused = userPaused,
                    onTogglePause = {
                        onUserInteraction()
                        userPaused = !userPaused
                        flashIcon = if (userPaused) Icons.Default.Pause else Icons.Default.PlayArrow
                        flashToken = System.nanoTime()
                    },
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
    onScrubEnd: (Float) -> Unit
) {
    var widthPx by remember { mutableFloatStateOf(1f) }
    val safeDuration = durationMs.coerceAtLeast(0L)
    val playFraction = if (safeDuration > 0L) (positionMs.toFloat() / safeDuration).coerceIn(0f, 1f) else 0f
    val bufferedFraction = if (safeDuration > 0L) (bufferedMs.toFloat() / safeDuration).coerceIn(0f, 1f) else 0f
    var lastDragFraction by remember { mutableFloatStateOf(playFraction) }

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

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
                .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(safeDuration) {
                    detectTapGestures { offset ->
                        if (safeDuration > 0L) {
                            val f = (offset.x / widthPx).coerceIn(0f, 1f)
                            onScrubStart(f)
                            onScrubEnd(f)
                        }
                    }
                }
                .pointerInput(safeDuration) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            if (safeDuration > 0L) {
                                val f = (offset.x / widthPx).coerceIn(0f, 1f)
                                lastDragFraction = f
                                onScrubStart(f)
                            }
                        },
                        onHorizontalDrag = { change, _ ->
                            if (safeDuration > 0L) {
                                change.consume()
                                val f = (change.position.x / widthPx).coerceIn(0f, 1f)
                                lastDragFraction = f
                                onScrubMove(f)
                            }
                        },
                        onDragEnd = {
                            if (safeDuration > 0L) {
                                onScrubEnd(lastDragFraction)
                            }
                        },
                        onDragCancel = {
                            if (safeDuration > 0L) {
                                onScrubEnd(lastDragFraction)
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
            // Thumb dot
            Box(
                modifier = Modifier
                    .fillMaxWidth(playFraction.coerceAtLeast(0.001f))
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(Color.White)
                )
            }
        }
    }
}

@Composable
private fun GalleryMediaContent(
    slides: List<GallerySlide>,
    isActive: Boolean,
    isMuted: Boolean,
    userPaused: Boolean,
    onTogglePause: () -> Unit,
    onSlideChanged: (Int) -> Unit,
    onUserInteraction: () -> Unit
) {
    if (slides.isEmpty()) return
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { slides.size })

    LaunchedEffect(pagerState.currentPage, isActive) {
        if (isActive) {
            onSlideChanged(pagerState.currentPage)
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
                    slide = slide,
                    isSlideActive = isSlideActive,
                    isMuted = isMuted,
                    userPaused = userPaused,
                    onTap = onTogglePause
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
                    .padding(top = 92.dp)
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
    slide: GallerySlide,
    isSlideActive: Boolean,
    isMuted: Boolean,
    userPaused: Boolean,
    onTap: () -> Unit
) {
    val context = LocalContext.current
    val player = remember(slide.mp4Url) {
        val app = context.applicationContext as ReelitApp
        val dataSourceFactory = OkHttpDataSource.Factory { request ->
            app.networkModule.getMediaClient().newCall(request)
        }
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_ONE
                setMediaItem(MediaItem.fromUri(slide.mp4Url!!))
                prepare()
            }
    }

    LaunchedEffect(isSlideActive, isMuted, userPaused) {
        player.volume = if (isMuted) 0f else 1f
        player.playWhenReady = isSlideActive && !userPaused
    }

    DisposableEffect(player) {
        onDispose {
            player.release()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(slide.id) {
                detectTapGestures(onTap = { onTap() })
            }
    ) {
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
            modifier = Modifier.fillMaxSize()
        )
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
            .padding(horizontal = 20.dp, vertical = 104.dp),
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

private fun renderBasicMarkdown(raw: String): AnnotatedString {
    val tokenRegex = Regex("(\\*\\*[^*]+\\*\\*|\\*[^*]+\\*)")
    return buildAnnotatedString {
        var cursor = 0
        for (match in tokenRegex.findAll(raw)) {
            if (match.range.first > cursor) {
                append(raw.substring(cursor, match.range.first))
            }
            val token = match.value
            if (token.startsWith("**") && token.endsWith("**") && token.length > 4) {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = Color.White)) {
                    append(token.substring(2, token.length - 2))
                }
            } else if (token.startsWith("*") && token.endsWith("*") && token.length > 2) {
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    append(token.substring(1, token.length - 1))
                }
            } else {
                append(token)
            }
            cursor = match.range.last + 1
        }
        if (cursor < raw.length) {
            append(raw.substring(cursor))
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun RedgifsIframeFallback(
    embedUrl: String,
    modifier: Modifier = Modifier
) {
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.stopLoading()
            webViewRef?.destroy()
            webViewRef = null
        }
    }

    AndroidView(
        factory = { ctx ->
            WebView(ctx).apply {
                setBackgroundColor(android.graphics.Color.BLACK)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                webViewClient = WebViewClient()
                loadUrl(embedUrl)
                webViewRef = this
            }
        },
        modifier = modifier
    )
}
