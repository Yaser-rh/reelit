package com.reelit.app.ui.sheets

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reelit.app.data.CommentNode
import com.reelit.app.data.ReelItem
import com.reelit.app.data.ReelitFormatters
import com.reelit.app.ui.theme.ReelitColors

private const val MAX_VISUAL_DEPTH = 5
private val QUOTE_PREFIX_REGEX = Regex("^\\s*(?:>\\s?)+")
private val INLINE_MARKDOWN_REGEX = Regex(
    """`([^`\n]+)`|\[([^\]\n]+)]\(([^)\s]+)\)|\*\*\*(?!\s)(.+?)(?<!\s)\*\*\*|\*\*(?!\s)(.+?)(?<!\s)\*\*|~~([^~\n]+)~~|(?<!\*)\*(?!\s)([^*\n]+?)(?<!\s)\*(?!\*)"""
)

private data class FlattenedComment(
    val node: CommentNode,
    val isCollapsed: Boolean,
    val hiddenReplyCount: Int
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommentsSheet(
    item: ReelItem,
    comments: List<CommentNode>,
    isLoading: Boolean,
    error: String?,
    onRetry: () -> Unit,
    onOpenAuthor: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val collapsedIds = remember(item.id) { mutableStateMapOf<String, Boolean>() }

    val flattenedComments = buildList {
        flattenCommentTree(
            nodes = comments,
            collapsedIds = collapsedIds,
            seenIds = HashSet(),
            out = this
        )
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
                .fillMaxHeight(0.92f)
                .navigationBarsPadding()
        ) {
            // Post Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.title.ifBlank { "Comments" },
                        color = ReelitColors.TextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = 21.sp
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "r/${item.subreddit} · u/${item.author} · ${ReelitFormatters.formatCount(item.numComments)} comments",
                        color = ReelitColors.TextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close comments",
                        tint = ReelitColors.TextSecondary
                    )
                }
            }

            HorizontalDivider(color = ReelitColors.GlassBorder, thickness = 0.5.dp)

            // Content Body
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                when {
                    isLoading && comments.isEmpty() -> {
                        Column(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            CircularProgressIndicator(
                                color = ReelitColors.Orange,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(32.dp)
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = "Loading comments...",
                                color = ReelitColors.TextSecondary,
                                fontSize = 13.sp
                            )
                        }
                    }

                    error != null && comments.isEmpty() -> {
                        Column(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(horizontal = 32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = ReelitColors.StatusErrorText,
                                modifier = Modifier.size(36.dp)
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = error,
                                color = ReelitColors.StatusErrorText,
                                fontSize = 14.sp,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Button(
                                onClick = onRetry,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = ReelitColors.Orange,
                                    contentColor = Color.White
                                ),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text(
                                    text = "Retry",
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }

                    !isLoading && comments.isEmpty() -> {
                        Column(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ChatBubbleOutline,
                                contentDescription = null,
                                tint = ReelitColors.TextMuted,
                                modifier = Modifier.size(34.dp)
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "No comments yet",
                                color = ReelitColors.TextSecondary,
                                fontSize = 14.sp
                            )
                        }
                    }

                    else -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(vertical = 8.dp)
                        ) {
                            items(
                                items = flattenedComments,
                                key = { it.node.id }
                            ) { entry ->
                                CommentItemRow(
                                    entry = entry,
                                    onToggleCollapse = {
                                        collapsedIds[entry.node.id] = !entry.isCollapsed
                                    },
                                    onOpenAuthor = onOpenAuthor
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CommentItemRow(
    entry: FlattenedComment,
    onToggleCollapse: () -> Unit,
    onOpenAuthor: (String) -> Unit
) {
    val node = entry.node
    val visualDepth = node.depth.coerceIn(0, MAX_VISUAL_DEPTH)
    val isMod = node.distinguished.equals("moderator", ignoreCase = true)
    val isNavigableAuthor = node.author.isNotBlank() &&
        !node.author.equals("[deleted]", ignoreCase = true) &&
        !node.author.equals("[removed]", ignoreCase = true)

    val authorColor = when {
        node.isSubmitter -> ReelitColors.CreatorText
        isMod -> ReelitColors.StatusConnectedText
        else -> ReelitColors.TextPrimary
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .padding(end = 16.dp)
        ) {
            // Left thread guide lines for nested replies
            Spacer(modifier = Modifier.width(16.dp))
            for (level in 0 until visualDepth) {
                Box(
                    modifier = Modifier
                        .width(12.dp)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Box(
                        modifier = Modifier
                            .width(1.5.dp)
                            .fillMaxHeight()
                            .background(
                                if (level == visualDepth - 1) {
                                    ReelitColors.TextMuted.copy(alpha = 0.4f)
                                } else {
                                    ReelitColors.GlassBorder
                                }
                            )
                    )
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 8.dp)
            ) {
                // Comment Header (tap to collapse/expand thread)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onToggleCollapse)
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = if (isNavigableAuthor) "u/${node.author}" else node.author,
                        color = authorColor,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .then(
                                if (isNavigableAuthor) {
                                    Modifier.clickable { onOpenAuthor(node.author) }
                                } else {
                                    Modifier
                                }
                            )
                    )

                    if (node.isSubmitter) {
                        CommentBadgePill(
                            text = "OP",
                            bgColor = ReelitColors.OrangeBadgeBg,
                            borderColor = ReelitColors.OrangeBadgeBorder,
                            textColor = ReelitColors.OrangeBadgeText
                        )
                    }

                    if (isMod) {
                        CommentBadgePill(
                            text = "MOD",
                            bgColor = ReelitColors.JoinedBg,
                            borderColor = ReelitColors.JoinedBorder,
                            textColor = ReelitColors.StatusConnectedText
                        )
                    }

                    val relTime = ReelitFormatters.formatRelativeTime(node.createdUtc)
                    if (relTime.isNotEmpty()) {
                        Text(
                            text = "· $relTime",
                            color = ReelitColors.TextMuted,
                            fontSize = 12.sp
                        )
                    }

                    if (!node.scoreHidden) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ArrowUpward,
                                contentDescription = null,
                                tint = ReelitColors.TextMuted,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = ReelitFormatters.formatCount(node.score),
                                color = ReelitColors.TextSecondary,
                                fontSize = 12.sp
                            )
                        }
                    }

                    if (entry.isCollapsed) {
                        val collapsedText = if (entry.hiddenReplyCount > 0) {
                            val noun = if (entry.hiddenReplyCount == 1) "reply" else "replies"
                            "(+${entry.hiddenReplyCount} $noun)"
                        } else {
                            "(collapsed)"
                        }
                        Text(
                            text = collapsedText,
                            color = ReelitColors.OrangeBadgeText,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                // Comment Body
                if (!entry.isCollapsed) {
                    if (!node.authorFlairText.isNullOrBlank()) {
                        Text(
                            text = node.authorFlairText.trim(),
                            color = ReelitColors.TextMuted,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }

                    if (node.body.isNotBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        val formattedBody = remember(node.id, node.body) {
                            renderCommentMarkdown(node.body)
                        }
                        Text(
                            text = formattedBody,
                            color = ReelitColors.TextPrimary.copy(alpha = 0.92f),
                            fontSize = 14.sp,
                            lineHeight = 20.sp
                        )
                    }
                }
            }
        }

        if (visualDepth == 0) {
            HorizontalDivider(
                color = ReelitColors.GlassBorder.copy(alpha = 0.5f),
                thickness = 0.5.dp,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
        }
    }
}

@Composable
private fun CommentBadgePill(
    text: String,
    bgColor: Color,
    borderColor: Color,
    textColor: Color
) {
    Text(
        text = text,
        color = textColor,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(bgColor)
            .border(0.5.dp, borderColor, RoundedCornerShape(4.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp)
    )
}

private fun flattenCommentTree(
    nodes: List<CommentNode>,
    collapsedIds: Map<String, Boolean>,
    seenIds: MutableSet<String>,
    out: MutableList<FlattenedComment>
) {
    for (node in nodes) {
        if (!seenIds.add(node.id)) continue
        val isCollapsed = collapsedIds[node.id] == true
        val hiddenCount = if (isCollapsed) countAllReplies(node) else 0
        out.add(
            FlattenedComment(
                node = node,
                isCollapsed = isCollapsed,
                hiddenReplyCount = hiddenCount
            )
        )
        if (!isCollapsed && node.replies.isNotEmpty()) {
            flattenCommentTree(
                nodes = node.replies,
                collapsedIds = collapsedIds,
                seenIds = seenIds,
                out = out
            )
        }
    }
}

private fun countAllReplies(node: CommentNode): Int {
    var total = 0
    for (reply in node.replies) {
        total += 1 + countAllReplies(reply)
    }
    return total
}

private fun renderCommentMarkdown(raw: String): AnnotatedString = buildAnnotatedString {
    val normalized = raw.replace("\r\n", "\n").trim()
    val lines = normalized.split('\n')
    lines.forEachIndexed { index, line ->
        if (index > 0) append('\n')
        val quoteMatch = QUOTE_PREFIX_REGEX.find(line)
        if (quoteMatch != null) {
            val quoteBody = line.substring(quoteMatch.range.last + 1)
            withStyle(SpanStyle(color = ReelitColors.OrangeBadgeText)) {
                append("▎ ")
            }
            withStyle(
                SpanStyle(
                    color = ReelitColors.TextSecondary,
                    fontStyle = FontStyle.Italic
                )
            ) {
                appendInlineMarkdown(quoteBody)
            }
        } else {
            appendInlineMarkdown(line)
        }
    }
}

private fun AnnotatedString.Builder.appendInlineMarkdown(
    text: String,
    depth: Int = 0
) {
    if (depth >= 3 || text.isEmpty()) {
        append(text)
        return
    }
    var cursor = 0
    for (match in INLINE_MARKDOWN_REGEX.findAll(text)) {
        if (match.range.first > cursor) {
            append(text.substring(cursor, match.range.first))
        }
        val code = match.groups[1]?.value
        val linkText = match.groups[2]?.value
        val boldItalic = match.groups[4]?.value
        val bold = match.groups[5]?.value
        val strike = match.groups[6]?.value
        val italic = match.groups[7]?.value

        when {
            code != null -> {
                withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        background = ReelitColors.GlassBg,
                        color = ReelitColors.TextPrimary
                    )
                ) {
                    append(code)
                }
            }
            linkText != null -> {
                withStyle(
                    SpanStyle(
                        color = ReelitColors.DownloadBlue,
                        textDecoration = TextDecoration.Underline
                    )
                ) {
                    appendInlineMarkdown(linkText, depth + 1)
                }
            }
            boldItalic != null -> {
                withStyle(
                    SpanStyle(
                        fontWeight = FontWeight.Bold,
                        fontStyle = FontStyle.Italic
                    )
                ) {
                    appendInlineMarkdown(boldItalic, depth + 1)
                }
            }
            bold != null -> {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                    appendInlineMarkdown(bold, depth + 1)
                }
            }
            strike != null -> {
                withStyle(
                    SpanStyle(
                        textDecoration = TextDecoration.LineThrough,
                        color = ReelitColors.TextMuted
                    )
                ) {
                    appendInlineMarkdown(strike, depth + 1)
                }
            }
            italic != null -> {
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    appendInlineMarkdown(italic, depth + 1)
                }
            }
            else -> append(match.value)
        }
        cursor = match.range.last + 1
    }
    if (cursor < text.length) {
        append(text.substring(cursor))
    }
}
