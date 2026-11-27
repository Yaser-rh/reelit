package com.reelit.app.ui.sheets

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reelit.app.data.MediaType
import com.reelit.app.data.ReelItem
import com.reelit.app.data.SourceType
import com.reelit.app.ui.theme.ReelitColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SaveSheet(
    item: ReelItem,
    isDownloading: Boolean,
    onDownloadMedia: () -> Unit,
    onToggleRedditSave: () -> Unit,
    onDismiss: () -> Unit,
    activeGallerySlideIndex: Int = 0
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val isRedgifsPending = item.mediaType == MediaType.REDGIFS &&
        item.sourceType == SourceType.REDGIFS_PENDING
    val isEmbedOnly = item.sourceType == SourceType.REDGIFS_IFRAME &&
        item.preferredDownloadUrl.isNullOrBlank()
    val canDownload = item.mediaType != MediaType.TEXT &&
        !isDownloading &&
        !isRedgifsPending &&
        !isEmbedOnly

    val downloadSubtitle = when {
        isRedgifsPending -> "Resolving video stream..."
        isEmbedOnly -> "Embed-only Redgifs video cannot be downloaded"
        item.mediaType == MediaType.VIDEO || item.mediaType == MediaType.REDGIFS ->
            "Saves HD video with audio to Movies/Reelit"
        item.mediaType == MediaType.GALLERY -> {
            val slide = item.gallerySlides.getOrNull(activeGallerySlideIndex)
            if (!slide?.mp4Url.isNullOrBlank()) {
                "Saves gallery video to Movies/Reelit"
            } else {
                "Saves full-res image to Pictures/Reelit"
            }
        }
        item.mediaType == MediaType.IMAGE -> "Saves image to Pictures/Reelit"
        else -> "No downloadable media in text posts"
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ReelitColors.SheetSurface,
        contentColor = ReelitColors.TextPrimary,
        dragHandle = { BottomSheetDefaults.DragHandle(color = ReelitColors.TextMuted) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Save Reel",
                    color = ReelitColors.TextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close",
                        tint = ReelitColors.TextSecondary
                    )
                }
            }

            if (item.title.isNotBlank()) {
                Text(
                    text = item.title,
                    color = ReelitColors.TextSecondary,
                    fontSize = 13.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = 16.dp)
                )
            } else {
                Spacer(modifier = Modifier.height(12.dp))
            }

            // Card 1: Download Media
            SaveOptionCard(
                title = if (isDownloading) "Downloading..." else "Download Media",
                subtitle = downloadSubtitle,
                iconContainerColor = ReelitColors.DownloadBlueBg,
                enabled = canDownload,
                trailingBadge = null,
                icon = {
                    if (isDownloading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.2.dp,
                            color = ReelitColors.DownloadBlue
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            tint = if (canDownload) {
                                ReelitColors.DownloadBlue
                            } else {
                                ReelitColors.TextMuted
                            },
                            modifier = Modifier.size(22.dp)
                        )
                    }
                },
                onClick = onDownloadMedia
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Card 2: Save / Unsave to Reddit Account
            SaveOptionCard(
                title = if (item.saved) "Unsave from Reddit" else "Save to Reddit",
                subtitle = "Synced with your Reddit account",
                iconContainerColor = ReelitColors.SaveOrangeBg,
                enabled = true,
                trailingBadge = if (item.saved) "Saved" else null,
                icon = {
                    Icon(
                        imageVector = if (item.saved) {
                            Icons.Rounded.Bookmark
                        } else {
                            Icons.Rounded.BookmarkBorder
                        },
                        contentDescription = null,
                        tint = ReelitColors.Orange,
                        modifier = Modifier.size(22.dp)
                    )
                },
                onClick = onToggleRedditSave
            )
        }
    }
}

@Composable
private fun SaveOptionCard(
    title: String,
    subtitle: String,
    iconContainerColor: Color,
    enabled: Boolean,
    trailingBadge: String?,
    icon: @Composable () -> Unit,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        color = ReelitColors.GlassButtonBg,
        border = BorderStroke(1.dp, ReelitColors.GlassBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(iconContainerColor),
                contentAlignment = Alignment.Center
            ) {
                icon()
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = if (enabled) ReelitColors.TextPrimary else ReelitColors.TextMuted,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    color = ReelitColors.TextSecondary,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (trailingBadge != null) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = ReelitColors.OrangeBadgeBg,
                    border = BorderStroke(0.5.dp, ReelitColors.OrangeBadgeBorder)
                ) {
                    Text(
                        text = trailingBadge,
                        color = ReelitColors.OrangeBadgeText,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }
}
