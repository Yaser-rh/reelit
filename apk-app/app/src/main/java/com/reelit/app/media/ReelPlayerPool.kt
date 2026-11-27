package com.reelit.app.media

import android.content.Context
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import com.reelit.app.auth.SessionManager
import com.reelit.app.data.DebugLogger
import com.reelit.app.data.MediaType
import com.reelit.app.data.ReelItem
import com.reelit.app.data.SourceType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import java.io.File

@OptIn(UnstableApi::class)
class ReelPlayerPool(
    private val context: Context,
    private val okHttpClientProvider: () -> OkHttpClient
) {
    private enum class PlaybackMode {
        NONE,
        HLS,
        MERGED_AUDIO,
        PROGRESSIVE_VIDEO_ONLY,
        PROGRESSIVE_DIRECT
    }

    private data class SlotState(
        var boundPageIndex: Int = -1,
        var boundItemId: String? = null,
        var boundItem: ReelItem? = null,
        var directUrl: String? = null,
        var directHasAudio: Boolean = false,
        var sourceSignature: String? = null,
        var mode: PlaybackMode = PlaybackMode.NONE,
        var hlsFailed: Boolean = false,
        var audioCandidateIndex: Int = -1,
        var currentProgressiveUrl: String? = null,
        var triedAlternateRedgifsUrl: Boolean = false,
        var isActive: Boolean = false,
        var isMuted: Boolean = true,
        var userPaused: Boolean = false,
        var pausedByAudioFocus: Boolean = false,
        var terminalError: Boolean = false,
        var onPlaybackError: ((ReelItem, Boolean) -> Unit)? = null
    ) {
        fun reset() {
            boundPageIndex = -1
            boundItemId = null
            boundItem = null
            directUrl = null
            directHasAudio = false
            sourceSignature = null
            mode = PlaybackMode.NONE
            hlsFailed = false
            audioCandidateIndex = -1
            currentProgressiveUrl = null
            triedAlternateRedgifsUrl = false
            isActive = false
            pausedByAudioFocus = false
            terminalError = false
            onPlaybackError = null
        }
    }

    private data class ActiveSlotSnapshot(
        val slotIdx: Int,
        val pageIndex: Int,
        val itemId: String,
        val item: ReelItem?,
        val directUrl: String?,
        val directHasAudio: Boolean,
        val isMuted: Boolean,
        val userPaused: Boolean,
        val onPlaybackError: ((ReelItem, Boolean) -> Unit)?
    )

    private val appContext: Context = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cacheLock = Any()

    @Volatile
    private var released: Boolean = false

    private val audioManager: AudioManager? =
        appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var hasAudioFocus: Boolean = false
    private var isAudioDucked: Boolean = false
    private var pausedByTransientAudioFocus: Boolean = false

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        if (released) return@OnAudioFocusChangeListener
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasAudioFocus = false
                isAudioDucked = false
                pausedByTransientAudioFocus = false
                for (i in 0 until POOL_SIZE) {
                    if (slots[i].isActive) {
                        slots[i].pausedByAudioFocus = true
                        players[i].playWhenReady = false
                    }
                }
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                hasAudioFocus = false
                isAudioDucked = false
                var pausedActiveSlot = false
                for (i in 0 until POOL_SIZE) {
                    if (slots[i].isActive) {
                        slots[i].pausedByAudioFocus = true
                        players[i].playWhenReady = false
                        pausedActiveSlot = true
                    }
                }
                pausedByTransientAudioFocus = pausedActiveSlot
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                isAudioDucked = true
                for (i in 0 until POOL_SIZE) {
                    if (slots[i].isActive) {
                        players[i].volume = computeEffectiveVolume(
                            slot = slots[i],
                            isActive = true,
                            isMuted = slots[i].isMuted
                        )
                    }
                }
            }

            AudioManager.AUDIOFOCUS_GAIN -> {
                hasAudioFocus = true
                isAudioDucked = false
                val shouldResume = pausedByTransientAudioFocus
                pausedByTransientAudioFocus = false
                for (i in 0 until POOL_SIZE) {
                    val slot = slots[i]
                    val player = players[i]
                    if (slot.isActive) {
                        if (shouldResume) {
                            slot.pausedByAudioFocus = false
                        }
                        player.volume = computeEffectiveVolume(
                            slot = slot,
                            isActive = true,
                            isMuted = slot.isMuted
                        )
                        if (shouldResume && !slot.userPaused && !slot.terminalError && player.mediaItemCount > 0) {
                            player.playWhenReady = true
                        }
                    }
                }
            }
        }
    }

    private val audioFocusRequest: AudioFocusRequest =
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                PlatformAudioAttributes.Builder()
                    .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
                    .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
            )
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(audioFocusListener, mainHandler)
            .build()

    private val cacheDir: File = File(appContext.cacheDir, CACHE_DIR_NAME).apply { mkdirs() }
    private val databaseProvider = StandaloneDatabaseProvider(appContext)
    private val simpleCache: SimpleCache = SimpleCache(
        cacheDir,
        LeastRecentlyUsedCacheEvictor(MAX_CACHE_BYTES),
        databaseProvider
    )

    // Delegates every request to okHttpClientProvider() so DoH toggles take effect immediately.
    private val dynamicCallFactory = Call.Factory { request ->
        okHttpClientProvider().newCall(request)
    }

    private val upstreamDataSourceFactory: OkHttpDataSource.Factory =
        OkHttpDataSource.Factory(dynamicCallFactory)
            .setDefaultRequestProperties(mapOf("User-Agent" to SessionManager.MOBILE_CHROME_USER_AGENT))

    private val cacheDataSourceFactory: CacheDataSource.Factory =
        CacheDataSource.Factory()
            .setCache(simpleCache)
            .setUpstreamDataSourceFactory(upstreamDataSourceFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    private val hlsMediaSourceFactory: HlsMediaSource.Factory =
        HlsMediaSource.Factory(cacheDataSourceFactory)
            .setAllowChunklessPreparation(true)

    private val progressiveMediaSourceFactory: ProgressiveMediaSource.Factory =
        ProgressiveMediaSource.Factory(cacheDataSourceFactory)

    // Bounded history of item IDs whose HLS playlist failed so revisiting skips broken HLS.
    private val hlsFailedItems = LinkedHashSet<String>()

    private val slots: Array<SlotState> = Array(POOL_SIZE) { SlotState() }
    private val listeners: Array<Player.Listener>
    private val players: Array<ExoPlayer>

    init {
        val metrics = appContext.resources.displayMetrics
        val maxScreenDim = maxOf(metrics.widthPixels, metrics.heightPixels).coerceAtLeast(1080)
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        listeners = Array(POOL_SIZE) { slotIdx ->
            object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    handleSlotPlaybackError(slotIdx, error)
                }
            }
        }

        players = Array(POOL_SIZE) { slotIdx ->
            val trackSelector = DefaultTrackSelector(appContext).apply {
                setParameters(
                    buildUponParameters()
                        .setMaxVideoSize(maxScreenDim, maxScreenDim)
                )
            }
            val loadControl = DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    MIN_BUFFER_MS,
                    MAX_BUFFER_MS,
                    BUFFER_FOR_PLAYBACK_MS,
                    BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
                )
                .build()

            ExoPlayer.Builder(appContext)
                .setTrackSelector(trackSelector)
                .setLoadControl(loadControl)
                .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ false)
                .build()
                .apply {
                    repeatMode = Player.REPEAT_MODE_ONE
                    volume = 0f
                    playWhenReady = false
                    addListener(listeners[slotIdx])
                }
        }

        DebugLogger.log(TAG, "Initialized $POOL_SIZE-slot ExoPlayer pool (maxDim=$maxScreenDim, cache=${MAX_CACHE_BYTES / (1024 * 1024)}MB)")
    }

    fun playerForPage(pageIndex: Int): ExoPlayer {
        return players[slotIndex(pageIndex)]
    }

    fun isSlotBoundTo(pageIndex: Int, itemId: String): Boolean {
        if (released) return false
        val slot = slots[slotIndex(pageIndex)]
        return slot.boundPageIndex == pageIndex && slot.boundItemId == itemId
    }

    fun hasTerminalError(pageIndex: Int, itemId: String): Boolean {
        if (released) return false
        val slot = slots[slotIndex(pageIndex)]
        return slot.boundPageIndex == pageIndex && slot.boundItemId == itemId && slot.terminalError
    }

    fun retryPage(pageIndex: Int) {
        if (released) return
        val slotIdx = slotIndex(pageIndex)
        val slot = slots[slotIdx]
        if (slot.boundPageIndex != pageIndex || slot.boundItemId == null) return

        slot.terminalError = false
        slot.triedAlternateRedgifsUrl = false
        slot.currentProgressiveUrl = null
        slot.userPaused = false
        slot.pausedByAudioFocus = false
        if (slot.isActive) {
            pausedByTransientAudioFocus = false
        }

        val item = slot.boundItem
        if (item != null) {
            hlsFailedItems.remove(item.id)
            slot.hlsFailed = false
            slot.audioCandidateIndex = -1
            prepareInitialSource(slotIdx, item)
            return
        }

        val directUrl = slot.directUrl
        if (!directUrl.isNullOrBlank()) {
            prepareDirectSource(slotIdx, directUrl)
        }
    }

    fun bindPage(
        pageIndex: Int,
        item: ReelItem,
        isActive: Boolean,
        isMuted: Boolean,
        userPaused: Boolean,
        onPlaybackError: (ReelItem, Boolean) -> Unit
    ) {
        if (released) return

        val slotIdx = slotIndex(pageIndex)
        val slot = slots[slotIdx]
        val player = players[slotIdx]

        // Pause the other slots cleanly whenever a page becomes active (even if the active page is an image/text).
        if (isActive) {
            pauseOtherSlots(slotIdx)
        }

        val signature = computePlayableSignature(item)
        if (signature == null) {
            if (slot.boundItemId != null || player.mediaItemCount > 0) {
                player.playWhenReady = false
                player.volume = 0f
                player.stop()
                player.clearMediaItems()
            }
            slot.reset()
            syncAudioFocus()
            return
        }

        // Fast path: same item & playable URL signature already bound to this slot -> only update volume/playWhenReady.
        if (slot.boundItemId == item.id && slot.sourceSignature == signature) {
            val wasActive = slot.isActive
            slot.boundPageIndex = pageIndex
            slot.boundItem = item
            slot.isActive = isActive
            slot.isMuted = isMuted
            slot.userPaused = userPaused
            slot.onPlaybackError = onPlaybackError
            if (!wasActive && isActive) {
                slot.pausedByAudioFocus = false
                pausedByTransientAudioFocus = false
            }

            applyPlaybackControls(slotIdx)
            if (!slot.terminalError && player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0) {
                player.prepare()
            }
            return
        }

        // Bind new item or updated playable source (e.g. Redgifs resolved or ISP failover to cachedVideoUrl).
        slot.reset()
        if (isActive) {
            pausedByTransientAudioFocus = false
        }
        slot.boundPageIndex = pageIndex
        slot.boundItemId = item.id
        slot.boundItem = item
        slot.sourceSignature = signature
        slot.hlsFailed = hlsFailedItems.contains(item.id)
        slot.audioCandidateIndex = -1
        slot.isActive = isActive
        slot.isMuted = isMuted
        slot.userPaused = userPaused
        slot.pausedByAudioFocus = false
        slot.terminalError = false
        slot.triedAlternateRedgifsUrl = false
        slot.currentProgressiveUrl = null
        slot.onPlaybackError = onPlaybackError

        prepareInitialSource(slotIdx, item)
    }

    fun bindDirectMedia(
        pageIndex: Int,
        mediaKey: String,
        url: String,
        isActive: Boolean,
        isMuted: Boolean,
        userPaused: Boolean,
        hasAudio: Boolean = false
    ) {
        if (released) return

        val slotIdx = slotIndex(pageIndex)
        val slot = slots[slotIdx]
        val player = players[slotIdx]

        if (isActive) {
            pauseOtherSlots(slotIdx)
        }

        val cleanUrl = url.trim()
        if (cleanUrl.isBlank()) {
            if (slot.boundItemId != null || player.mediaItemCount > 0) {
                player.playWhenReady = false
                player.volume = 0f
                player.stop()
                player.clearMediaItems()
            }
            slot.reset()
            syncAudioFocus()
            return
        }

        val signature = "direct|$cleanUrl"
        if (slot.boundItemId == mediaKey && slot.sourceSignature == signature) {
            val wasActive = slot.isActive
            slot.boundPageIndex = pageIndex
            slot.directHasAudio = hasAudio
            slot.isActive = isActive
            slot.isMuted = isMuted
            slot.userPaused = userPaused
            if (!wasActive && isActive) {
                slot.pausedByAudioFocus = false
                pausedByTransientAudioFocus = false
            }

            applyPlaybackControls(slotIdx)
            if (!slot.terminalError && player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0) {
                player.prepare()
            }
            return
        }

        slot.reset()
        if (isActive) {
            pausedByTransientAudioFocus = false
        }
        slot.boundPageIndex = pageIndex
        slot.boundItemId = mediaKey
        slot.boundItem = null
        slot.directUrl = cleanUrl
        slot.directHasAudio = hasAudio
        slot.sourceSignature = signature
        slot.isActive = isActive
        slot.isMuted = isMuted
        slot.userPaused = userPaused
        slot.pausedByAudioFocus = false
        slot.terminalError = false

        prepareDirectSource(slotIdx, cleanUrl)
    }

    fun unbindPageIfMatches(pageIndex: Int, itemId: String) {
        if (released) return
        val slotIdx = slotIndex(pageIndex)
        val slot = slots[slotIdx]
        if (slot.boundPageIndex == pageIndex && slot.boundItemId == itemId) {
            val player = players[slotIdx]
            player.playWhenReady = false
            player.volume = 0f
            player.stop()
            player.clearMediaItems()
            slot.reset()
            syncAudioFocus()
        }
    }

    fun updateMute(activePageIndex: Int, activeItem: ReelItem?, isMuted: Boolean) {
        if (released) return
        val slotIdx = slotIndex(activePageIndex)
        val slot = slots[slotIdx]
        slot.isMuted = isMuted
        val matchedItem = if (activeItem != null && activeItem.id == slot.boundItemId) {
            slot.boundItem = activeItem
            activeItem
        } else {
            null
        }
        players[slotIdx].volume = computeEffectiveVolume(
            slot = slot,
            isActive = slot.isActive,
            isMuted = isMuted,
            overrideItem = matchedItem
        )
        syncAudioFocus()
    }

    fun setActivePlayWhenReady(activePageIndex: Int, play: Boolean) {
        if (released) return
        val slotIdx = slotIndex(activePageIndex)
        val slot = slots[slotIdx]
        slot.userPaused = !play
        slot.pausedByAudioFocus = false
        pausedByTransientAudioFocus = false
        if (play) {
            pauseOtherSlots(slotIdx)
            slot.isActive = true
            val player = players[slotIdx]
            player.volume = computeEffectiveVolume(slot, isActive = true, isMuted = slot.isMuted)
            if (!slot.terminalError && player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0) {
                player.prepare()
            }
            player.playWhenReady = !slot.terminalError
        } else {
            players[slotIdx].playWhenReady = false
        }
        syncAudioFocus()
    }

    fun pauseAll() {
        if (released) return
        runOnMain {
            if (released) return@runOnMain
            for (i in 0 until POOL_SIZE) {
                players[i].playWhenReady = false
                slots[i].isActive = false
                slots[i].pausedByAudioFocus = false
            }
            abandonAudioFocus()
        }
    }

    fun getCacheSizeBytes(): Long {
        return synchronized(cacheLock) {
            if (released) 0L else runCatching { simpleCache.cacheSpace }.getOrDefault(0L)
        }
    }

    suspend fun getCacheSizeBytesAsync(): Long = withContext(Dispatchers.IO) {
        getCacheSizeBytes()
    }

    suspend fun clearCache() {
        if (released) return
        val activeSnapshot: ActiveSlotSnapshot? = withContext(Dispatchers.Main.immediate) {
            if (released) return@withContext null
            var captured: ActiveSlotSnapshot? = null
            for (i in 0 until POOL_SIZE) {
                val slot = slots[i]
                if (captured == null && slot.isActive && slot.boundPageIndex >= 0 && slot.boundItemId != null) {
                    captured = ActiveSlotSnapshot(
                        slotIdx = i,
                        pageIndex = slot.boundPageIndex,
                        itemId = slot.boundItemId!!,
                        item = slot.boundItem,
                        directUrl = slot.directUrl,
                        directHasAudio = slot.directHasAudio,
                        isMuted = slot.isMuted,
                        userPaused = slot.userPaused,
                        onPlaybackError = slot.onPlaybackError
                    )
                }
                players[i].playWhenReady = false
                players[i].volume = 0f
                players[i].stop()
                players[i].clearMediaItems()
                slot.reset()
            }
            abandonAudioFocus()
            captured
        }

        withContext(Dispatchers.IO) {
            synchronized(cacheLock) {
                if (released) return@synchronized
                val keys = runCatching { simpleCache.keys.toList() }.getOrDefault(emptyList())
                for (key in keys) {
                    runCatching { simpleCache.removeResource(key) }
                }
            }
        }

        if (activeSnapshot != null) {
            withContext(Dispatchers.Main.immediate) {
                if (released) return@withContext
                // Re-prepare the previously active slot if nothing else took over during the IO wipe.
                if (!slots.any { it.isActive } && slots[activeSnapshot.slotIdx].boundItemId == null) {
                    if (activeSnapshot.item != null) {
                        bindPage(
                            pageIndex = activeSnapshot.pageIndex,
                            item = activeSnapshot.item,
                            isActive = true,
                            isMuted = activeSnapshot.isMuted,
                            userPaused = activeSnapshot.userPaused,
                            onPlaybackError = activeSnapshot.onPlaybackError ?: { _, _ -> }
                        )
                    } else if (!activeSnapshot.directUrl.isNullOrBlank()) {
                        bindDirectMedia(
                            pageIndex = activeSnapshot.pageIndex,
                            mediaKey = activeSnapshot.itemId,
                            url = activeSnapshot.directUrl,
                            isActive = true,
                            isMuted = activeSnapshot.isMuted,
                            userPaused = activeSnapshot.userPaused,
                            hasAudio = activeSnapshot.directHasAudio
                        )
                    }
                }
            }
        }

        DebugLogger.log(TAG, "Cleared Media3 disk cache")
    }

    fun release() {
        if (released) return
        released = true
        runOnMain {
            for (i in 0 until POOL_SIZE) {
                runCatching {
                    players[i].removeListener(listeners[i])
                    players[i].stop()
                    players[i].clearMediaItems()
                    players[i].release()
                }
                slots[i].reset()
            }
            abandonAudioFocus()
            synchronized(cacheLock) {
                runCatching { simpleCache.release() }
            }
            DebugLogger.log(TAG, "Released ExoPlayer pool and SimpleCache")
        }
    }

    private fun slotIndex(pageIndex: Int): Int = Math.floorMod(pageIndex, POOL_SIZE)

    private fun pauseOtherSlots(activeSlotIdx: Int) {
        for (i in 0 until POOL_SIZE) {
            if (i != activeSlotIdx) {
                slots[i].isActive = false
                slots[i].pausedByAudioFocus = false
                players[i].playWhenReady = false
                players[i].volume = 0f
            }
        }
    }

    private fun computePlayableSignature(item: ReelItem): String? {
        if (!item.isVideoLike) return null
        if (item.sourceType == SourceType.REDGIFS_IFRAME || item.sourceType == SourceType.REDGIFS_PENDING) {
            return null
        }
        val hlsUrl = item.hlsUrl?.takeIf { it.isNotBlank() }
        val progressiveUrl = resolveProgressiveVideoUrl(item)
        if (hlsUrl == null && progressiveUrl == null) return null

        return buildString {
            append(item.id).append('|')
            append(item.sourceType.name).append('|')
            append(item.isIspFallback).append('|')
            append(hlsUrl.orEmpty()).append('|')
            append(progressiveUrl.orEmpty()).append('|')
            append(item.hasAudio).append('|')
            append(item.isGif).append('|')
            append(item.audioCandidates.joinToString(","))
        }
    }

    private fun resolveProgressiveVideoUrl(item: ReelItem): String? {
        return if (item.isIspFallback || item.sourceType == SourceType.REDDIT_CACHE) {
            item.cachedVideoUrl?.takeIf { it.isNotBlank() }
                ?: item.videoUrl?.takeIf { it.isNotBlank() }
                ?: item.sdUrl?.takeIf { it.isNotBlank() }
                ?: item.hdUrl?.takeIf { it.isNotBlank() }
        } else {
            item.videoUrl?.takeIf { it.isNotBlank() }
                ?: item.hdUrl?.takeIf { it.isNotBlank() }
                ?: item.sdUrl?.takeIf { it.isNotBlank() }
                ?: item.cachedVideoUrl?.takeIf { it.isNotBlank() }
        }
    }

    private fun prepareDirectSource(slotIdx: Int, url: String) {
        val slot = slots[slotIdx]
        val player = players[slotIdx]
        slot.mode = PlaybackMode.PROGRESSIVE_DIRECT
        slot.audioCandidateIndex = -1
        slot.currentProgressiveUrl = url
        val mediaSource = progressiveMediaSourceFactory.createMediaSource(MediaItem.fromUri(url))
        player.setMediaSource(mediaSource)
        applyPlaybackControls(slotIdx)
        player.prepare()
    }

    private fun prepareInitialSource(slotIdx: Int, item: ReelItem) {
        val slot = slots[slotIdx]
        val player = players[slotIdx]
        val hlsUrl = item.hlsUrl?.takeIf { it.isNotBlank() }
        val shouldUseHls = hlsUrl != null &&
            !slot.hlsFailed &&
            !item.isIspFallback &&
            item.sourceType != SourceType.REDDIT_CACHE

        if (shouldUseHls) {
            slot.mode = PlaybackMode.HLS
            slot.audioCandidateIndex = -1
            slot.currentProgressiveUrl = null
            val mediaSource = hlsMediaSourceFactory.createMediaSource(MediaItem.fromUri(hlsUrl))
            player.setMediaSource(mediaSource)
            applyPlaybackControls(slotIdx)
            player.prepare()
            return
        }

        prepareProgressiveOrMergedSource(slotIdx, item, startAudioCandidateIndex = 0)
    }

    private fun prepareProgressiveOrMergedSource(
        slotIdx: Int,
        item: ReelItem,
        startAudioCandidateIndex: Int
    ) {
        val slot = slots[slotIdx]
        val player = players[slotIdx]
        val progressiveUrl = resolveProgressiveVideoUrl(item)
        if (progressiveUrl == null) {
            slot.terminalError = true
            syncAudioFocus()
            slot.onPlaybackError?.invoke(item, false)
            return
        }

        slot.currentProgressiveUrl = progressiveUrl

        val canMergeDashAudio = !item.isGif &&
            item.hasAudio &&
            !item.isIspFallback &&
            item.sourceType != SourceType.REDDIT_CACHE &&
            startAudioCandidateIndex >= 0 &&
            startAudioCandidateIndex < item.audioCandidates.size

        if (canMergeDashAudio) {
            val audioUrl = item.audioCandidates[startAudioCandidateIndex]
            slot.mode = PlaybackMode.MERGED_AUDIO
            slot.audioCandidateIndex = startAudioCandidateIndex
            val videoSource = progressiveMediaSourceFactory.createMediaSource(MediaItem.fromUri(progressiveUrl))
            val audioSource = progressiveMediaSourceFactory.createMediaSource(MediaItem.fromUri(audioUrl))
            val mergedSource = MergingMediaSource(/* adjustPeriodTimeOffsets = */ true, videoSource, audioSource)
            player.setMediaSource(mergedSource)
            applyPlaybackControls(slotIdx)
            player.prepare()
            return
        }

        slot.mode = if (item.mediaType == MediaType.REDGIFS ||
            item.sourceType == SourceType.REDGIFS_DIRECT ||
            item.sourceType == SourceType.REDDIT_CACHE
        ) {
            PlaybackMode.PROGRESSIVE_DIRECT
        } else {
            PlaybackMode.PROGRESSIVE_VIDEO_ONLY
        }
        slot.audioCandidateIndex = -1
        val videoSource = progressiveMediaSourceFactory.createMediaSource(MediaItem.fromUri(progressiveUrl))
        player.setMediaSource(videoSource)
        applyPlaybackControls(slotIdx)
        player.prepare()
    }

    private fun applyPlaybackControls(slotIdx: Int) {
        val slot = slots[slotIdx]
        val player = players[slotIdx]
        if (slot.isActive) {
            if (slot.userPaused) {
                slot.pausedByAudioFocus = false
                pausedByTransientAudioFocus = false
            }
            player.volume = computeEffectiveVolume(slot, isActive = true, isMuted = slot.isMuted)
            player.playWhenReady = !slot.userPaused && !slot.pausedByAudioFocus && !slot.terminalError
        } else {
            // Adjacent N-1 / N+1 pre-buffer silently without auto-starting.
            player.volume = 0f
            player.playWhenReady = false
        }
        syncAudioFocus()
    }

    private fun slotHasAudibleContent(slot: SlotState, overrideItem: ReelItem? = null): Boolean {
        val item = overrideItem ?: slot.boundItem
        if (item != null) {
            return !item.isGif && item.hasAudio
        }
        return !slot.directUrl.isNullOrBlank() && slot.directHasAudio
    }

    private fun computeEffectiveVolume(
        slot: SlotState,
        isActive: Boolean,
        isMuted: Boolean,
        overrideItem: ReelItem? = null
    ): Float {
        if (!isActive || isMuted || !hasAudioFocus || !slotHasAudibleContent(slot, overrideItem)) {
            return 0f
        }
        return if (isAudioDucked) DUCKED_VOLUME else 1f
    }

    private fun syncAudioFocus() {
        if (released) {
            abandonAudioFocus()
            return
        }
        var activeAudibleSlotIdx = -1
        for (i in 0 until POOL_SIZE) {
            val slot = slots[i]
            val player = players[i]
            if (slot.isActive &&
                !slot.terminalError &&
                player.playWhenReady &&
                !slot.isMuted &&
                slotHasAudibleContent(slot)
            ) {
                activeAudibleSlotIdx = i
                break
            }
        }

        if (activeAudibleSlotIdx >= 0) {
            val focusGranted = requestAudioFocus()
            val desiredVolume = when {
                !focusGranted -> 0f
                isAudioDucked -> DUCKED_VOLUME
                else -> 1f
            }
            if (players[activeAudibleSlotIdx].volume != desiredVolume) {
                players[activeAudibleSlotIdx].volume = desiredVolume
            }
        } else {
            val waitingForTransientFocusResume = pausedByTransientAudioFocus && slots.any { slot ->
                slot.isActive &&
                    slot.pausedByAudioFocus &&
                    !slot.userPaused &&
                    !slot.terminalError &&
                    !slot.isMuted &&
                    slotHasAudibleContent(slot)
            }
            if (!waitingForTransientFocusResume) {
                abandonAudioFocus()
            }
        }
    }

    private fun requestAudioFocus(): Boolean {
        if (hasAudioFocus) return true
        val manager = audioManager ?: return false
        val result = runCatching { manager.requestAudioFocus(audioFocusRequest) }
            .getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            hasAudioFocus = true
            isAudioDucked = false
            return true
        }
        return false
    }

    private fun abandonAudioFocus() {
        val shouldAbandon = hasAudioFocus || pausedByTransientAudioFocus
        hasAudioFocus = false
        isAudioDucked = false
        pausedByTransientAudioFocus = false
        if (!shouldAbandon) return
        val manager = audioManager ?: return
        runCatching { manager.abandonAudioFocusRequest(audioFocusRequest) }
    }

    private fun handleSlotPlaybackError(slotIdx: Int, error: PlaybackException) {
        if (released) return
        val slot = slots[slotIdx]
        val item = slot.boundItem
        if (item == null) {
            if (slot.boundItemId != null && slot.mode == PlaybackMode.PROGRESSIVE_DIRECT) {
                DebugLogger.error(
                    TAG,
                    "Direct media playback error (${error.errorCodeName}) for ${slot.boundItemId}",
                    error
                )
                slot.terminalError = true
                syncAudioFocus()
            }
            return
        }

        when (slot.mode) {
            PlaybackMode.HLS -> {
                rememberHlsFailed(item.id)
                slot.hlsFailed = true
                DebugLogger.error(
                    TAG,
                    "HLS error (${error.errorCodeName}) for ${item.id}; falling back to progressive",
                    error
                )
                if (resolveProgressiveVideoUrl(item) != null) {
                    prepareProgressiveOrMergedSource(slotIdx, item, startAudioCandidateIndex = 0)
                } else {
                    slot.terminalError = true
                    syncAudioFocus()
                    slot.onPlaybackError?.invoke(item, false)
                }
            }

            PlaybackMode.MERGED_AUDIO -> {
                val failedIdx = slot.audioCandidateIndex
                val nextIdx = failedIdx + 1
                DebugLogger.log(
                    TAG,
                    "DASH audio candidate #$failedIdx failed (${error.errorCodeName}) for ${item.id}"
                )
                if (nextIdx < item.audioCandidates.size) {
                    prepareProgressiveOrMergedSource(slotIdx, item, startAudioCandidateIndex = nextIdx)
                } else {
                    DebugLogger.log(
                        TAG,
                        "All DASH audio candidates failed for ${item.id}; falling back to video-only"
                    )
                    prepareProgressiveOrMergedSource(slotIdx, item, startAudioCandidateIndex = -1)
                }
            }

            PlaybackMode.PROGRESSIVE_DIRECT -> {
                val isRedgifsDirect = (item.mediaType == MediaType.REDGIFS || item.sourceType == SourceType.REDGIFS_DIRECT) &&
                    !item.isIspFallback &&
                    item.sourceType != SourceType.REDDIT_CACHE
                if (isRedgifsDirect && !slot.triedAlternateRedgifsUrl) {
                    val currentUrl = slot.currentProgressiveUrl ?: resolveProgressiveVideoUrl(item)
                    val hdCandidate = item.hdUrl?.takeIf { it.isNotBlank() && it != currentUrl }
                    val sdCandidate = item.sdUrl?.takeIf { it.isNotBlank() && it != currentUrl }
                    val alternateUrl = when (currentUrl) {
                        item.sdUrl -> hdCandidate
                        item.hdUrl -> sdCandidate
                        else -> hdCandidate ?: sdCandidate
                    }
                    if (alternateUrl != null) {
                        slot.triedAlternateRedgifsUrl = true
                        slot.currentProgressiveUrl = alternateUrl
                        slot.audioCandidateIndex = -1
                        DebugLogger.log(
                            TAG,
                            "Primary Redgifs URL failed (${error.errorCodeName}) for ${item.id}; retrying alternate URL"
                        )
                        val altSource = progressiveMediaSourceFactory.createMediaSource(MediaItem.fromUri(alternateUrl))
                        players[slotIdx].setMediaSource(altSource)
                        applyPlaybackControls(slotIdx)
                        players[slotIdx].prepare()
                        return
                    }
                }

                val shouldIspFailover =
                    isRedgifsDirect && !item.cachedVideoUrl.isNullOrBlank()
                DebugLogger.error(
                    TAG,
                    "Playback error (${error.errorCodeName}) for ${item.id} (ispFailover=$shouldIspFailover)",
                    error
                )
                slot.terminalError = true
                syncAudioFocus()
                slot.onPlaybackError?.invoke(item, shouldIspFailover)
            }

            PlaybackMode.PROGRESSIVE_VIDEO_ONLY -> {
                val shouldIspFailover =
                    (item.mediaType == MediaType.REDGIFS || item.sourceType == SourceType.REDGIFS_DIRECT) &&
                        !item.cachedVideoUrl.isNullOrBlank() &&
                        !item.isIspFallback
                DebugLogger.error(
                    TAG,
                    "Playback error (${error.errorCodeName}) for ${item.id} (ispFailover=$shouldIspFailover)",
                    error
                )
                slot.terminalError = true
                syncAudioFocus()
                slot.onPlaybackError?.invoke(item, shouldIspFailover)
            }

            PlaybackMode.NONE -> Unit
        }
    }

    private fun rememberHlsFailed(itemId: String) {
        if (hlsFailedItems.size >= MAX_HLS_FAILURE_HISTORY) {
            hlsFailedItems.iterator().let { iterator ->
                if (iterator.hasNext()) {
                    iterator.next()
                    iterator.remove()
                }
            }
        }
        hlsFailedItems.add(itemId)
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    companion object {
        private const val TAG = "PlayerPool"
        private const val POOL_SIZE = 4
        private const val CACHE_DIR_NAME = "media3_cache"
        private const val MAX_CACHE_BYTES = 200L * 1024L * 1024L
        private const val MIN_BUFFER_MS = 2_500
        private const val MAX_BUFFER_MS = 10_000
        private const val BUFFER_FOR_PLAYBACK_MS = 500
        private const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 1_000
        private const val MAX_HLS_FAILURE_HISTORY = 500
        private const val DUCKED_VOLUME = 0.25f
    }
}

