package com.reelit.app.ui.sheets

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reelit.app.data.ReelItem
import com.reelit.app.data.ReelitFormatters
import com.reelit.app.ui.theme.ReelitColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoreActionsSheet(
    item: ReelItem,
    onOpenComments: () -> Unit,
    onRefreshFeed: () -> Unit,
    onOpenOnReddit: () -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Post Actions",
                        color = ReelitColors.TextPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "r/${item.subreddit} · u/${item.author}",
                        color = ReelitColors.TextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close",
                        tint = ReelitColors.TextSecondary
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = ReelitColors.GlassButtonBg,
                border = BorderStroke(1.dp, ReelitColors.GlassBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    MoreActionRow(
                        icon = Icons.Rounded.ChatBubbleOutline,
                        label = "Comments",
                        badgeText = ReelitFormatters.formatCount(item.numComments),
                        onClick = onOpenComments
                    )
                    HorizontalDivider(color = ReelitColors.GlassBorder, thickness = 0.5.dp)
                    MoreActionRow(
                        icon = Icons.Rounded.Refresh,
                        label = "Refresh Feed",
                        badgeText = null,
                        onClick = {
                            onRefreshFeed()
                            onDismiss()
                        }
                    )
                    HorizontalDivider(color = ReelitColors.GlassBorder, thickness = 0.5.dp)
                    MoreActionRow(
                        icon = Icons.AutoMirrored.Rounded.OpenInNew,
                        label = "Open on Reddit",
                        badgeText = null,
                        onClick = {
                            onOpenOnReddit()
                            onDismiss()
                        }
                    )
                    HorizontalDivider(color = ReelitColors.GlassBorder, thickness = 0.5.dp)
                    MoreActionRow(
                        icon = Icons.Rounded.Settings,
                        label = "Account, Status & Settings",
                        badgeText = null,
                        onClick = onOpenSettings
                    )
                }
            }
        }
    }
}

@Composable
private fun MoreActionRow(
    icon: ImageVector,
    label: String,
    badgeText: String?,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        color = Color.Transparent,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 15.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = ReelitColors.TextPrimary,
                    modifier = Modifier.size(21.dp)
                )
                Text(
                    text = label,
                    color = ReelitColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (badgeText != null) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = ReelitColors.GlassBg,
                    border = BorderStroke(0.5.dp, ReelitColors.GlassBorder)
                ) {
                    Text(
                        text = badgeText,
                        color = ReelitColors.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                    )
                }
            }
        }
    }
}
