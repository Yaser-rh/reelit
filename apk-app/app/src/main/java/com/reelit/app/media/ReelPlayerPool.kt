package com.reelit.app.media

import android.content.Context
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
import com.reelit.app.data.DebugLogger
import com.reelit.app.data.MediaType
import com.reelit.app.data.ReelItem
import com.reelit.app.data.SourceType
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
        var boundItemId: String? = null,
        var boundItem: ReelItem? = null,
        var sourceSignature: String? = null,
        var mode: PlaybackMode = PlaybackMode.NONE,
        var hlsFailed: Boolean = false,
        var audioCandidateIndex: Int = -1,
        var isActive: Boolean = false,
        var isMuted: Boolean = true,
        var userPaused: Boolean = false,
        var terminalError: Boolean = false,
        var onPlaybackError: ((ReelItem, Boolean) -> Unit)? = null
    ) {
        fun reset() {
            boundItemId = null
            boundItem = null
            sourceSignature = null
            mode = PlaybackMode.NONE
            hlsFailed = false
            audioCandidateIndex = -1
            isActive = false
            terminalError = false
            onPlaybackError = null
        }
    }

    private val appContext: Context = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cacheLock = Any()

    @Volatile
    private var released: Boolean = false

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
            .setDefaultRequestProperties(mapOf("User-Agent" to DEFAULT_USER_AGENT))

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
                .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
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

        // Pause the other 2 slots cleanly whenever a page becomes active (even if the active page is an image/text).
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
            return
        }

        // Fast path: same item & playable URL signature already bound to this slot -> only update volume/playWhenReady.
        if (slot.boundItemId == item.id && slot.sourceSignature == signature) {
            slot.boundItem = item
            slot.isActive = isActive
            slot.isMuted = isMuted
            slot.userPaused = userPaused
            slot.onPlaybackError = onPlaybackError

            applyPlaybackControls(slotIdx)
            if (!slot.terminalError && player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0) {
                player.prepare()
            }
            return
        }

        // Bind new item or updated playable source (e.g. Redgifs resolved or ISP failover to cachedVideoUrl).
        slot.boundItemId = item.id
        slot.boundItem = item
        slot.sourceSignature = signature
        slot.hlsFailed = hlsFailedItems.contains(item.id)
        slot.audioCandidateIndex = -1
        slot.isActive = isActive
        slot.isMuted = isMuted
        slot.userPaused = userPaused
        slot.terminalError = false
        slot.onPlaybackError = onPlaybackError

        prepareInitialSource(slotIdx, item)
    }

    fun updateMute(activePageIndex: Int, activeItem: ReelItem?, isMuted: Boolean) {
        if (released) return
        val slotIdx = slotIndex(activePageIndex)
        val slot = slots[slotIdx]
        slot.isMuted = isMuted
        val item = activeItem ?: slot.boundItem
        players[slotIdx].volume = computeEffectiveVolume(item, isActive = true, isMuted = isMuted)
    }

    fun setActivePlayWhenReady(activePageIndex: Int, play: Boolean) {
        if (released) return
        val slotIdx = slotIndex(activePageIndex)
        val slot = slots[slotIdx]
        slot.userPaused = !play
        if (play) {
            pauseOtherSlots(slotIdx)
            slot.isActive = true
            val player = players[slotIdx]
            player.volume = computeEffectiveVolume(slot.boundItem, isActive = true, isMuted = slot.isMuted)
            if (!slot.terminalError && player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0) {
                player.prepare()
            }
            player.playWhenReady = true
        } else {
            players[slotIdx].playWhenReady = false
        }
    }

    fun pauseAll() {
        if (released) return
        runOnMain {
            if (released) return@runOnMain
            for (i in 0 until POOL_SIZE) {
                players[i].playWhenReady = false
                slots[i].isActive = false
            }
        }
    }

    fun getCacheSizeBytes(): Long {
        return synchronized(cacheLock) {
            if (released) 0L else runCatching { simpleCache.cacheSpace }.getOrDefault(0L)
        }
    }

    fun clearCache() {
        if (released) return
        runOnMain {
            if (released) return@runOnMain
            for (i in 0 until POOL_SIZE) {
                players[i].playWhenReady = false
                players[i].volume = 0f
                players[i].stop()
                players[i].clearMediaItems()
                slots[i].reset()
            }
        }
        synchronized(cacheLock) {
            if (released) return
            val keys = runCatching { simpleCache.keys.toList() }.getOrDefault(emptyList())
            for (key in keys) {
                runCatching { simpleCache.removeResource(key) }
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
        }
        synchronized(cacheLock) {
            runCatching { simpleCache.release() }
        }
        DebugLogger.log(TAG, "Released ExoPlayer pool and SimpleCache")
    }

    private fun slotIndex(pageIndex: Int): Int = Math.floorMod(pageIndex, POOL_SIZE)

    private fun pauseOtherSlots(activeSlotIdx: Int) {
        for (i in 0 until POOL_SIZE) {
            if (i != activeSlotIdx) {
                slots[i].isActive = false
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
            slot.onPlaybackError?.invoke(item, false)
            return
        }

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
            player.volume = computeEffectiveVolume(slot.boundItem, isActive = true, isMuted = slot.isMuted)
            player.playWhenReady = !slot.userPaused
        } else {
            // Adjacent N-1 / N+1 pre-buffer silently without auto-starting.
            player.volume = 0f
            player.playWhenReady = false
        }
    }

    private fun computeEffectiveVolume(item: ReelItem?, isActive: Boolean, isMuted: Boolean): Float {
        if (!isActive || item == null || isMuted || item.isGif || !item.hasAudio) {
            return 0f
        }
        return 1f
    }

    private fun handleSlotPlaybackError(slotIdx: Int, error: PlaybackException) {
        if (released) return
        val slot = slots[slotIdx]
        val item = slot.boundItem ?: return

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

            PlaybackMode.PROGRESSIVE_VIDEO_ONLY,
            PlaybackMode.PROGRESSIVE_DIRECT -> {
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
        private const val POOL_SIZE = 3
        private const val CACHE_DIR_NAME = "media3_cache"
        private const val MAX_CACHE_BYTES = 200L * 1024L * 1024L
        private const val MIN_BUFFER_MS = 2_500
        private const val MAX_BUFFER_MS = 10_000
        private const val BUFFER_FOR_PLAYBACK_MS = 500
        private const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 1_000
        private const val MAX_HLS_FAILURE_HISTORY = 500
        private const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }
}
