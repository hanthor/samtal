package dev.send.matrix

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.PermMedia
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Details shows this many of the newest photos and videos: two rows. */
private const val RECENT_PHOTOS = 2 * MEDIA_COLUMNS

/** What Details and its photo, file and link tabs show, while the conversation's [SharedContent] is open. */
@Stable
internal class SharedContentHolder(initial: SharedContentState) {
    var state by mutableStateOf(initial)
    var content by mutableStateOf<SharedContent?>(null)
    /** Why it couldn't be opened. */
    var failure by mutableStateOf<String?>(null)
    var attempt by mutableIntStateOf(0)

    fun retry() {
        failure = null
        attempt++
    }
}

/**
 * Opens a conversation's shared content while [active], and closes it after. Until it is there, and without [open]
 * (fixtures), it shows what the [loaded] messages have.
 */
@Composable
internal fun rememberSharedContent(active: Boolean, loaded: List<MatrixMessage>, open: (suspend () -> SharedContent)?): SharedContentHolder {
    val holder = remember(open) { SharedContentHolder(SharedContentState(emptyList(), open == null)) }
    LaunchedEffect(holder, active, if (open == null) loaded else null) {
        if (active && holder.content == null) holder.state = SharedContentState.of(loaded, open == null)
    }
    if (open != null) LaunchedEffect(holder, active, holder.attempt) {
        if (!active) return@LaunchedEffect
        var opened: SharedContent? = null
        try {
            // Not to be interrupted half way: what was opened has to be closed.
            withContext(NonCancellable) { opened = open() }
            val content = checkNotNull(opened)
            holder.content = content
            content.state.collect { holder.state = it }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            holder.failure = failure.message ?: str(R.string.older_messages_couldnt_be_looked_through)
        } finally {
            holder.content = null
            opened?.close()
        }
    }
    return holder
}

/** Details' card: the newest photos and videos, and See all for the rest, the files and the links. */
@Composable
internal fun SharedContentCard(shared: SharedContentHolder, loadMedia: MediaLoader, onSeeAll: () -> Unit, onOpen: (MatrixMessage) -> Unit) {
    var looking by remember { mutableStateOf(false) }
    // One look back is enough here; See all goes on from there.
    LaunchedEffect(shared.content) {
        val content = shared.content ?: return@LaunchedEffect
        if (content.state.value.photos.size >= RECENT_PHOTOS || content.state.value.complete) return@LaunchedEffect
        looking = true
        try {
            content.more(SharedKind.Photos)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // Offline: what is on this device stays; See all says so and offers to try again.
            android.util.Log.w("SharedContent", "Older messages not looked through", failure)
        } finally {
            looking = false
        }
    }
    val photos = shared.state.photos.take(RECENT_PHOTOS)
    SettingsGroup {
        row {
            Column(Modifier.fillMaxWidth()) {
                SettingsRow(
                    str(R.string.photos_files_and_links),
                    if (photos.isEmpty()) (if (looking) str(R.string.looking_through_older_messages) else str(R.string.no_recent_photos)) else null,
                    icon = Icons.Outlined.PermMedia,
                    onClick = onSeeAll,
                    trailing = { Text(str(R.string.see_all), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) },
                )
                if (photos.isNotEmpty()) Column(
                    Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(MEDIA_GAP),
                ) {
                    photos.chunked(MEDIA_COLUMNS).forEach { line ->
                        Row(horizontalArrangement = Arrangement.spacedBy(MEDIA_GAP)) {
                            line.forEach { message ->
                                MediaTile(checkNotNull(message.attachment), loadMedia, Modifier.weight(1f).aspectRatio(1f).clickable { onOpen(message) })
                            }
                            repeat(MEDIA_COLUMNS - line.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
}

/** Details → See all: tabs for photos and videos, files, and links, newest first, looking further back while scrolling. */
@Composable
internal fun SharedContentScreen(
    shared: SharedContentHolder,
    nameOf: (MatrixMessage) -> String,
    loadMedia: MediaLoader,
    /** A photo or video in the viewer, a file in the app for it. */
    onOpen: (MatrixMessage) -> Unit,
    onShowInConversation: (MatrixMessage) -> Unit,
    onBack: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState { SharedKind.entries.size }
    val leaving = rememberPredictiveBack(onBack = onBack)
    Scaffold(
        modifier = Modifier.predictiveBack(leaving),
        containerColor = colors.surfaceContainer,
        topBar = {
            Column {
                ListScreenTopBar(str(R.string.photos_files_and_links), onBack)
                PrimaryTabRow(selectedTabIndex = pager.currentPage, containerColor = colors.surfaceContainer) {
                    SharedKind.entries.forEach { kind ->
                        Tab(
                            selected = pager.currentPage == kind.ordinal,
                            onClick = { scope.launch { pager.animateScrollToPage(kind.ordinal) } },
                            unselectedContentColor = colors.onSurfaceVariant,
                            text = { Text(kind.label, maxLines = 1) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        Surface(modifier = Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()), color = colors.surface) {
            HorizontalPager(pager) { page ->
                SharedPage(SharedKind.entries[page], shared, nameOf, loadMedia, onOpen, onShowInConversation, sheetContentPadding(padding, top = 0.dp, bottom = 16.dp))
            }
        }
    }
}

@Composable
private fun SharedPage(
    kind: SharedKind,
    shared: SharedContentHolder,
    nameOf: (MatrixMessage) -> String,
    loadMedia: MediaLoader,
    onOpen: (MatrixMessage) -> Unit,
    onShowInConversation: (MatrixMessage) -> Unit,
    contentPadding: PaddingValues,
) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val state = shared.state
    val list = rememberLazyGridState()
    var error by remember { mutableStateOf<String?>(null) }
    /** Looked through many messages without finding anything: goes on when asked, not by itself. */
    var paused by remember { mutableStateOf(false) }
    val nearEnd by remember(list) {
        derivedStateOf { list.layoutInfo.let { (it.visibleItemsInfo.lastOrNull()?.index ?: 0) >= it.totalItemsCount - 1 - 2 * MEDIA_COLUMNS } }
    }
    // Complete, and then not: the list began again.
    LaunchedEffect(shared.content, kind, paused, error, state.complete) {
        val content = shared.content ?: return@LaunchedEffect
        if (paused || error != null) return@LaunchedEffect
        while (!content.state.value.complete) {
            snapshotFlow { nearEnd }.first { it }
            val before = content.state.value.count(kind)
            try {
                content.more(kind)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message ?: str(R.string.older_messages_couldnt_be_looked_through)
                return@LaunchedEffect
            }
            if (content.state.value.count(kind) <= before && !content.state.value.complete) {
                paused = true
                return@LaunchedEffect
            }
            // Laid out before asking again whether the end is near.
            repeat(2) { withFrameNanos {} }
        }
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(if (kind == SharedKind.Photos) MEDIA_COLUMNS else 1),
        state = list,
        modifier = Modifier.fillMaxSize().testTag(if (kind == SharedKind.Photos) MEDIA_GRID_TAG else "shared${kind.name}"),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(MEDIA_GAP),
        verticalArrangement = Arrangement.spacedBy(if (kind == SharedKind.Photos) MEDIA_GAP else 0.dp),
    ) {
        when (kind) {
            SharedKind.Photos -> items(state.photos, key = { it.id }) { message ->
                MediaTile(checkNotNull(message.attachment), loadMedia, Modifier.fillMaxWidth().aspectRatio(1f).clickable { onOpen(message) }, rounded = false)
            }
            SharedKind.Files -> items(state.files, key = { it.id }) { message ->
                val file = checkNotNull(message.attachment)
                SharedRow(
                    if (file.kind == AttachmentKind.Audio) Icons.Filled.GraphicEq else Icons.AutoMirrored.Outlined.InsertDriveFile,
                    file.filename,
                    listOfNotNull(file.sizeBytes?.let { Formatter.formatShortFileSize(context, it) }, nameOf(message), conversationTimestamp(context, message.timestampMillis)).joinToString(" · "),
                    onClick = { onOpen(message) },
                    onShowInConversation = { onShowInConversation(message) },
                )
            }
            SharedKind.Links -> items(state.links, key = { "${it.message.id} ${it.index}" }) { link ->
                SharedRow(
                    Icons.Outlined.Link,
                    link.url.removePrefix("https://").removePrefix("http://").removeSuffix("/"),
                    listOf(nameOf(link.message), conversationTimestamp(context, link.message.timestampMillis)).joinToString(" · "),
                    onClick = { runCatching { uriHandler.openUri(link.url) } },
                    onShowInConversation = { onShowInConversation(link.message) },
                )
            }
        }
        item(key = "end", span = { GridItemSpan(maxLineSpan) }) {
            val problem = shared.failure ?: error
            Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                when {
                    problem != null -> {
                        Text(problem, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                        TextButton(onClick = { if (shared.failure != null) shared.retry() else error = null }) { Text(str(R.string.try_again)) }
                    }
                    state.complete -> if (state.count(kind) == 0) EmptyListText(
                        when (kind) {
                            SharedKind.Photos -> str(R.string.photos_and_videos_in_this_conversation_appear)
                            SharedKind.Files -> str(R.string.files_in_this_conversation_appear_here)
                            SharedKind.Links -> str(R.string.links_in_this_conversation_appear_here)
                        },
                    )
                    paused -> {
                        Text(
                            if (state.count(kind) == 0) str(R.string.nothing_in_the_newer_messages) else str(R.string.nothing_more_in_a_long_stretch_of),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                        )
                        TextButton(onClick = { paused = false }) { Text(str(R.string.look_further_back)) }
                    }
                    else -> CircularProgressIndicator(Modifier.size(32.dp), strokeWidth = 3.dp)
                }
            }
        }
    }
}

@Composable
private fun SharedRow(icon: ImageVector, title: String, summary: String, onClick: () -> Unit, onShowInConversation: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().heightIn(min = 72.dp).clickable(onClick = onClick).padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(shape = MaterialTheme.shapes.medium, color = colors.secondaryContainer, contentColor = colors.onSecondaryContainer, modifier = Modifier.size(40.dp)) {
            Box(contentAlignment = Alignment.Center) { Icon(icon, contentDescription = null) }
        }
        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(summary, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
        IconButton(onClick = onShowInConversation) { Icon(Icons.Outlined.ChatBubbleOutline, contentDescription = str(R.string.show_in_conversation), tint = colors.onSurfaceVariant) }
    }
}
