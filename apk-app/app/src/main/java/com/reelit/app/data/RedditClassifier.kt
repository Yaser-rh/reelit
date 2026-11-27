package com.reelit.app.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale

object RedditClassifier {

    private val REDGIFS_WATCH_IFR_REGEX = Regex(
        "redgifs\\.com/(?:[^/?#]+/)*(?:watch|ifr|detail)/([^/?#]+)",
        RegexOption.IGNORE_CASE
    )
    private val REDGIFS_PATH_REGEX = Regex(
        "redgifs\\.com/([^/?#]+)(?:/([^/?#]+))?",
        RegexOption.IGNORE_CASE
    )
    private val REDGIFS_NON_GIF_SEGMENTS = setOf(
        "users", "browse", "search", "tags", "niches", "login", "signup", "creators", "gifs",
        "watch", "ifr", "detail"
    )
    private val REDGIFS_CDN_SUFFIX_REGEX = Regex(
        "(?:-(?:mobile|silent|large|poster))+$",
        RegexOption.IGNORE_CASE
    )
    private val NON_ID_CHARS_REGEX = Regex("[^a-zA-Z0-9_\\-]")
    private val IMGUR_GIFV_REGEX = Regex("\\.gifv(?=\\?|$)", RegexOption.IGNORE_CASE)
    private val IMAGE_EXT_REGEX = Regex("\\.(jpe?g|png|webp|gif)(\\?.*)?$", RegexOption.IGNORE_CASE)
    private val GIF_EXT_REGEX = Regex("\\.gif($|\\?)", RegexOption.IGNORE_CASE)

    fun cleanUrl(url: String): String {
        val decoded = url.replace("&amp;", "&")
        return if (decoded.startsWith("http://", ignoreCase = true)) {
            "https://" + decoded.substring(7)
        } else {
            decoded
        }
    }

    private fun normalizeRedgifsId(raw: String): String? {
        val withoutExt = raw.substringBefore('.').trim()
        val stripped = withoutExt.replace(REDGIFS_CDN_SUFFIX_REGEX, "")
        val cleaned = stripped.replace(NON_ID_CHARS_REGEX, "")
        if (cleaned.isBlank()) return null
        if (cleaned.lowercase(Locale.US) in REDGIFS_NON_GIF_SEGMENTS) return null
        return cleaned
    }

    fun extractRedgifsId(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null

        REDGIFS_WATCH_IFR_REGEX.find(trimmed)?.groupValues?.getOrNull(1)
            ?.let(::normalizeRedgifsId)
            ?.let { return it }

        val pathMatch = REDGIFS_PATH_REGEX.find(trimmed)
        if (pathMatch != null) {
            val firstSegment = pathMatch.groupValues.getOrNull(1).orEmpty().trim()
            val secondSegment = pathMatch.groupValues.getOrNull(2).orEmpty().trim()
            val firstLower = firstSegment.lowercase(Locale.US)
            if (firstLower in REDGIFS_NON_GIF_SEGMENTS) {
                return if (firstLower == "watch" || firstLower == "ifr") {
                    normalizeRedgifsId(secondSegment)
                } else {
                    null
                }
            }
            return normalizeRedgifsId(firstSegment)
        }

        if (!trimmed.contains("://") && !trimmed.contains('/') && !trimmed.contains('.')) {
            return normalizeRedgifsId(trimmed)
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

    private fun pickOptimalGalleryPreview(pArr: JsonArray?, targetWidthPx: Int): String? {
        if (pArr == null || pArr.isEmpty()) return null
        var best: JsonObject? = null
        var largest: JsonObject? = null
        var largestWidth = -1
        for (entry in pArr) {
            val obj = entry.asObjectOrNull() ?: continue
            val u = obj.str("u")
            if (u.isBlank() || GIF_EXT_REGEX.containsMatchIn(u)) continue
            val width = obj.int("x").takeIf { it > 0 } ?: obj.int("width")
            if (width >= largestWidth) {
                largestWidth = width
                largest = obj
            }
            if (best == null && width >= targetWidthPx) {
                best = obj
            }
        }
        val chosen = best ?: largest
        return chosen?.str("u")?.takeIf { it.isNotBlank() }?.let(::cleanUrl)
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
            rawPermalink.startsWith("http://", ignoreCase = true) ->
                "https://" + rawPermalink.substring(7)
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
            val redgifsCandidates = listOf(destUrlRaw, originalPostUrl, effectiveDestUrlRaw, effectiveOriginalUrl)
                .filter { it.contains("redgifs.com", ignoreCase = true) }
            val redgifsId = redgifsCandidates.firstNotNullOfOrNull { extractRedgifsId(it) }

            val previewVideo = effectivePost.obj("preview")?.obj("reddit_video_preview")
                ?: effectivePost.obj("media")?.obj("reddit_video")
                ?: effectivePost.obj("secure_media")?.obj("reddit_video")
            val cachedVideoUrl = previewVideo?.str("fallback_url")
                ?.takeIf { it.isNotBlank() }
                ?.let(::cleanUrl)

            if (redgifsId != null || cachedVideoUrl != null) {
                val thumbnailUrl = extractThumbnail(effectivePost) ?: extractThumbnail(post)
                val useCachedFallbackImmediately = redgifsId == null && cachedVideoUrl != null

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
                    sourceType = if (useCachedFallbackImmediately) {
                        SourceType.REDDIT_CACHE
                    } else {
                        SourceType.REDGIFS_PENDING
                    },
                    needsResolution = !useCachedFallbackImmediately,
                    redgifsId = redgifsId,
                    videoUrl = if (useCachedFallbackImmediately) cachedVideoUrl else null,
                    hlsUrl = null,
                    hdUrl = null,
                    sdUrl = null,
                    cachedVideoUrl = cachedVideoUrl,
                    hasAudio = !useCachedFallbackImmediately,
                    isIspFallback = useCachedFallbackImmediately,
                    thumbnailUrl = thumbnailUrl,
                    width = previewVideo?.int("width") ?: 0,
                    height = previewVideo?.int("height") ?: 0,
                    duration = previewVideo?.int("duration") ?: 0
                )
            }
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
                val fallbackPath = fallbackUrl.substringBefore('?')
                val lastSlash = fallbackPath.lastIndexOf('/')
                if (lastSlash > 0) {
                    val baseUrl = fallbackPath.substring(0, lastSlash)
                    if (fallbackUrl.contains("CMAF_", ignoreCase = true)) {
                        listOf(
                            "$baseUrl/CMAF_AUDIO_128.mp4",
                            "$baseUrl/CMAF_AUDIO_64.mp4",
                            "$baseUrl/DASH_AUDIO_128.mp4",
                            "$baseUrl/DASH_AUDIO_64.mp4",
                            "$baseUrl/DASH_audio.mp4"
                        )
                    } else {
                        listOf(
                            "$baseUrl/DASH_AUDIO_128.mp4",
                            "$baseUrl/DASH_AUDIO_64.mp4",
                            "$baseUrl/DASH_audio.mp4",
                            "$baseUrl/CMAF_AUDIO_128.mp4",
                            "$baseUrl/CMAF_AUDIO_64.mp4"
                        )
                    }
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
        val postPathLower = postUrlLower.substringBefore('?')
        val effectivePathLower = effectiveUrlLower.substringBefore('?')
        val imgurCandidate = when {
            domainLower.contains("imgur.com") && postPathLower.endsWith(".gifv") -> originalPostUrl
            effectiveDomainLower.contains("imgur.com") && effectivePathLower.endsWith(".gifv") -> effectiveOriginalUrl
            postUrlLower.contains("imgur.com") && postPathLower.endsWith(".gifv") -> originalPostUrl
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
                val optimalPreviewUrl = pickOptimalGalleryPreview(pArr, targetWidthPx)
                val lastPreviewUrl = pArr?.lastOrNull()?.asObjectOrNull()?.str("u")
                    ?.takeIf { it.isNotBlank() }
                    ?.let(::cleanUrl)

                var isGif = false
                val imgUrl = when {
                    gifUrl != null -> {
                        isGif = true
                        gifUrl
                    }
                    optimalPreviewUrl != null -> optimalPreviewUrl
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
                val slideDownloadUrl = if (isGif) {
                    gifUrl ?: uUrl ?: effectiveSlideUrl
                } else {
                    uUrl ?: effectiveSlideUrl
                }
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
                            isGif = isGif,
                            downloadUrl = slideDownloadUrl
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

        // 5b. Direct Animated GIF (before static image resolution so GIFs aren't frozen as JPEGs)
        val previewImage = (effectivePost.obj("preview") ?: post.obj("preview"))
            ?.arr("images")
            ?.firstOrNull()
            ?.asObjectOrNull()
        val previewVariants = previewImage?.obj("variants")
        val mp4Variant = previewVariants?.obj("mp4")
        val gifVariant = previewVariants?.obj("gif")
        val isAnimatedGif = GIF_EXT_REGEX.containsMatchIn(originalPostUrl) ||
            GIF_EXT_REGEX.containsMatchIn(effectiveOriginalUrl) ||
            mp4Variant != null ||
            gifVariant != null

        if (isAnimatedGif) {
            val mp4VariantSource = mp4Variant?.obj("source")
            val mp4VariantUrl = mp4VariantSource?.str("url")
                ?.takeIf { it.isNotBlank() }
                ?.let(::cleanUrl)

            if (mp4VariantUrl != null) {
                val thumb = pickOptimalImageUrl(previewImage, 480)
                    ?: extractThumbnail(effectivePost)
                    ?: extractThumbnail(post)
                val fallbackDims = previewImage?.obj("source")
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
                    videoUrl = mp4VariantUrl,
                    isGif = true,
                    hasAudio = false,
                    thumbnailUrl = thumb,
                    width = mp4VariantSource?.int("width")?.takeIf { it > 0 } ?: fallbackDims?.int("width") ?: 0,
                    height = mp4VariantSource?.int("height")?.takeIf { it > 0 } ?: fallbackDims?.int("height") ?: 0
                )
            }

            val gifVariantSource = gifVariant?.obj("source")
            val gifVariantUrl = gifVariantSource?.str("url")
                ?.takeIf { it.isNotBlank() }
                ?.let(::cleanUrl)
            val directGifUrl = when {
                GIF_EXT_REGEX.containsMatchIn(effectiveOriginalUrl) -> cleanUrl(effectiveOriginalUrl)
                GIF_EXT_REGEX.containsMatchIn(originalPostUrl) -> cleanUrl(originalPostUrl)
                else -> null
            }
            val animatedGifUrl = directGifUrl ?: gifVariantUrl

            if (!animatedGifUrl.isNullOrBlank()) {
                val thumb = pickOptimalImageUrl(previewImage, 480) ?: animatedGifUrl
                val dimsSource = gifVariantSource ?: previewImage?.obj("source")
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
                    isGif = true,
                    imageUrl = animatedGifUrl,
                    originalImageUrl = animatedGifUrl,
                    thumbnailUrl = thumb,
                    width = dimsSource?.int("width") ?: 0,
                    height = dimsSource?.int("height") ?: 0
                )
            }
        }

        // 6. Direct Image
        val isImageHint = effectivePost.str("post_hint").equals("image", ignoreCase = true) ||
            post.str("post_hint").equals("image", ignoreCase = true)
        val hasImageExt = IMAGE_EXT_REGEX.containsMatchIn(originalPostUrl) ||
            IMAGE_EXT_REGEX.containsMatchIn(effectiveOriginalUrl)

        if (isImageHint || hasImageExt) {
            val fallbackOriginal = when {
                IMAGE_EXT_REGEX.containsMatchIn(effectiveOriginalUrl) -> effectiveOriginalUrl
                IMAGE_EXT_REGEX.containsMatchIn(originalPostUrl) -> originalPostUrl
                else -> effectiveOriginalUrl.ifBlank { originalPostUrl }
            }
            val cleanedFallbackOriginal = cleanUrl(fallbackOriginal)
            val fallbackHasImageExt = IMAGE_EXT_REGEX.containsMatchIn(fallbackOriginal)

            val optimal = pickOptimalImageUrl(previewImage, targetWidthPx)
            val bestUrl = optimal ?: cleanedFallbackOriginal
            val previewSourceUrl = previewImage?.obj("source")?.str("url")
                ?.takeIf { it.isNotBlank() }
                ?.let(::cleanUrl)
            val originalImageUrl = if (fallbackHasImageExt) {
                cleanedFallbackOriginal
                    .takeIf { it.startsWith("https://", ignoreCase = true) }
                    ?: previewSourceUrl
                    ?: bestUrl
            } else {
                previewSourceUrl ?: bestUrl
            }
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
                    originalImageUrl = originalImageUrl,
                    thumbnailUrl = thumb,
                    width = sourceDims?.int("width") ?: 0,
                    height = sourceDims?.int("height") ?: 0
                )
            }
        }

        // 7. Text Post
        val selfText = post.str("selftext").ifBlank { effectivePost.str("selftext") }
        val isSelf = post.bool("is_self") || effectivePost.bool("is_self")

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
