package com.reelit.app.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale

object RedditClassifier {

    private val REDGIFS_WATCH_IFR_REGEX = Regex("(?:watch|ifr)/([a-zA-Z0-9_\\-]+)", RegexOption.IGNORE_CASE)
    private val REDGIFS_URL_REGEX = Regex("redgifs\\.com/(?:[a-zA-Z]+/)?([a-zA-Z0-9_\\-]+)", RegexOption.IGNORE_CASE)
    private val NON_ID_CHARS_REGEX = Regex("[^a-zA-Z0-9_\\-]")
    private val IMGUR_GIFV_REGEX = Regex("\\.gifv$", RegexOption.IGNORE_CASE)
    private val IMAGE_EXT_REGEX = Regex("\\.(jpe?g|png|webp|gif)(\\?.*)?$", RegexOption.IGNORE_CASE)
    private val GIF_EXT_REGEX = Regex("\\.gif($|\\?)", RegexOption.IGNORE_CASE)

    fun cleanUrl(url: String): String = url.replace("&amp;", "&")

    fun extractRedgifsId(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null

        REDGIFS_WATCH_IFR_REGEX.find(trimmed)?.groupValues?.getOrNull(1)
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }

        REDGIFS_URL_REGEX.find(trimmed)?.groupValues?.getOrNull(1)
            ?.takeIf {
                it.isNotBlank() &&
                    !it.equals("watch", ignoreCase = true) &&
                    !it.equals("ifr", ignoreCase = true)
            }
            ?.let { return it }

        if (!trimmed.contains("://") && !trimmed.contains('/') && !trimmed.contains('.')) {
            val bare = trimmed.replace(NON_ID_CHARS_REGEX, "")
            return bare.takeIf { it.isNotEmpty() }
        }
        return null
    }

    fun pickOptimalImageUrl(imageObj: JsonObject?, targetWidthPx: Int = 1080): String? {
        if (imageObj == null) return null
        val resolutions = imageObj.arr("resolutions")
        if (resolutions != null && resolutions.isNotEmpty()) {
            var best: JsonObject? = resolutions.lastOrNull()?.asObjectOrNull()
            for (entry in resolutions) {
                val res = entry.asObjectOrNull() ?: continue
                if (res.int("width") >= targetWidthPx) {
                    best = res
                    break
                }
            }
            val bestUrl = best?.str("url")
            if (!bestUrl.isNullOrBlank()) {
                return cleanUrl(bestUrl)
            }
        }
        val sourceUrl = imageObj.obj("source")?.str("url")
        if (!sourceUrl.isNullOrBlank()) {
            return cleanUrl(sourceUrl)
        }
        return null
    }

    fun classifyPost(rawChild: JsonObject, targetWidthPx: Int = 1080): ReelItem? {
        val post = rawChild.obj("data") ?: rawChild
        val id = post.str("id")
        if (id.isBlank()) return null

        // 1. Unwrap crosspost_parent_list[0] while keeping outer post metadata
        val effectivePost = post.arr("crosspost_parent_list")
            ?.firstOrNull()
            ?.asObjectOrNull()
            ?: post

        val name = post.str("name").ifBlank { "t3_$id" }
        val title = post.str("title")
        val subreddit = post.str("subreddit")
        val subredditPrefixed = post.str("subreddit_name_prefixed")
            .ifBlank { if (subreddit.isNotBlank()) "r/$subreddit" else "" }
        val author = post.str("author").ifBlank { "[deleted]" }
        val score = post.int("score")
        val numComments = post.int("num_comments")
        val rawPermalink = post.str("permalink")
        val permalink = when {
            rawPermalink.startsWith("http://", ignoreCase = true) ||
                rawPermalink.startsWith("https://", ignoreCase = true) -> rawPermalink
            rawPermalink.startsWith("/") -> "https://www.reddit.com$rawPermalink"
            rawPermalink.isNotBlank() -> "https://www.reddit.com/$rawPermalink"
            else -> "https://www.reddit.com/comments/$id"
        }
        val createdUtc = post.long("created_utc")
        val over18 = post.bool("over_18")
        val saved = post.bool("saved")
        val userIsSubscriber = post.bool("user_is_subscriber")

        val originalPostUrl = post.str("url")
        val effectiveOriginalUrl = effectivePost.str("url").ifBlank { originalPostUrl }
        val cleanedUrl = cleanUrl(originalPostUrl)

        val domainLower = post.str("domain").lowercase(Locale.US)
        val effectiveDomainLower = effectivePost.str("domain").lowercase(Locale.US)
        val postUrlLower = originalPostUrl.lowercase(Locale.US)
        val effectiveUrlLower = effectiveOriginalUrl.lowercase(Locale.US)
        val destUrlRaw = post.str("url_overridden_by_dest")
        val effectiveDestUrlRaw = effectivePost.str("url_overridden_by_dest")
        val destUrlLower = destUrlRaw.lowercase(Locale.US)
        val effectiveDestUrlLower = effectiveDestUrlRaw.lowercase(Locale.US)

        // 2. Redgifs FIRST (checked before Reddit video so preview transcodes aren't misclassified)
        val isRedgifs = domainLower.contains("redgifs.com") ||
            effectiveDomainLower.contains("redgifs.com") ||
            postUrlLower.contains("redgifs.com") ||
            effectiveUrlLower.contains("redgifs.com") ||
            destUrlLower.contains("redgifs.com") ||
            effectiveDestUrlLower.contains("redgifs.com")

        if (isRedgifs) {
            val candidateUrl = listOf(destUrlRaw, originalPostUrl, effectiveDestUrlRaw, effectiveOriginalUrl)
                .firstOrNull { it.contains("redgifs.com", ignoreCase = true) }
                ?: destUrlRaw.ifBlank { originalPostUrl }
            val redgifsId = extractRedgifsId(candidateUrl)

            val previewVideo = effectivePost.obj("preview")?.obj("reddit_video_preview")
                ?: effectivePost.obj("media")?.obj("reddit_video")
                ?: effectivePost.obj("secure_media")?.obj("reddit_video")
            val cachedVideoUrl = previewVideo?.str("fallback_url")
                ?.takeIf { it.isNotBlank() }
                ?.let(::cleanUrl)
            val thumbnailUrl = extractThumbnail(effectivePost) ?: extractThumbnail(post)

            return ReelItem(
                id = id,
                name = name,
                title = title,
                subreddit = subreddit,
                subredditPrefixed = subredditPrefixed,
                author = author,
                score = score,
                numComments = numComments,
                permalink = permalink,
                createdUtc = createdUtc,
                over18 = over18,
                saved = saved,
                userIsSubscriber = userIsSubscriber,
                url = cleanedUrl,
                mediaType = MediaType.REDGIFS,
                sourceType = SourceType.REDGIFS_PENDING,
                needsResolution = true,
                redgifsId = redgifsId,
                videoUrl = null,
                hlsUrl = null,
                hdUrl = null,
                sdUrl = null,
                cachedVideoUrl = cachedVideoUrl,
                hasAudio = true,
                isIspFallback = false,
                thumbnailUrl = thumbnailUrl,
                width = previewVideo?.int("width") ?: 0,
                height = previewVideo?.int("height") ?: 0,
                duration = previewVideo?.int("duration") ?: 0
            )
        }

        // 3. Reddit Video (v.redd.it)
        val redditVideo = effectivePost.obj("media")?.obj("reddit_video")
            ?: effectivePost.obj("secure_media")?.obj("reddit_video")
            ?: effectivePost.obj("preview")?.obj("reddit_video_preview")
        val rawFallbackUrl = redditVideo?.str("fallback_url")
        if (redditVideo != null && !rawFallbackUrl.isNullOrBlank()) {
            val fallbackUrl = cleanUrl(rawFallbackUrl)
            val hlsUrl = redditVideo.str("hls_url")
                .takeIf { it.isNotBlank() }
                ?.let(::cleanUrl)
            val isGif = redditVideo.bool("is_gif")
            val hasAudio = !isGif && redditVideo.boolOrNull("has_audio") != false

            val audioCandidates = if (hasAudio && fallbackUrl.contains("v.redd.it", ignoreCase = true)) {
                val lastSlash = fallbackUrl.lastIndexOf('/')
                if (lastSlash > 0) {
                    val baseUrl = fallbackUrl.substring(0, lastSlash)
                    listOf(
                        "$baseUrl/DASH_AUDIO_128.mp4",
                        "$baseUrl/DASH_AUDIO_64.mp4",
                        "$baseUrl/DASH_audio.mp4"
                    )
                } else {
                    emptyList()
                }
            } else {
                emptyList()
            }

            val thumbnailUrl = extractThumbnail(effectivePost) ?: extractThumbnail(post)

            return ReelItem(
                id = id,
                name = name,
                title = title,
                subreddit = subreddit,
                subredditPrefixed = subredditPrefixed,
                author = author,
                score = score,
                numComments = numComments,
                permalink = permalink,
                createdUtc = createdUtc,
                over18 = over18,
                saved = saved,
                userIsSubscriber = userIsSubscriber,
                url = cleanedUrl,
                mediaType = MediaType.VIDEO,
                sourceType = SourceType.VIDEO,
                videoUrl = fallbackUrl,
                hlsUrl = hlsUrl,
                audioCandidates = audioCandidates,
                isGif = isGif,
                hasAudio = hasAudio,
                thumbnailUrl = thumbnailUrl,
                width = redditVideo.int("width"),
                height = redditVideo.int("height"),
                duration = redditVideo.int("duration")
            )
        }

        // 4. Imgur .gifv -> .mp4 (preserving original URL case)
        val imgurCandidate = when {
            domainLower.contains("imgur.com") && postUrlLower.endsWith(".gifv") -> originalPostUrl
            effectiveDomainLower.contains("imgur.com") && effectiveUrlLower.endsWith(".gifv") -> effectiveOriginalUrl
            postUrlLower.contains("imgur.com") && postUrlLower.endsWith(".gifv") -> originalPostUrl
            else -> null
        }
        if (imgurCandidate != null) {
            val mp4Url = cleanUrl(imgurCandidate.replace(IMGUR_GIFV_REGEX, ".mp4"))
            val thumbnailUrl = extractThumbnail(effectivePost) ?: extractThumbnail(post)
            return ReelItem(
                id = id,
                name = name,
                title = title,
                subreddit = subreddit,
                subredditPrefixed = subredditPrefixed,
                author = author,
                score = score,
                numComments = numComments,
                permalink = permalink,
                createdUtc = createdUtc,
                over18 = over18,
                saved = saved,
                userIsSubscriber = userIsSubscriber,
                url = cleanedUrl,
                mediaType = MediaType.VIDEO,
                sourceType = SourceType.VIDEO,
                videoUrl = mp4Url,
                isGif = true,
                hasAudio = false,
                thumbnailUrl = thumbnailUrl
            )
        }

        // 5. Reddit Gallery
        val gallerySource = when {
            effectivePost.bool("is_gallery") &&
                effectivePost.obj("gallery_data")?.arr("items") != null &&
                effectivePost.obj("media_metadata") != null -> effectivePost
            post.bool("is_gallery") &&
                post.obj("gallery_data")?.arr("items") != null &&
                post.obj("media_metadata") != null -> post
            else -> null
        }
        if (gallerySource != null) {
            val galleryItems = gallerySource.obj("gallery_data")?.arr("items").orEmpty()
            val mediaMetadata = gallerySource.obj("media_metadata")
            val slides = ArrayList<GallerySlide>(galleryItems.size)

            for (entry in galleryItems) {
                val itemObj = entry.asObjectOrNull() ?: continue
                val mediaId = itemObj.str("media_id")
                if (mediaId.isBlank()) continue
                val meta = mediaMetadata?.obj(mediaId) ?: continue

                val sObj = meta.obj("s")
                val pArr = meta.arr("p")

                val mp4Url = sObj?.str("mp4")?.takeIf { it.isNotBlank() }?.let(::cleanUrl)
                val gifUrl = sObj?.str("gif")?.takeIf { it.isNotBlank() }?.let(::cleanUrl)
                val uUrl = sObj?.str("u")?.takeIf { it.isNotBlank() }?.let(::cleanUrl)
                val lastPreviewUrl = pArr?.lastOrNull()?.asObjectOrNull()?.str("u")
                    ?.takeIf { it.isNotBlank() }
                    ?.let(::cleanUrl)

                var isGif = false
                val imgUrl = when {
                    gifUrl != null -> {
                        isGif = true
                        gifUrl
                    }
                    uUrl != null -> uUrl
                    else -> lastPreviewUrl
                }

                // Prefer a still (non-GIF) poster from p[] previews, falling back to imgUrl if non-GIF
                val stillFromPreviews = pArr?.asReversed()
                    ?.asSequence()
                    ?.mapNotNull { it.asObjectOrNull()?.str("u")?.takeIf { u -> u.isNotBlank() }?.let(::cleanUrl) }
                    ?.firstOrNull { !GIF_EXT_REGEX.containsMatchIn(it) }
                val posterUrl = stillFromPreviews
                    ?: imgUrl?.takeIf { !GIF_EXT_REGEX.containsMatchIn(it) }
                    ?: lastPreviewUrl

                val effectiveSlideUrl = imgUrl ?: posterUrl ?: mp4Url
                if (effectiveSlideUrl != null) {
                    slides.add(
                        GallerySlide(
                            id = mediaId,
                            url = effectiveSlideUrl,
                            mp4Url = mp4Url,
                            posterUrl = posterUrl,
                            caption = itemObj.str("caption").takeIf { it.isNotBlank() },
                            width = sObj?.int("x") ?: 0,
                            height = sObj?.int("y") ?: 0,
                            isGif = isGif
                        )
                    )
                }
            }

            if (slides.isNotEmpty()) {
                val firstSlide = slides.first()
                return ReelItem(
                    id = id,
                    name = name,
                    title = title,
                    subreddit = subreddit,
                    subredditPrefixed = subredditPrefixed,
                    author = author,
                    score = score,
                    numComments = numComments,
                    permalink = permalink,
                    createdUtc = createdUtc,
                    over18 = over18,
                    saved = saved,
                    userIsSubscriber = userIsSubscriber,
                    url = cleanedUrl,
                    mediaType = MediaType.GALLERY,
                    sourceType = SourceType.GALLERY,
                    gallerySlides = slides,
                    thumbnailUrl = firstSlide.safePosterUrl ?: firstSlide.url,
                    width = firstSlide.width,
                    height = firstSlide.height
                )
            }
        }

        // 6. Direct Image
        val isImageHint = effectivePost.str("post_hint").equals("image", ignoreCase = true) ||
            post.str("post_hint").equals("image", ignoreCase = true)
        val hasImageExt = IMAGE_EXT_REGEX.containsMatchIn(originalPostUrl) ||
            IMAGE_EXT_REGEX.containsMatchIn(effectiveOriginalUrl)

        if (isImageHint || hasImageExt) {
            val previewImage = (effectivePost.obj("preview") ?: post.obj("preview"))
                ?.arr("images")
                ?.firstOrNull()
                ?.asObjectOrNull()

            val fallbackOriginal = if (IMAGE_EXT_REGEX.containsMatchIn(originalPostUrl) || originalPostUrl.isNotBlank()) {
                originalPostUrl
            } else {
                effectiveOriginalUrl
            }

            val optimal = pickOptimalImageUrl(previewImage, targetWidthPx)
            val bestUrl = optimal ?: cleanUrl(fallbackOriginal)
            val thumb = pickOptimalImageUrl(previewImage, 480) ?: bestUrl
            val sourceDims = previewImage?.obj("source")

            if (bestUrl.isNotBlank()) {
                return ReelItem(
                    id = id,
                    name = name,
                    title = title,
                    subreddit = subreddit,
                    subredditPrefixed = subredditPrefixed,
                    author = author,
                    score = score,
                    numComments = numComments,
                    permalink = permalink,
                    createdUtc = createdUtc,
                    over18 = over18,
                    saved = saved,
                    userIsSubscriber = userIsSubscriber,
                    url = cleanedUrl,
                    mediaType = MediaType.IMAGE,
                    sourceType = SourceType.IMAGE,
                    imageUrl = bestUrl,
                    thumbnailUrl = thumb,
                    width = sourceDims?.int("width") ?: 0,
                    height = sourceDims?.int("height") ?: 0
                )
            }
        }

        // 7. Text Post
        val selfText = post.str("selftext").ifBlank { effectivePost.str("selftext") }
        val hasPreviewImages = post.obj("preview")?.arr("images")?.isNotEmpty() == true ||
            effectivePost.obj("preview")?.arr("images")?.isNotEmpty() == true
        val isSelf = post.bool("is_self") ||
            (post.str("post_hint").isBlank() &&
                post.obj("media") == null &&
                effectivePost.obj("media") == null &&
                !hasPreviewImages)

        if (isSelf || selfText.isNotBlank()) {
            return ReelItem(
                id = id,
                name = name,
                title = title,
                subreddit = subreddit,
                subredditPrefixed = subredditPrefixed,
                author = author,
                score = score,
                numComments = numComments,
                permalink = permalink,
                createdUtc = createdUtc,
                over18 = over18,
                saved = saved,
                userIsSubscriber = userIsSubscriber,
                url = cleanedUrl,
                mediaType = MediaType.TEXT,
                sourceType = SourceType.TEXT_POST,
                selfText = selfText
            )
        }

        // 8. Unsupported external link
        return null
    }

    private fun extractThumbnail(post: JsonObject): String? {
        val previewImage = post.obj("preview")?.arr("images")?.firstOrNull()?.asObjectOrNull()
        val fromPreview = pickOptimalImageUrl(previewImage, 480)
        if (!fromPreview.isNullOrBlank()) return fromPreview

        val rawThumb = post.str("thumbnail")
        return if (rawThumb.startsWith("http://", ignoreCase = true) ||
            rawThumb.startsWith("https://", ignoreCase = true)
        ) {
            cleanUrl(rawThumb)
        } else {
            null
        }
    }

    internal fun JsonElement?.asObjectOrNull(): JsonObject? = this as? JsonObject

    internal fun JsonElement?.asArrayOrNull(): JsonArray? = this as? JsonArray

    internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

    internal fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray

    internal fun JsonObject.str(key: String): String {
        val el = this[key] ?: return ""
        return if (el is JsonPrimitive && el !is JsonNull) el.content else ""
    }

    internal fun JsonObject.strOrNull(key: String): String? {
        val value = str(key)
        return value.takeIf { it.isNotEmpty() }
    }

    internal fun JsonObject.int(key: String, default: Int = 0): Int {
        val raw = str(key)
        if (raw.isEmpty()) return default
        return raw.toIntOrNull() ?: raw.toDoubleOrNull()?.toInt() ?: default
    }

    internal fun JsonObject.intOrNull(key: String): Int? {
        val raw = str(key)
        if (raw.isEmpty()) return null
        return raw.toIntOrNull() ?: raw.toDoubleOrNull()?.toInt()
    }

    internal fun JsonObject.long(key: String, default: Long = 0L): Long {
        val raw = str(key)
        if (raw.isEmpty()) return default
        return raw.toLongOrNull() ?: raw.toDoubleOrNull()?.toLong() ?: default
    }

    internal fun JsonObject.bool(key: String, default: Boolean = false): Boolean {
        return boolOrNull(key) ?: default
    }

    internal fun JsonObject.boolOrNull(key: String): Boolean? {
        val el = this[key] ?: return null
        if (el !is JsonPrimitive || el is JsonNull) return null
        return when (el.content.lowercase(Locale.US)) {
            "true" -> true
            "false" -> false
            else -> null
        }
    }
}
