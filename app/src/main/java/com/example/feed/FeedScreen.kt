package com.example.feed

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.PeopleOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.common.EmptyStateCard
import com.example.common.ErrorBanner
import com.example.common.SaathAvatar
import com.example.common.SampleDataBadge
import com.example.models.MediaType
import com.example.models.SocialPost
import com.example.ui.theme.SaathGradients
import com.example.ui.theme.SaathNavy
import com.example.ui.theme.SunsetMagenta

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedScreen(
    viewModel: FeedViewModel,
    snackbarHostState: SnackbarHostState,
    onExploreMapClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var activeCommentPost by remember { mutableStateOf<SocialPost?>(null) }

    LaunchedEffect(state.statusMessage) {
        state.statusMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearStatusMessage()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.statusBars)
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "Feed",
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "Text-only updates around your city",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (state.usingSamplePosts) SampleDataBadge("SAMPLE DATA")
        }

        // Tabs: Friends | Explore Public
        PrimaryTabRow(
            selectedTabIndex = state.selectedTab.ordinal,
            containerColor = MaterialTheme.colorScheme.background
        ) {
            FeedTab.entries.forEach { tab ->
                Tab(
                    selected = tab == state.selectedTab,
                    onClick = { viewModel.selectTab(tab) },
                    text = { Text(tab.label, style = MaterialTheme.typography.titleSmall) },
                    modifier = Modifier.testTag("feed_tab_${tab.name.lowercase()}")
                )
            }
        }

        state.errorMessage?.let { msg ->
            ErrorBanner(
                message = msg,
                onDismiss = { viewModel.dismissError() },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
        }

        when (state.selectedTab) {
            FeedTab.FRIENDS -> {
                when {
                    state.isLoadingFriends && state.friendsPosts.isEmpty() -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator()
                        }
                    }
                    state.friendsError != null && state.friendsPosts.isEmpty() -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 20.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            ErrorBanner(
                                message = state.friendsError ?: "Could not load friends' posts.",
                                onDismiss = { viewModel.refreshFriendsFeed() }
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            OutlinedButton(
                                onClick = { viewModel.refreshFriendsFeed() },
                                modifier = Modifier.testTag("feed_friends_retry_button")
                            ) {
                                Text("Retry")
                            }
                        }
                    }
                    state.verifiedFriendIds.isEmpty() -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 20.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            EmptyStateCard(
                                icon = Icons.Rounded.PeopleOutline,
                                title = "No verified friends yet",
                                description = "Verified friendships unlock when you and another member mutually confirm a completed meetup. Explore nearby events or check Explore Public.",
                                actionLabel = "Explore Map",
                                onActionClick = onExploreMapClick
                            )
                        }
                    }
                    state.friendsPosts.isEmpty() -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 20.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            EmptyStateCard(
                                icon = Icons.Rounded.PeopleOutline,
                                title = "No posts from verified friends yet",
                                description = "Your verified friends haven't shared any public updates yet. Check back soon or browse Explore.",
                                actionLabel = "Browse Explore",
                                onActionClick = { viewModel.selectTab(FeedTab.EXPLORE) }
                            )
                        }
                    }
                    else -> {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("feed_friends_list"),
                            contentPadding = PaddingValues(top = 12.dp, bottom = 104.dp, start = 14.dp, end = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            items(state.friendsPosts, key = { "friend_${it.id}" }) { post ->
                                val isLiked = post.id in state.likedPostIds
                                val isSaved = post.id in state.savedPostIds
                                PostCard(
                                    post = post,
                                    liked = isLiked,
                                    saved = isSaved,
                                    likeBusy = post.id in state.busyLikeIds,
                                    bookmarkBusy = post.id in state.busyBookmarkIds,
                                    onLikeClick = { viewModel.toggleLike(post.id) },
                                    onCommentClick = { activeCommentPost = post },
                                    onShareClick = {
                                        val sendIntent = Intent().apply {
                                            action = Intent.ACTION_SEND
                                            putExtra(Intent.EXTRA_TEXT, "${post.authorName} on AirMate: ${post.caption}")
                                            type = "text/plain"
                                        }
                                        context.startActivity(Intent.createChooser(sendIntent, "Share AirMate post"))
                                    },
                                    onSaveClick = { viewModel.toggleSave(post.id) }
                                )
                            }
                        }
                    }
                }
            }
            FeedTab.EXPLORE -> {
                if (!state.isLoading && state.explorePosts.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 20.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        EmptyStateCard(
                            icon = Icons.Rounded.PeopleOutline,
                            title = "No public posts yet",
                            description = "Share the first text update from your city using Create → Text Post.",
                            actionLabel = "Explore Map",
                            onActionClick = onExploreMapClick
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(top = 12.dp, bottom = 104.dp, start = 14.dp, end = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        items(state.explorePosts, key = { it.id.ifBlank { it.authorUsername + it.caption.take(8) } }) { post ->
                            val isLiked = post.id in state.likedPostIds
                            val isSaved = post.id in state.savedPostIds
                            PostCard(
                                post = post,
                                liked = isLiked,
                                saved = isSaved,
                                likeBusy = post.id in state.busyLikeIds,
                                bookmarkBusy = post.id in state.busyBookmarkIds,
                                onLikeClick = { viewModel.toggleLike(post.id) },
                                onCommentClick = { activeCommentPost = post },
                                onShareClick = {
                                    val sendIntent = Intent().apply {
                                        action = Intent.ACTION_SEND
                                        putExtra(Intent.EXTRA_TEXT, "${post.authorName} on AirMate: ${post.caption}")
                                        type = "text/plain"
                                    }
                                    context.startActivity(Intent.createChooser(sendIntent, "Share AirMate post"))
                                },
                                onSaveClick = { viewModel.toggleSave(post.id) }
                            )
                        }
                        if (state.hasMorePosts) {
                            item(key = "feed_load_more") {
                                Box(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    OutlinedButton(
                                        enabled = !state.isLoadingMore,
                                        onClick = { viewModel.loadMorePosts() },
                                        modifier = Modifier.testTag("feed_load_more_button")
                                    ) {
                                        if (state.isLoadingMore) {
                                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                            Spacer(Modifier.width(8.dp))
                                            Text("Loading…")
                                        } else {
                                            Text("Load more posts")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            FeedTab.SAVED -> {
                if (state.savedEntries.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 20.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        EmptyStateCard(
                            icon = Icons.Outlined.BookmarkBorder,
                            title = "No saved posts yet",
                            description = "Tap the bookmark icon on any post in Explore to keep it here privately across restarts.",
                            actionLabel = "Browse Explore",
                            onActionClick = { viewModel.selectTab(FeedTab.EXPLORE) }
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().testTag("feed_saved_list"),
                        contentPadding = PaddingValues(top = 12.dp, bottom = 104.dp, start = 14.dp, end = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        items(state.savedEntries, key = { "saved_${it.postId}" }) { entry ->
                            val post = entry.post
                            if (post == null) {
                                Surface(
                                    shape = MaterialTheme.shapes.large,
                                    color = MaterialTheme.colorScheme.surface,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier.fillMaxWidth().testTag("saved_deleted_${entry.postId}")
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "Post no longer available",
                                                style = MaterialTheme.typography.titleSmall,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                            Text(
                                                text = "This post may have been removed or made private.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        TextButton(
                                            enabled = entry.postId !in state.busyBookmarkIds,
                                            onClick = { viewModel.removeDeletedBookmark(entry.postId) },
                                            modifier = Modifier.testTag("saved_remove_${entry.postId}")
                                        ) {
                                            Text("Remove")
                                        }
                                    }
                                }
                            } else {
                                val isLiked = post.id in state.likedPostIds
                                val isSaved = post.id in state.savedPostIds
                                PostCard(
                                    post = post,
                                    liked = isLiked,
                                    saved = isSaved,
                                    likeBusy = post.id in state.busyLikeIds,
                                    bookmarkBusy = post.id in state.busyBookmarkIds,
                                    onLikeClick = { viewModel.toggleLike(post.id) },
                                    onCommentClick = { activeCommentPost = post },
                                    onShareClick = {
                                        val sendIntent = Intent().apply {
                                            action = Intent.ACTION_SEND
                                            putExtra(Intent.EXTRA_TEXT, "${post.authorName} on AirMate: ${post.caption}")
                                            type = "text/plain"
                                        }
                                        context.startActivity(Intent.createChooser(sendIntent, "Share AirMate post"))
                                    },
                                    onSaveClick = { viewModel.toggleSave(post.id) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    activeCommentPost?.let { post ->
        ModalBottomSheet(onDismissRequest = { activeCommentPost = null }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp)
            ) {
                Text("Comments (${post.commentsCount})", style = MaterialTheme.typography.titleLarge)
                Spacer(modifier = Modifier.height(12.dp))
                EmptyStateCard(
                    icon = Icons.Outlined.ChatBubbleOutline,
                    title = "Event memories live inside events",
                    description = "Feed posts stay lightweight and text-only. Open any joined or hosted event to read and share text-based event memories."
                )
            }
        }
    }
}

@Composable
private fun PostCard(
    post: SocialPost,
    liked: Boolean,
    saved: Boolean,
    likeBusy: Boolean,
    bookmarkBusy: Boolean,
    onLikeClick: () -> Unit,
    onCommentClick: () -> Unit,
    onShareClick: () -> Unit,
    onSaveClick: () -> Unit
) {
    val displayLikes = post.likesCount.coerceAtLeast(0L)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SaathAvatar(
                    initials = post.authorName.take(2),
                    photoUrl = post.authorPhotoUrl,
                    size = 40.dp,
                    accentColor = Color(post.sampleAvatarColorHex)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = post.authorName,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (post.sampleData) SampleDataBadge("DEMO")
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "@${post.authorUsername} • ${FeedLogic.formatRelativePostTime(post)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (!post.locationLabel.isNullOrBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.LocationOn,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = post.locationLabel.substringBefore(" •"),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            // Media Surface (only for legacy PHOTO/VIDEO or sample preview posts; TEXT posts are text-first)
            if (post.mediaType != MediaType.TEXT.name || post.sampleImageRes != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(4f / 3f)
                        .background(SaathGradients.softHeader),
                    contentAlignment = Alignment.Center
                ) {
                    if (post.sampleImageRes != null) {
                        Image(
                            painter = painterResource(id = post.sampleImageRes),
                            contentDescription = post.caption,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.matchParentSize()
                        )
                    } else {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                imageVector = Icons.Rounded.Videocam,
                                contentDescription = "Media post",
                                tint = Color.White,
                                modifier = Modifier.size(44.dp)
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = if (post.mediaType == MediaType.VIDEO.name) "Video post" else "Photo post",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White
                            )
                        }
                    }

                    if (post.mediaType == MediaType.VIDEO.name) {
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                                .background(SaathNavy.copy(alpha = 0.68f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = "Video preview",
                                tint = Color.White,
                                modifier = Modifier.size(34.dp)
                            )
                        }
                        Surface(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(10.dp),
                            shape = RoundedCornerShape(999.dp),
                            color = SaathNavy.copy(alpha = 0.78f)
                        ) {
                            Text(
                                text = "VIDEO PREVIEW",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            } else {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                ) {
                    Text(
                        text = post.caption,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }

            // Action Row: Like / Comment / Share / Save
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    enabled = !likeBusy,
                    onClick = onLikeClick,
                    modifier = Modifier.testTag("like_button_${post.id}")
                ) {
                    Icon(
                        imageVector = if (liked) Icons.Rounded.Favorite else Icons.Outlined.FavoriteBorder,
                        contentDescription = if (liked) "Unlike post" else "Like post",
                        tint = if (liked) SunsetMagenta else MaterialTheme.colorScheme.onSurface
                    )
                }
                IconButton(onClick = onCommentClick, modifier = Modifier.testTag("comment_button_${post.id}")) {
                    Icon(
                        imageVector = Icons.Outlined.ChatBubbleOutline,
                        contentDescription = "Comments",
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
                IconButton(onClick = onShareClick, modifier = Modifier.testTag("share_button_${post.id}")) {
                    Icon(
                        imageVector = Icons.Outlined.Share,
                        contentDescription = "Share post",
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                IconButton(
                    enabled = !bookmarkBusy,
                    onClick = onSaveClick,
                    modifier = Modifier.testTag("save_button_${post.id}")
                ) {
                    Icon(
                        imageVector = if (saved) Icons.Rounded.Bookmark else Icons.Outlined.BookmarkBorder,
                        contentDescription = if (saved) "Unsave post" else "Save post",
                        tint = if (saved) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            // Likes + Caption
            Column(modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp)) {
                Text(
                    text = "$displayLikes likes",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (post.mediaType != MediaType.TEXT.name || post.sampleImageRes != null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = buildAnnotatedString {
                            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                                append(post.authorUsername)
                                append(" ")
                            }
                            append(post.caption)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                if (post.commentsCount > 0) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "View all ${post.commentsCount} comments",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
