package com.reelit.app.data

import java.util.Locale
import kotlin.math.abs

enum class MediaType {
    REDGIFS,
    VIDEO,
    GALLERY,
    IMAGE,
    TEXT
}

enum class SourceType {
    REDGIFS_PENDING,
    REDGIFS_DIRECT,
    REDDIT_CACHE,
    REDGIFS_IFRAME,
    VIDEO,
    GALLERY,
    IMAGE,
    TEXT_POST
}

enum class FeedType {
    HOME,
    SUBREDDIT,
    USER
}

enum class SortOption(val apiValue: String, val label: String) {
    BEST("best", "Best"),
    HOT("hot", "Hot"),
    NEW("new", "New"),
    TOP("top", "Top"),
    RISING("rising", "Rising");

    companion object {
        fun fromApi(value: String?): SortOption =
            entries.firstOrNull { it.apiValue.equals(value, ignoreCase = true) } ?: BEST
    }
}

enum class TimeFilter(val apiValue: String, val label: String) {
    HOUR("hour", "Past hour"),
    DAY("day", "Today"),
    WEEK("week", "This week"),
    MONTH("month", "This month"),
    YEAR("year", "This year"),
    ALL("all", "All time");

    companion object {
        fun fromApi(value: String?): TimeFilter =
            entries.firstOrNull { it.apiValue.equals(value, ignoreCase = true) } ?: DAY
    }
}

data class FeedTarget(
    val type: FeedType,
    val value: String = ""
) {
    val cleanValue: String
        get() = value.trim()
            .replace(Regex("^/?(?:r|u)/", RegexOption.IGNORE_CASE), "")
            .trim('/')

    val displayTitle: String
        get() = when (type) {
            FeedType.HOME -> "Home"
            FeedType.SUBREDDIT -> "r/$cleanValue"
            FeedType.USER -> "u/$cleanValue"
        }

    val allowedSorts: List<SortOption>
        get() = when (type) {
            FeedType.HOME -> listOf(SortOption.BEST, SortOption.NEW)
            FeedType.SUBREDDIT -> listOf(SortOption.HOT, SortOption.TOP, SortOption.NEW, SortOption.RISING)
            FeedType.USER -> listOf(SortOption.NEW, SortOption.HOT, SortOption.TOP)
        }

    val defaultSort: SortOption
        get() = when (type) {
            FeedType.HOME -> SortOption.BEST
            FeedType.SUBREDDIT -> SortOption.HOT
            FeedType.USER -> SortOption.NEW
        }

    fun coerceSort(sort: SortOption): SortOption =
        if (sort in allowedSorts) sort else defaultSort

    val targetKey: String?
        get() = when (type) {
            FeedType.HOME -> null
            FeedType.SUBREDDIT -> "sub:${cleanValue.lowercase(Locale.US)}"
            FeedType.USER -> "user:${cleanValue.lowercase(Locale.US)}"
        }

    companion object {
        val HOME = FeedTarget(FeedType.HOME, "")
        val POPULAR = FeedTarget(FeedType.SUBREDDIT, "popular")
        val ALL = FeedTarget(FeedType.SUBREDDIT, "all")
        fun subreddit(name: String) = FeedTarget(
            FeedType.SUBREDDIT,
            name.trim().replace(Regex("^/?r/", RegexOption.IGNORE_CASE), "").trim('/')
        )
        fun user(name: String) = FeedTarget(
            FeedType.USER,
            name.trim().replace(Regex("^/?u/", RegexOption.IGNORE_CASE), "").trim('/')
        )
    }
}

data class GallerySlide(
    val id: String,
    val url: String,
    val mp4Url: String? = null,
    val posterUrl: String? = null,
    val caption: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    val isGif: Boolean = false,
    val downloadUrl: String? = null
) {
    val safePosterUrl: String?
        get() {
            val candidate = posterUrl ?: return null
            return if (Regex("\\.gif($|\\?)", RegexOption.IGNORE_CASE).containsMatchIn(candidate)) {
                null
            } else {
                candidate
            }
        }
}

data class ReelItem(
    val id: String,
    val name: String,
    val title: String,
    val subreddit: String,
    val subredditPrefixed: String,
    val author: String,
    val score: Int,
    val numComments: Int,
    val permalink: String,
    val createdUtc: Long,
    val over18: Boolean,
    val saved: Boolean,
    val userIsSubscriber: Boolean,
    val url: String,
    val mediaType: MediaType,
    val sourceType: SourceType,
    val needsResolution: Boolean = false,
    val redgifsId: String? = null,
    val videoUrl: String? = null,
    val hlsUrl: String? = null,
    val hdUrl: String? = null,
    val sdUrl: String? = null,
    val cachedVideoUrl: String? = null,
    val embedUrl: String? = null,
    val audioCandidates: List<String> = emptyList(),
    val isGif: Boolean = false,
    val hasAudio: Boolean = false,
    val isIspFallback: Boolean = false,
    val thumbnailUrl: String? = null,
    val imageUrl: String? = null,
    val gallerySlides: List<GallerySlide> = emptyList(),
    val selfText: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val duration: Int = 0,
    val originalImageUrl: String? = null
) {
    val isVideoLike: Boolean
        get() = mediaType == MediaType.VIDEO || mediaType == MediaType.REDGIFS

    val fullname: String
        get() = if (name.startsWith("t3_")) name else "t3_$id"

    val subredditKey: String
        get() = "sub:${subreddit.lowercase(Locale.US)}"

    val authorKey: String
        get() = "user:${author.lowercase(Locale.US)}"

    val preferredDownloadUrl: String?
        get() = hdUrl
            ?: videoUrl
            ?: originalImageUrl
            ?: imageUrl
            ?: gallerySlides.firstOrNull()?.let { it.mp4Url ?: it.downloadUrl ?: it.url }
            ?: cachedVideoUrl

    fun diagnosticBadge(isMuted: Boolean, activeGallerySlideIndex: Int = 0): String {
        return when (mediaType) {
            MediaType.TEXT -> "Text"
            MediaType.GALLERY -> {
                val total = gallerySlides.size.coerceAtLeast(1)
                val slide = (activeGallerySlideIndex + 1).coerceIn(1, total)
                "Gallery $slide/$total"
            }
            MediaType.IMAGE -> "Image"
            MediaType.VIDEO, MediaType.REDGIFS -> {
                val prefix = when {
                    sourceType == SourceType.REDGIFS_DIRECT -> "Redgifs HD"
                    sourceType == SourceType.REDDIT_CACHE || isIspFallback -> "Cache"
                    sourceType == SourceType.REDGIFS_IFRAME -> "Redgifs"
                    sourceType == SourceType.REDGIFS_PENDING -> "Resolving"
                    else -> "Video"
                }
                val suffix = when {
                    isGif || !hasAudio -> " · Silent"
                    !isMuted -> " · Sound"
                    else -> " · Muted"
                }
                "$prefix$suffix"
            }
        }
    }
}

data class RedgifsResolution(
    val videoUrl: String? = null,
    val sdUrl: String? = null,
    val hdUrl: String? = null,
    val thumbnailUrl: String? = null,
    val embedUrl: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    val hasAudio: Boolean = true,
    val isEmbedFallback: Boolean = false,
    val strategy: String = "unknown"
)

data class SubredditResult(
    val displayName: String,
    val displayNamePrefixed: String,
    val subscribers: Int?,
    val title: String,
    val over18: Boolean,
    val iconUrl: String?
)

data class CommentNode(
    val id: String,
    val name: String,
    val author: String,
    val body: String,
    val score: Int,
    val scoreHidden: Boolean,
    val createdUtc: Long,
    val isSubmitter: Boolean,
    val stickied: Boolean,
    val distinguished: String?,
    val authorFlairText: String?,
    val depth: Int,
    val replies: List<CommentNode> = emptyList()
)

data class FeedPageResult(
    val items: List<ReelItem>,
    val after: String?,
    val hasMore: Boolean
)

enum class SessionStatus {
    CHECKING,
    CONNECTED,
    GUEST,
    EXPIRED
}

data class SessionInfo(
    val status: SessionStatus = SessionStatus.CHECKING,
    val username: String? = null,
    val modhash: String? = null,
    val lastError: String? = null
) {
    val isAuthenticated: Boolean
        get() = status == SessionStatus.CONNECTED && !username.isNullOrBlank()
}

data class FeedSnapshot(
    val target: FeedTarget,
    val sort: SortOption,
    val timeFilter: TimeFilter,
    val items: List<ReelItem>,
    val currentIndex: Int,
    val after: String?,
    val hasMore: Boolean
)

object ReelitFormatters {
    fun formatCount(value: Int): String {
        val absVal = abs(value)
        val sign = if (value < 0) "-" else ""
        return when {
            absVal >= 1_000_000 -> {
                val formatted = String.format(Locale.US, "%.1f", absVal / 1_000_000.0).removeSuffix(".0")
                "${sign}${formatted}M"
            }
            absVal >= 1_000 -> {
                val formatted = String.format(Locale.US, "%.1f", absVal / 1_000.0).removeSuffix(".0")
                "${sign}${formatted}k"
            }
            else -> "$sign$absVal"
        }
    }

    fun formatSubscribers(subscribers: Int?): String {
        if (subscribers == null || subscribers < 0) return ""
        return when {
            subscribers >= 1_000_000 -> {
                val formatted = String.format(Locale.US, "%.1f", subscribers / 1_000_000.0).removeSuffix(".0")
                "${formatted}M members"
            }
            subscribers >= 1_000 -> {
                val formatted = String.format(Locale.US, "%.1f", subscribers / 1_000.0).removeSuffix(".0")
                "${formatted}K members"
            }
            else -> "$subscribers members"
        }
    }

    fun formatDuration(ms: Long): String {
        if (ms <= 0L) return "0:00"
        val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.US, "%d:%02d", minutes, seconds)
    }

    fun formatRelativeTime(createdUtcSeconds: Long): String {
        if (createdUtcSeconds <= 0L) return ""
        val diffSeconds = ((System.currentTimeMillis() / 1000L) - createdUtcSeconds).coerceAtLeast(0L)
        return when {
            diffSeconds < 60 -> "${diffSeconds}s"
            diffSeconds < 3600 -> "${diffSeconds / 60}m"
            diffSeconds < 86400 -> "${diffSeconds / 3600}h"
            diffSeconds < 2592000 -> "${diffSeconds / 86400}d"
            diffSeconds < 31536000 -> "${diffSeconds / 2592000}mo"
            else -> "${diffSeconds / 31536000}y"
        }
    }
}
