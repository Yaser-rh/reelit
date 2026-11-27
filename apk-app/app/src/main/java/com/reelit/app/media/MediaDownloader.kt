package com.reelit.app.media

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.reelit.app.auth.SessionManager
import com.reelit.app.data.DebugLogger
import com.reelit.app.data.MediaType
import com.reelit.app.data.ReelItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.coroutines.coroutineContext

data class DownloadResult(
    val success: Boolean,
    val message: String
)

class MediaDownloader(
    private val context: Context,
    private val okHttpClientProvider: () -> OkHttpClient
) {
    private val appContext: Context = context.applicationContext

    fun hasStoragePermission(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return true
        }
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
    }

    suspend fun downloadReel(
        item: ReelItem,
        activeGallerySlideIndex: Int = 0,
        onProgress: (String) -> Unit = {}
    ): DownloadResult = withContext(Dispatchers.IO) {
        try {
            if (!hasStoragePermission()) {
                return@withContext DownloadResult(false, STORAGE_PERMISSION_ERROR)
            }

            // Gallery post: download the currently active slide (MP4 or full-res image).
            if (item.mediaType == MediaType.GALLERY) {
                val slides = item.gallerySlides
                if (slides.isEmpty()) {
                    return@withContext DownloadResult(false, "Gallery has no downloadable slides")
                }
                val slideIndex = activeGallerySlideIndex.coerceIn(0, slides.lastIndex)
                val slide = slides[slideIndex]
                val slideSuffix = if (slides.size > 1) "_${slideIndex + 1}" else ""
                val baseName = sanitizeFileName(item.title, item.id, slideSuffix)
                val slideImageUrls = listOfNotNull(slide.downloadUrl, slide.url)
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .distinct()

                return@withContext if (!slide.mp4Url.isNullOrBlank()) {
                    downloadDirectVideo(
                        candidateUrls = listOf(slide.mp4Url),
                        baseName = baseName,
                        onProgress = onProgress
                    )
                } else if (slideImageUrls.isNotEmpty()) {
                    downloadImage(
                        candidateUrls = slideImageUrls,
                        baseName = baseName,
                        onProgress = onProgress
                    )
                } else {
                    DownloadResult(false, "Slide ${slideIndex + 1} has no downloadable media")
                }
            }

            // Direct image post (prefer original full-res URL over 1080px preview).
            if (item.mediaType == MediaType.IMAGE) {
                val imageUrls = listOfNotNull(item.originalImageUrl, item.imageUrl, item.url)
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .distinct()
                if (imageUrls.isEmpty()) {
                    return@withContext DownloadResult(false, "No image URL available")
                }
                val baseName = sanitizeFileName(item.title, item.id)
                return@withContext downloadImage(
                    candidateUrls = imageUrls,
                    baseName = baseName,
                    onProgress = onProgress
                )
            }

            // Case 1: v.redd.it video with separate DASH audio track -> download & mux with MediaMuxer.
            if (item.isVideoLike &&
                !item.videoUrl.isNullOrBlank() &&
                item.audioCandidates.isNotEmpty() &&
                item.hasAudio &&
                !item.isGif
            ) {
                val baseName = sanitizeFileName(item.title, item.id)
                return@withContext downloadAndMuxRedditVideo(
                    videoUrl = item.videoUrl,
                    fallbackVideoUrl = item.cachedVideoUrl,
                    audioCandidates = item.audioCandidates,
                    baseName = baseName,
                    onProgress = onProgress
                )
            }

            // Case 2: Other video (Redgifs HD preferred, Imgur MP4, silent v.redd.it, Reddit cache).
            if (item.isVideoLike) {
                val candidateUrls = if (item.isIspFallback) {
                    listOfNotNull(item.cachedVideoUrl, item.hdUrl, item.videoUrl, item.sdUrl)
                } else {
                    listOfNotNull(item.hdUrl, item.videoUrl, item.sdUrl, item.cachedVideoUrl)
                }.map { it.trim() }.filter { it.isNotBlank() }.distinct()

                if (candidateUrls.isEmpty()) {
                    return@withContext DownloadResult(false, "No downloadable video URL available")
                }
                val baseName = sanitizeFileName(item.title, item.id)
                return@withContext downloadDirectVideo(
                    candidateUrls = candidateUrls,
                    baseName = baseName,
                    onProgress = onProgress
                )
            }

            DownloadResult(false, "Nothing to download for this post")
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            DebugLogger.error(TAG, "Download failed for ${item.id}", e)
            DownloadResult(false, e.message ?: "Download failed")
        }
    }

    private suspend fun downloadAndMuxRedditVideo(
        videoUrl: String,
        fallbackVideoUrl: String?,
        audioCandidates: List<String>,
        baseName: String,
        onProgress: (String) -> Unit
    ): DownloadResult {
        var videoTemp: File? = null
        var audioTemp: File? = null
        var muxedTemp: File? = null

        try {
            videoTemp = File.createTempFile("reelit_vid_", ".mp4", appContext.cacheDir)
            onProgress("Downloading video...")

            val videoDownloaded = downloadUrlToFile(videoUrl, videoTemp) ||
                (!fallbackVideoUrl.isNullOrBlank() && fallbackVideoUrl != videoUrl && downloadUrlToFile(fallbackVideoUrl, videoTemp))

            if (!videoDownloaded || videoTemp.length() <= 0L) {
                return DownloadResult(false, "Failed to download video stream")
            }

            onProgress("Downloading audio...")
            audioTemp = File.createTempFile("reelit_aud_", ".mp4", appContext.cacheDir)
            val audioDownloaded = downloadFirstWorkingAudio(audioCandidates, audioTemp)

            var finalFile: File = videoTemp
            var muxedWithAudio = false

            if (audioDownloaded && audioTemp.length() > 0L) {
                onProgress("Muxing audio and video...")
                muxedTemp = File.createTempFile("reelit_mux_", ".mp4", appContext.cacheDir)
                try {
                    muxVideoAndAudio(videoTemp, audioTemp, muxedTemp)
                    if (muxedTemp.exists() && muxedTemp.length() > 0L) {
                        finalFile = muxedTemp
                        muxedWithAudio = true
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    DebugLogger.error(TAG, "Muxing failed; falling back to video-only MP4", e)
                }
            } else {
                DebugLogger.log(TAG, "No working DASH audio candidate found; saving video-only MP4")
            }

            onProgress("Saving to Movies/Reelit...")
            val displayName = "$baseName.mp4"
            FileInputStream(finalFile).use { input ->
                saveVideoStream(input, displayName)
            }

            val message = if (muxedWithAudio) {
                "Saved to Movies/Reelit/$displayName"
            } else {
                "Saved video (no audio) to Movies/Reelit/$displayName"
            }
            DebugLogger.log(TAG, message)
            return DownloadResult(true, message)
        } finally {
            videoTemp?.let { runCatching { it.delete() } }
            audioTemp?.let { runCatching { it.delete() } }
            muxedTemp?.let { runCatching { it.delete() } }
        }
    }

    private suspend fun downloadDirectVideo(
        candidateUrls: List<String>,
        baseName: String,
        onProgress: (String) -> Unit
    ): DownloadResult {
        val displayName = "$baseName.mp4"
        var lastError: String? = null

        for (url in candidateUrls) {
            coroutineContext.ensureActive()
            onProgress("Downloading video...")
            try {
                val request = buildRequest(url)
                okHttpClientProvider().newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        lastError = "HTTP ${response.code}"
                        return@use
                    }
                    val body = response.body
                    if (body == null) {
                        lastError = "Empty response body"
                        return@use
                    }
                    val contentType = response.header("Content-Type").orEmpty().lowercase(Locale.US)
                    if (contentType.startsWith("text/") || contentType.contains("html") || contentType.contains("xml")) {
                        lastError = "Unexpected content type: $contentType"
                        return@use
                    }

                    onProgress("Saving to Movies/Reelit...")
                    body.byteStream().use { input ->
                        saveVideoStream(input, displayName)
                    }
                    val message = "Saved to Movies/Reelit/$displayName"
                    DebugLogger.log(TAG, message)
                    return DownloadResult(true, message)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                lastError = e.message ?: e.javaClass.simpleName
                DebugLogger.error(TAG, "Direct video download failed for $url", e)
            }
        }

        return DownloadResult(false, "Video download failed (${lastError ?: "network error"})")
    }

    private suspend fun downloadImage(
        candidateUrls: List<String>,
        baseName: String,
        onProgress: (String) -> Unit
    ): DownloadResult {
        var lastError: String? = null

        for (imageUrl in candidateUrls) {
            coroutineContext.ensureActive()
            onProgress("Downloading image...")
            try {
                val request = buildRequest(imageUrl)
                okHttpClientProvider().newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        lastError = "HTTP ${response.code}"
                        return@use
                    }
                    val body = response.body
                    if (body == null) {
                        lastError = "Empty image response"
                        return@use
                    }
                    val contentTypeHeader = response.header("Content-Type")
                    val contentType = contentTypeHeader.orEmpty().lowercase(Locale.US)
                    if (contentType.startsWith("text/") || contentType.contains("html") || contentType.contains("xml")) {
                        lastError = "Unexpected content type: $contentType"
                        return@use
                    }

                    val (mimeType, extension) = resolveImageType(imageUrl, contentTypeHeader)
                    val displayName = "$baseName.$extension"

                    onProgress("Saving to Pictures/Reelit...")
                    body.byteStream().use { input ->
                        saveImageStream(input, displayName, mimeType)
                    }
                    val message = "Saved to Pictures/Reelit/$displayName"
                    DebugLogger.log(TAG, message)
                    return DownloadResult(true, message)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                lastError = e.message ?: e.javaClass.simpleName
                DebugLogger.error(TAG, "Image download failed for $imageUrl", e)
            }
        }

        return DownloadResult(false, "Image download failed (${lastError ?: "network error"})")
    }

    private suspend fun downloadFirstWorkingAudio(
        audioCandidates: List<String>,
        destination: File
    ): Boolean {
        for (candidate in audioCandidates) {
            coroutineContext.ensureActive()
            if (candidate.isBlank()) continue
            if (downloadUrlToFile(candidate, destination) && destination.length() > 0L) {
                return true
            }
        }
        return false
    }

    private suspend fun downloadUrlToFile(url: String, destination: File): Boolean {
        return try {
            val request = buildRequest(url)
            okHttpClientProvider().newCall(request).execute().use { response ->
                if (!response.isSuccessful) return false
                val contentType = response.header("Content-Type").orEmpty().lowercase(Locale.US)
                if (contentType.startsWith("text/") || contentType.contains("html") || contentType.contains("xml")) {
                    return false
                }
                val body = response.body ?: return false
                body.byteStream().use { input ->
                    FileOutputStream(destination).use { output ->
                        copyStreamWithCancellation(input, output)
                    }
                }
                destination.length() > 0L
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            DebugLogger.error(TAG, "Temp download failed for $url", e)
            false
        }
    }

    private suspend fun muxVideoAndAudio(
        videoFile: File,
        audioFile: File,
        outputFile: File
    ) {
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            val videoTrackIndex = findTrackIndex(videoExtractor, "video/")
                ?: throw IllegalStateException("No video track found")
            videoExtractor.selectTrack(videoTrackIndex)
            val videoFormat = videoExtractor.getTrackFormat(videoTrackIndex)

            audioExtractor.setDataSource(audioFile.absolutePath)
            val audioTrackIndex = findTrackIndex(audioExtractor, "audio/")
                ?: throw IllegalStateException("No audio track found")
            audioExtractor.selectTrack(audioTrackIndex)
            val audioFormat = audioExtractor.getTrackFormat(audioTrackIndex)

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            if (videoFormat.containsKey(MediaFormat.KEY_ROTATION)) {
                muxer.setOrientationHint(videoFormat.getInteger(MediaFormat.KEY_ROTATION))
            }

            val muxVideoTrack = muxer.addTrack(videoFormat)
            val muxAudioTrack = muxer.addTrack(audioFormat)
            muxer.start()
            muxerStarted = true

            val bufferCapacity = maxOf(
                MUX_BUFFER_SIZE_BYTES,
                getMaxInputSize(videoFormat),
                getMaxInputSize(audioFormat)
            )
            val sampleBuffer = ByteBuffer.allocate(bufferCapacity)
            val bufferInfo = MediaCodec.BufferInfo()

            val videoSamples = copyExtractorTrack(
                extractor = videoExtractor,
                muxer = muxer,
                muxTrackIndex = muxVideoTrack,
                buffer = sampleBuffer,
                bufferInfo = bufferInfo,
                enforceMonotonicPts = false
            )
            if (videoSamples == 0) {
                throw IllegalStateException("Video track contained zero samples")
            }
            copyExtractorTrack(
                extractor = audioExtractor,
                muxer = muxer,
                muxTrackIndex = muxAudioTrack,
                buffer = sampleBuffer,
                bufferInfo = bufferInfo,
                enforceMonotonicPts = true
            )

            // Finalize MP4 container inside try so any muxer.stop() failure triggers video-only fallback.
            muxer.stop()
            muxerStarted = false
        } finally {
            if (muxer != null) {
                if (muxerStarted) {
                    runCatching { muxer.stop() }
                }
                runCatching { muxer.release() }
            }
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor.release() }
        }
    }

    private fun findTrackIndex(extractor: MediaExtractor, mimePrefix: String): Int? {
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith(mimePrefix)) {
                return i
            }
        }
        return null
    }

    private fun getMaxInputSize(format: MediaFormat): Int {
        return if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
            format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).coerceAtLeast(0)
        } else {
            0
        }
    }

    private suspend fun copyExtractorTrack(
        extractor: MediaExtractor,
        muxer: MediaMuxer,
        muxTrackIndex: Int,
        buffer: ByteBuffer,
        bufferInfo: MediaCodec.BufferInfo,
        enforceMonotonicPts: Boolean
    ): Int {
        var sampleCount = 0
        var lastPtsUs = -1L
        while (true) {
            coroutineContext.ensureActive()
            buffer.clear()
            val sampleSize = extractor.readSampleData(buffer, 0)
            if (sampleSize < 0) {
                break
            }
            val sampleTimeUs = extractor.sampleTime
            val pts = sampleTimeUs.coerceAtLeast(0L)
            val safePts = if (enforceMonotonicPts) {
                val clamped = if (lastPtsUs >= 0L && pts < lastPtsUs) lastPtsUs else pts
                lastPtsUs = clamped
                clamped
            } else {
                pts
            }

            bufferInfo.offset = 0
            bufferInfo.size = sampleSize
            bufferInfo.presentationTimeUs = safePts
            bufferInfo.flags = mapExtractorFlagsToCodecFlags(extractor.sampleFlags)

            muxer.writeSampleData(muxTrackIndex, buffer, bufferInfo)
            sampleCount++
            if (!extractor.advance()) {
                break
            }
        }
        return sampleCount
    }

    private fun mapExtractorFlagsToCodecFlags(extractorFlags: Int): Int {
        var codecFlags = 0
        if ((extractorFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        if ((extractorFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
            codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
        }
        return codecFlags
    }

    private suspend fun saveVideoStream(input: InputStream, displayName: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Video.Media.MIME_TYPE, MIME_VIDEO_MP4)
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/$APP_SUBDIR")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            writeToMediaStore(
                collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                values = values,
                pendingColumn = MediaStore.Video.Media.IS_PENDING,
                input = input
            )
        } else {
            saveToLegacyPublicDir(
                directoryType = Environment.DIRECTORY_MOVIES,
                displayName = displayName,
                mimeType = MIME_VIDEO_MP4,
                input = input
            )
        }
    }

    private suspend fun saveImageStream(input: InputStream, displayName: String, mimeType: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$APP_SUBDIR")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            writeToMediaStore(
                collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                values = values,
                pendingColumn = MediaStore.Images.Media.IS_PENDING,
                input = input
            )
        } else {
            saveToLegacyPublicDir(
                directoryType = Environment.DIRECTORY_PICTURES,
                displayName = displayName,
                mimeType = mimeType,
                input = input
            )
        }
    }

    private suspend fun writeToMediaStore(
        collection: Uri,
        values: ContentValues,
        pendingColumn: String,
        input: InputStream
    ) {
        val resolver = appContext.contentResolver
        val itemUri = resolver.insert(collection, values)
            ?: throw IOException("Unable to create MediaStore entry")

        try {
            val outputStream = resolver.openOutputStream(itemUri)
                ?: throw IOException("Unable to open MediaStore output stream")
            outputStream.use { output ->
                copyStreamWithCancellation(input, output)
            }
            val finishedValues = ContentValues().apply {
                put(pendingColumn, 0)
            }
            resolver.update(itemUri, finishedValues, null, null)
        } catch (e: Exception) {
            runCatching { resolver.delete(itemUri, null, null) }
            throw e
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun saveToLegacyPublicDir(
        directoryType: String,
        displayName: String,
        mimeType: String,
        input: InputStream
    ) {
        if (!hasStoragePermission()) {
            throw IOException(STORAGE_PERMISSION_ERROR)
        }
        val rootDir = Environment.getExternalStoragePublicDirectory(directoryType)
        val targetDir = File(rootDir, APP_SUBDIR)
        if (!targetDir.exists() && !targetDir.mkdirs()) {
            throw IOException("Unable to create directory ${targetDir.absolutePath}")
        }

        val destFile = resolveUniqueFile(targetDir, displayName)
        try {
            FileOutputStream(destFile).use { output ->
                copyStreamWithCancellation(input, output)
            }
        } catch (e: Exception) {
            runCatching { destFile.delete() }
            throw e
        }

        MediaScannerConnection.scanFile(
            appContext,
            arrayOf(destFile.absolutePath),
            arrayOf(mimeType),
            null
        )
    }

    private fun resolveUniqueFile(directory: File, displayName: String): File {
        var candidate = File(directory, displayName)
        if (!candidate.exists()) return candidate

        val dotIndex = displayName.lastIndexOf('.')
        val namePart = if (dotIndex > 0) displayName.substring(0, dotIndex) else displayName
        val extPart = if (dotIndex > 0) displayName.substring(dotIndex) else ""

        var counter = 1
        while (candidate.exists()) {
            candidate = File(directory, "$namePart ($counter)$extPart")
            counter++
        }
        return candidate
    }

    private suspend fun copyStreamWithCancellation(
        input: InputStream,
        output: java.io.OutputStream
    ) {
        val buffer = ByteArray(IO_BUFFER_SIZE_BYTES)
        while (true) {
            coroutineContext.ensureActive()
            val read = input.read(buffer)
            if (read < 0) break
            if (read > 0) {
                output.write(buffer, 0, read)
            }
        }
        output.flush()
    }

    private fun buildRequest(url: String): Request {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", SessionManager.MOBILE_CHROME_USER_AGENT)
        if (url.contains("redgifs.com", ignoreCase = true)) {
            builder.header("Referer", "https://www.redgifs.com/")
        }
        return builder.build()
    }

    private fun resolveImageType(url: String, contentTypeHeader: String?): Pair<String, String> {
        val normalizedHeader = contentTypeHeader
            ?.substringBefore(';')
            ?.trim()
            ?.lowercase(Locale.US)

        when (normalizedHeader) {
            "image/jpeg", "image/jpg" -> return "image/jpeg" to "jpg"
            "image/png" -> return "image/png" to "png"
            "image/webp" -> return "image/webp" to "webp"
            "image/gif" -> return "image/gif" to "gif"
        }

        val cleanPath = url.substringBefore('?').substringBefore('#').lowercase(Locale.US)
        return when {
            cleanPath.endsWith(".png") -> "image/png" to "png"
            cleanPath.endsWith(".webp") -> "image/webp" to "webp"
            cleanPath.endsWith(".gif") -> "image/gif" to "gif"
            cleanPath.endsWith(".jpeg") || cleanPath.endsWith(".jpg") -> "image/jpeg" to "jpg"
            else -> "image/jpeg" to "jpg"
        }
    }

    private fun sanitizeFileName(title: String, fallbackId: String, suffix: String = ""): String {
        val replaced = title
            .replace(INVALID_FILENAME_CHARS, "_")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('.', '_', ' ')

        val base = if (replaced.isBlank()) "reelit_$fallbackId" else replaced
        val maxBaseLength = (MAX_FILENAME_LENGTH - suffix.length).coerceAtLeast(16)
        val trimmed = if (base.length > maxBaseLength) {
            base.take(maxBaseLength).trimEnd('.', '_', ' ')
        } else {
            base
        }
        val finalBase = if (trimmed.isBlank()) "reelit_$fallbackId" else trimmed
        return "$finalBase$suffix"
    }

    companion object {
        private const val TAG = "MediaDownloader"
        private const val APP_SUBDIR = "Reelit"
        private const val MIME_VIDEO_MP4 = "video/mp4"
        private const val STORAGE_PERMISSION_ERROR =
            "Storage permission is required to save media on Android 8-9"
        private const val MAX_FILENAME_LENGTH = 80
        private const val MUX_BUFFER_SIZE_BYTES = 2 * 1024 * 1024 // 2 MB
        private const val IO_BUFFER_SIZE_BYTES = 32 * 1024
        private val INVALID_FILENAME_CHARS = Regex("[/\\\\?%*:|\"<>\\p{Cntrl}]")
    }
}
