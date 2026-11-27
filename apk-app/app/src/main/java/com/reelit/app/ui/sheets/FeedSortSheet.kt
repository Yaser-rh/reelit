package com.reelit.app.ui.sheets

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.reelit.app.data.FeedTarget
import com.reelit.app.data.FeedType
import com.reelit.app.data.ReelitFormatters
import com.reelit.app.data.SortOption
import com.reelit.app.data.SubredditResult
import com.reelit.app.data.TimeFilter
import com.reelit.app.ui.theme.ReelitColors

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FeedSortSheet(
    currentTarget: FeedTarget,
    currentSort: SortOption,
    currentTimeFilter: TimeFilter,
    isTargetJoined: Boolean,
    isAuthenticated: Boolean,
    recentSubreddits: List<String>,
    searchQuery: String,
    searchResults: List<SubredditResult>,
    isSearching: Boolean,
    onSearchQueryChange: (String) -> Unit,
    onSelectFeed: (FeedTarget) -> Unit,
    onSelectSort: (SortOption, TimeFilter?) -> Unit,
    onToggleJoinCurrentTarget: () -> Unit,
    onRemoveRecent: (String) -> Unit,
    onClearRecents: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showTimeFilters by remember(currentTarget, currentSort) {
        mutableStateOf(currentSort == SortOption.TOP)
    }

    val isHomeActive = currentTarget.type == FeedType.HOME
    val isPopularActive = currentTarget.type == FeedType.SUBREDDIT &&
        currentTarget.cleanValue.equals("popular", ignoreCase = true)
    val isAllActive = currentTarget.type == FeedType.SUBREDDIT &&
        currentTarget.cleanValue.equals("all", ignoreCase = true)

    val canShowJoinFollow = when (currentTarget.type) {
        FeedType.HOME -> false
        FeedType.SUBREDDIT -> currentTarget.cleanValue.isNotBlank() && !isPopularActive && !isAllActive
        FeedType.USER -> currentTarget.cleanValue.isNotBlank()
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
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
        ) {
            // Sheet Title Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = currentTarget.displayTitle,
                        color = ReelitColors.TextPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = buildString {
                            append("Sorted by ${currentSort.label}")
                            if (currentSort == SortOption.TOP) {
                                append(" · ${currentTimeFilter.label}")
                            }
                        },
                        color = ReelitColors.TextSecondary,
                        fontSize = 12.sp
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

            Spacer(modifier = Modifier.height(12.dp))

            // Feeds Section
            SectionLabel(text = "FEEDS")
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FeedQuickPill(
                    label = "Home",
                    icon = Icons.Rounded.Home,
                    selected = isHomeActive,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onSelectFeed(FeedTarget.HOME)
                        onDismiss()
                    }
                )
                FeedQuickPill(
                    label = "r/Popular",
                    icon = Icons.Rounded.LocalFireDepartment,
                    selected = isPopularActive,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onSelectFeed(FeedTarget.POPULAR)
                        onDismiss()
                    }
                )
                FeedQuickPill(
                    label = "r/All",
                    icon = Icons.Rounded.Public,
                    selected = isAllActive,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onSelectFeed(FeedTarget.ALL)
                        onDismiss()
                    }
                )
            }

            // Contextual Join / Follow Button
            if (canShowJoinFollow) {
                Spacer(modifier = Modifier.height(12.dp))
                val label = when (currentTarget.type) {
                    FeedType.SUBREDDIT -> if (isTargetJoined) {
                        "Joined ✓"
                    } else {
                        "+ Join r/${currentTarget.cleanValue}"
                    }
                    FeedType.USER -> if (isTargetJoined) {
                        "Following ✓"
                    } else {
                        "+ Follow u/${currentTarget.cleanValue}"
                    }
                    FeedType.HOME -> ""
                }
                val bgColor = if (isTargetJoined) ReelitColors.JoinedBg else ReelitColors.OrangeBadgeBg
                val borderColor = if (isTargetJoined) ReelitColors.JoinedBorder else ReelitColors.OrangeBadgeBorder
                val textColor = if (isTargetJoined) ReelitColors.StatusConnectedText else ReelitColors.OrangeBadgeText

                Surface(
                    onClick = onToggleJoinCurrentTarget,
                    shape = RoundedCornerShape(12.dp),
                    color = bgColor,
                    border = BorderStroke(1.dp, borderColor),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = label,
                            color = textColor,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (!isAuthenticated) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Sign in to sync",
                                color = ReelitColors.TextMuted,
                                fontSize = 11.sp
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Live Subreddit Search
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                modifier = Modifier.fillMaxWidth(),
                placeholder = {
                    Text(
                        text = "Search subreddits or u/user...",
                        color = ReelitColors.TextMuted,
                        fontSize = 14.sp
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = ReelitColors.TextSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                },
                trailingIcon = {
                    when {
                        isSearching -> {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = ReelitColors.Orange
                            )
                        }
                        searchQuery.isNotEmpty() -> {
                            IconButton(
                                onClick = { onSearchQueryChange("") },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Clear search",
                                    tint = ReelitColors.TextSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = {
                        val (isUserQuery, cleaned) = parseDirectFeedQuery(searchQuery)
                        if (cleaned.isNotBlank()) {
                            onSelectFeed(
                                if (isUserQuery) {
                                    FeedTarget.user(cleaned)
                                } else {
                                    FeedTarget.subreddit(cleaned)
                                }
                            )
                            onDismiss()
                        }
                    }
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = ReelitColors.Orange,
                    unfocusedBorderColor = ReelitColors.GlassBorder,
                    focusedContainerColor = ReelitColors.GlassButtonBg,
                    unfocusedContainerColor = ReelitColors.GlassButtonBg,
                    focusedTextColor = ReelitColors.TextPrimary,
                    unfocusedTextColor = ReelitColors.TextPrimary,
                    cursorColor = ReelitColors.Orange
                )
            )

            // Search Results List
            if (searchQuery.isNotBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
                val (isUserQuery, cleanedQuery) = parseDirectFeedQuery(searchQuery)

                if (isSearching && searchResults.isEmpty() && !isUserQuery) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = ReelitColors.Orange
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = "Searching subreddits...",
                            color = ReelitColors.TextSecondary,
                            fontSize = 13.sp
                        )
                    }
                } else if (!isUserQuery && searchResults.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = ReelitColors.GlassButtonBg,
                        border = BorderStroke(1.dp, ReelitColors.GlassBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            searchResults.forEachIndexed { index, result ->
                                SubredditResultRow(
                                    result = result,
                                    onClick = {
                                        onSelectFeed(FeedTarget.subreddit(result.displayName))
                                        onDismiss()
                                    }
                                )
                                if (index < searchResults.lastIndex) {
                                    HorizontalDivider(
                                        color = ReelitColors.GlassBorder,
                                        thickness = 0.5.dp
                                    )
                                }
                            }
                        }
                    }
                } else if (cleanedQuery.isNotBlank()) {
                    val prefix = if (isUserQuery) "u/" else "r/"
                    Surface(
                        onClick = {
                            onSelectFeed(
                                if (isUserQuery) {
                                    FeedTarget.user(cleanedQuery)
                                } else {
                                    FeedTarget.subreddit(cleanedQuery)
                                }
                            )
                            onDismiss()
                        },
                        shape = RoundedCornerShape(12.dp),
                        color = ReelitColors.GlassButtonBg,
                        border = BorderStroke(1.dp, ReelitColors.GlassBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(ReelitColors.Orange),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = prefix,
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Text(
                                text = "Open $prefix$cleanedQuery",
                                color = ReelitColors.TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }

            // Recent Subreddits Section
            if (recentSubreddits.isNotEmpty() && searchQuery.isBlank()) {
                Spacer(modifier = Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    SectionLabel(text = "RECENT")
                    TextButton(
                        onClick = onClearRecents,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(28.dp)
                    ) {
                        Text(
                            text = "Clear",
                            color = ReelitColors.TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    recentSubreddits.forEach { sub ->
                        val cleanSub = sub.trim().replace(Regex("^/?r/", RegexOption.IGNORE_CASE), "").trim('/')
                        val isSelected = currentTarget.type == FeedType.SUBREDDIT &&
                            currentTarget.cleanValue.equals(cleanSub, ignoreCase = true)
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = if (isSelected) ReelitColors.OrangeBadgeBg else ReelitColors.GlassButtonBg,
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) ReelitColors.OrangeBadgeBorder else ReelitColors.GlassBorder
                            )
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clickable {
                                        onSelectFeed(FeedTarget.subreddit(cleanSub))
                                        onDismiss()
                                    }
                                    .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)
                            ) {
                                Text(
                                    text = "r/$cleanSub",
                                    color = if (isSelected) ReelitColors.OrangeBadgeText else ReelitColors.TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Box(
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clip(CircleShape)
                                        .clickable { onRemoveRecent(sub) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Remove r/$cleanSub",
                                        tint = ReelitColors.TextMuted,
                                        modifier = Modifier.size(13.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))
            HorizontalDivider(color = ReelitColors.GlassBorder, thickness = 0.5.dp)
            Spacer(modifier = Modifier.height(14.dp))

            // Sort Options
            SectionLabel(text = "SORT BY")
            Spacer(modifier = Modifier.height(8.dp))

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                currentTarget.allowedSorts.forEach { sort ->
                    val isSelected = sort == currentSort
                    val isTop = sort == SortOption.TOP

                    Surface(
                        onClick = {
                            if (isTop) {
                                showTimeFilters = !showTimeFilters
                            } else {
                                onSelectSort(sort, null)
                                onDismiss()
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        color = if (isSelected) ReelitColors.OrangeBadgeBg else Color.Transparent,
                        border = if (isSelected) {
                            BorderStroke(1.dp, ReelitColors.OrangeBadgeBorder)
                        } else {
                            null
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(
                                    imageVector = sortIcon(sort),
                                    contentDescription = null,
                                    tint = if (isSelected) ReelitColors.Orange else ReelitColors.TextSecondary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = sort.label,
                                    color = if (isSelected) ReelitColors.TextPrimary else ReelitColors.TextSecondary,
                                    fontSize = 15.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                                )
                                if (isTop && isSelected) {
                                    Text(
                                        text = currentTimeFilter.label,
                                        color = ReelitColors.OrangeBadgeText,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                            if (isTop) {
                                Icon(
                                    imageVector = if (showTimeFilters) {
                                        Icons.Rounded.KeyboardArrowUp
                                    } else {
                                        Icons.Rounded.KeyboardArrowDown
                                    },
                                    contentDescription = null,
                                    tint = if (isSelected) ReelitColors.Orange else ReelitColors.TextMuted,
                                    modifier = Modifier.size(20.dp)
                                )
                            } else if (isSelected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = "Selected",
                                    tint = ReelitColors.Orange,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }

                    if (isTop) {
                        AnimatedVisibility(
                            visible = showTimeFilters,
                            enter = fadeIn() + expandVertically(),
                            exit = fadeOut() + shrinkVertically()
                        ) {
                            FlowRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                TimeFilter.entries.forEach { tf ->
                                    val tfSelected = currentSort == SortOption.TOP && tf == currentTimeFilter
                                    Surface(
                                        onClick = {
                                            onSelectSort(SortOption.TOP, tf)
                                            onDismiss()
                                        },
                                        shape = RoundedCornerShape(20.dp),
                                        color = if (tfSelected) {
                                            ReelitColors.OrangeBadgeBg
                                        } else {
                                            ReelitColors.GlassButtonBg
                                        },
                                        border = BorderStroke(
                                            1.dp,
                                            if (tfSelected) {
                                                ReelitColors.OrangeBadgeBorder
                                            } else {
                                                ReelitColors.GlassBorder
                                            }
                                        )
                                    ) {
                                        Text(
                                            text = tf.label,
                                            color = if (tfSelected) {
                                                ReelitColors.OrangeBadgeText
                                            } else {
                                                ReelitColors.TextSecondary
                                            },
                                            fontSize = 12.sp,
                                            fontWeight = if (tfSelected) FontWeight.SemiBold else FontWeight.Medium,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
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
private fun SectionLabel(text: String) {
    Text(
        text = text,
        color = ReelitColors.TextMuted,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 1.sp
    )
}

@Composable
private fun FeedQuickPill(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (selected) ReelitColors.OrangeBadgeBg else ReelitColors.GlassButtonBg,
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) ReelitColors.OrangeBadgeBorder else ReelitColors.GlassBorder
        ),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) ReelitColors.Orange else ReelitColors.TextSecondary,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                color = if (selected) ReelitColors.TextPrimary else ReelitColors.TextSecondary,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SubredditResultRow(
    result: SubredditResult,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(ReelitColors.Orange),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "r/",
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
            if (!result.iconUrl.isNullOrBlank()) {
                AsyncImage(
                    model = result.iconUrl,
                    contentDescription = result.displayNamePrefixed,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                )
            }
        }

        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = result.displayNamePrefixed.ifBlank { "r/${result.displayName}" },
                    color = ReelitColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (result.over18) {
                    Text(
                        text = "18+",
                        color = ReelitColors.NsfwText,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(ReelitColors.NsfwBg)
                            .border(0.5.dp, ReelitColors.NsfwBorder, RoundedCornerShape(4.dp))
                            .padding(horizontal = 5.dp, vertical = 1.dp)
                    )
                }
            }

            val subsText = ReelitFormatters.formatSubscribers(result.subscribers)
            if (subsText.isNotEmpty()) {
                Text(
                    text = subsText,
                    color = ReelitColors.TextMuted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

private fun sortIcon(sort: SortOption): ImageVector = when (sort) {
    SortOption.BEST -> Icons.Rounded.AutoAwesome
    SortOption.HOT -> Icons.Rounded.LocalFireDepartment
    SortOption.NEW -> Icons.Rounded.Schedule
    SortOption.TOP -> Icons.Rounded.EmojiEvents
    SortOption.RISING -> Icons.AutoMirrored.Rounded.TrendingUp
}

private fun parseDirectFeedQuery(rawQuery: String): Pair<Boolean, String> {
    val trimmed = rawQuery.trim()
    val isUserQuery = trimmed.startsWith("u/", ignoreCase = true) ||
        trimmed.startsWith("/u/", ignoreCase = true)
    val cleaned = if (isUserQuery) {
        trimmed.replace(Regex("^/?u/", RegexOption.IGNORE_CASE), "").trim('/')
    } else {
        trimmed.replace(Regex("^/?r/", RegexOption.IGNORE_CASE), "").trim('/')
    }
    return isUserQuery to cleaned
}
