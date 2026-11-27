package com.reelit.app.ui.sheets

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reelit.app.data.SessionInfo
import com.reelit.app.data.SessionStatus
import com.reelit.app.ui.theme.ReelitColors
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatusSettingsSheet(
    sessionInfo: SessionInfo,
    seenCount: Int,
    dohEnabled: Boolean,
    cacheSizeBytes: Long,
    debugLogs: List<String>,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onRefreshSession: () -> Unit,
    onResetSeen: () -> Unit,
    onToggleDoh: (Boolean) -> Unit,
    onClearCache: () -> Unit,
    onClearLogs: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var logsExpanded by remember { mutableStateOf(false) }

    val statusDotColor = when (sessionInfo.status) {
        SessionStatus.CONNECTED -> ReelitColors.StatusConnected
        SessionStatus.CHECKING, SessionStatus.GUEST -> ReelitColors.StatusPending
        SessionStatus.EXPIRED -> ReelitColors.StatusError
    }

    val accountTitle = when {
        sessionInfo.isAuthenticated -> "u/${sessionInfo.username}"
        sessionInfo.status == SessionStatus.CHECKING -> "Checking Session..."
        sessionInfo.status == SessionStatus.EXPIRED -> "Session Expired"
        else -> "Guest Mode"
    }

    val statusDescription = when (sessionInfo.status) {
        SessionStatus.CONNECTED -> "Connected to Reddit · Home feed, save & join enabled"
        SessionStatus.CHECKING -> "Verifying your Reddit session..."
        SessionStatus.GUEST -> "Browsing public feeds. Sign in for Home feed, saving & subscriptions."
        SessionStatus.EXPIRED -> sessionInfo.lastError?.takeIf { it.isNotBlank() }
            ?: "Your Reddit session expired. Sign in again to restore account features."
    }

    val formattedCacheSize = formatCacheSizeMb(cacheSizeBytes)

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
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Account & Settings",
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

            Spacer(modifier = Modifier.height(10.dp))

            // Account Card
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = ReelitColors.GlassButtonBg,
                border = BorderStroke(1.dp, ReelitColors.GlassBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(statusDotColor)
                        )
                        Text(
                            text = accountTitle,
                            color = ReelitColors.TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = statusDescription,
                        color = if (sessionInfo.status == SessionStatus.EXPIRED) {
                            ReelitColors.StatusErrorText
                        } else {
                            ReelitColors.TextSecondary
                        },
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )

                    Spacer(modifier = Modifier.height(14.dp))

                    // Primary 1-tap Sign In / Switch Account button
                    Button(
                        onClick = onSignIn,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ReelitColors.Orange,
                            contentColor = Color.White
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Login,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (sessionInfo.isAuthenticated) {
                                "Switch Account"
                            } else {
                                "Sign In with Reddit"
                            },
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onRefreshSession,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, ReelitColors.GlassBorder),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = ReelitColors.TextPrimary
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Refresh",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }

                        if (sessionInfo.isAuthenticated || sessionInfo.status == SessionStatus.EXPIRED) {
                            OutlinedButton(
                                onClick = onSignOut,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, ReelitColors.NsfwBorder),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = ReelitColors.NsfwBg,
                                    contentColor = ReelitColors.StatusErrorText
                                ),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.Logout,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (sessionInfo.status == SessionStatus.EXPIRED) {
                                        "Clear Session"
                                    } else {
                                        "Sign Out"
                                    },
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Settings Rows Card
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = ReelitColors.GlassButtonBg,
                border = BorderStroke(1.dp, ReelitColors.GlassBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    // DNS-over-HTTPS (1.1.1.1) Switch
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToggleDoh(!dohEnabled) }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = null,
                            tint = if (dohEnabled) ReelitColors.Orange else ReelitColors.TextSecondary,
                            modifier = Modifier.size(21.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "DNS-over-HTTPS (1.1.1.1)",
                                color = ReelitColors.TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Bypass ISP blocks on Redgifs without VPN",
                                color = ReelitColors.TextSecondary,
                                fontSize = 12.sp
                            )
                        }
                        Switch(
                            checked = dohEnabled,
                            onCheckedChange = onToggleDoh,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = ReelitColors.Orange,
                                uncheckedThumbColor = ReelitColors.TextSecondary,
                                uncheckedTrackColor = ReelitColors.GlassBg,
                                uncheckedBorderColor = ReelitColors.GlassBorder
                            )
                        )
                    }

                    HorizontalDivider(color = ReelitColors.GlassBorder, thickness = 0.5.dp)

                    // Home Seen Reels
                    SettingsActionRow(
                        icon = Icons.Rounded.History,
                        title = "Home Seen Reels",
                        subtitle = "$seenCount seen",
                        actionLabel = "Reset",
                        actionEnabled = seenCount > 0,
                        onActionClick = onResetSeen
                    )

                    HorizontalDivider(color = ReelitColors.GlassBorder, thickness = 0.5.dp)

                    // Video Cache
                    SettingsActionRow(
                        icon = Icons.Rounded.Storage,
                        title = "Video Cache",
                        subtitle = formattedCacheSize,
                        actionLabel = "Clear",
                        actionEnabled = cacheSizeBytes > 0L,
                        onActionClick = onClearCache
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // In-App Debug Logs Section
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = ReelitColors.GlassButtonBg,
                border = BorderStroke(1.dp, ReelitColors.GlassBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { logsExpanded = !logsExpanded }
                            .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Terminal,
                                contentDescription = null,
                                tint = ReelitColors.TextSecondary,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = "Debug Logs (${debugLogs.size})",
                                color = ReelitColors.TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Icon(
                                imageVector = if (logsExpanded) {
                                    Icons.Rounded.ExpandLess
                                } else {
                                    Icons.Rounded.ExpandMore
                                },
                                contentDescription = if (logsExpanded) "Collapse logs" else "Expand logs",
                                tint = ReelitColors.TextMuted,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        TextButton(
                            onClick = onClearLogs,
                            enabled = debugLogs.isNotEmpty(),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = null,
                                tint = if (debugLogs.isNotEmpty()) {
                                    ReelitColors.TextSecondary
                                } else {
                                    ReelitColors.TextMuted
                                },
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Clear Logs",
                                color = if (debugLogs.isNotEmpty()) {
                                    ReelitColors.TextSecondary
                                } else {
                                    ReelitColors.TextMuted
                                },
                                fontSize = 12.sp
                            )
                        }
                    }

                    AnimatedVisibility(
                        visible = logsExpanded,
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically()
                    ) {
                        val logScrollState = rememberScrollState()

                        LaunchedEffect(debugLogs.size, logsExpanded, logScrollState.maxValue) {
                            if (logsExpanded && debugLogs.isNotEmpty() && logScrollState.maxValue != Int.MAX_VALUE) {
                                logScrollState.scrollTo(logScrollState.maxValue)
                            }
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                                .height(210.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFF08090D))
                                .padding(10.dp)
                        ) {
                            if (debugLogs.isEmpty()) {
                                Text(
                                    text = "No debug logs recorded yet.",
                                    color = ReelitColors.TextMuted,
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.align(Alignment.Center)
                                )
                            } else {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .verticalScroll(logScrollState),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    debugLogs.forEach { line ->
                                        val isErr = line.contains(" ERR ")
                                        Text(
                                            text = line,
                                            color = if (isErr) {
                                                ReelitColors.StatusErrorText
                                            } else {
                                                ReelitColors.TextSecondary
                                            },
                                            fontSize = 11.sp,
                                            lineHeight = 15.sp,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    actionLabel: String,
    actionEnabled: Boolean,
    onActionClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = ReelitColors.TextSecondary,
            modifier = Modifier.size(21.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = ReelitColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                color = ReelitColors.TextSecondary,
                fontSize = 12.sp
            )
        }
        OutlinedButton(
            onClick = onActionClick,
            enabled = actionEnabled,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, ReelitColors.GlassBorder),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = ReelitColors.TextPrimary,
                disabledContentColor = ReelitColors.TextMuted
            ),
            modifier = Modifier.height(34.dp)
        ) {
            Text(
                text = actionLabel,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

private fun formatCacheSizeMb(bytes: Long): String {
    if (bytes <= 0L) return "0.0 MB"
    val mb = bytes / (1024.0 * 1024.0)
    return String.format(Locale.US, "%.1f MB", mb)
}
