package dev.send.matrix

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** The three tabs of Messages' composer panel. */
internal enum class ComposerTab(@StringRes private val labelRes: Int) { Emoji(R.string.emoji), Gifs(R.string.gifs), Stickers(R.string.stickers),
    ;

    val label: String get() = str(labelRes)
}

/**
 * What the composer panel's GIF and sticker tabs work with: the image packs available here (loaded once when a
 * pack tab first opens, shared by both tabs, re-read after a change), sending a pack image, and adding or
 * removing pictures in the user's own pack.
 */
internal class StickerActions(
    /** Packs available in this conversation (the user's own first). */
    val loadPacks: suspend () -> List<ImagePack>,
    /** Sends the image: as an `m.sticker` from the Stickers tab, as a GIF picture from the GIFs tab. */
    val send: suspend (image: PackImage, asGif: Boolean) -> Unit,
    /** Adds a picture from the device to the user's pack and returns its entry. */
    val add: suspend (Uri) -> PackImage,
    /** Removes an image from the user's pack. */
    val remove: suspend (shortcode: String) -> Unit,
)

/**
 * Messages' composer panel in place of the keyboard: Emoji, GIFs and Stickers tabs over the same 320dp. Without
 * [stickers] (fixtures, unencrypted rooms) it is the emoji picker alone, as before.
 */
@Composable
internal fun ComposerPanel(
    onEmoji: (String) -> Unit,
    stickers: StickerActions?,
    loadMedia: MediaLoader,
    /** Reports a problem under the composer (a failed send or upload). */
    onError: (String) -> Unit,
    modifier: Modifier = Modifier,
    /** The tab it opens on (the attachment shortcuts open GIFs or Stickers). */
    initialTab: ComposerTab = ComposerTab.Emoji,
    /** Deletes the last character of the draft, from the emoji tab's backspace. */
    onBackspace: (() -> Unit)? = null,
) {
    if (stickers == null) {
        EmojiPickerPanel(onEmoji = onEmoji, modifier = modifier.padding(top = 8.dp), onBackspace = onBackspace)
        return
    }
    var tab by rememberSaveable { mutableStateOf(initialTab) }
    // The packs are the panel's, not a tab's: both pack tabs show the same packs filtered differently, and
    // loading them is a round trip per pack, so switching between GIFs and Stickers must not fetch them again.
    // They load when a pack tab is first shown (opening on Emoji fetches nothing), again after a picture is
    // added or removed, and again on returning to a pack tab after a failed load.
    var packs by remember { mutableStateOf<List<ImagePack>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var wanted by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(tab) {
        if (tab != ComposerTab.Emoji) {
            if (failed) {
                failed = false
                reload += 1
            } else wanted = true
        }
    }
    LaunchedEffect(wanted, reload) {
        if (!wanted) return@LaunchedEffect
        try {
            packs = stickers.loadPacks()
            failed = false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            packs = emptyList()
            failed = true
            onError(failure.message ?: str(R.string.stickers_could_not_be_loaded))
        }
    }
    Column(modifier.background(MaterialTheme.colorScheme.surfaceContainer)) {
        ComposerTabs(tab, onSelect = { tab = it })
        when (tab) {
            ComposerTab.Emoji -> EmojiPickerPanel(onEmoji = onEmoji, modifier = Modifier.weight(1f).fillMaxWidth(), onBackspace = onBackspace)
            ComposerTab.Gifs -> PackImageGrid(gifs = true, packs = packs, actions = stickers, onReload = { reload += 1 }, loadMedia = loadMedia, onError = onError, modifier = Modifier.weight(1f).fillMaxWidth())
            ComposerTab.Stickers -> PackImageGrid(gifs = false, packs = packs, actions = stickers, onReload = { reload += 1 }, loadMedia = loadMedia, onError = onError, modifier = Modifier.weight(1f).fillMaxWidth())
        }
    }
}

/** Messages' three joined tabs: the chosen one a dark pill, the others light with only the row's ends rounded. */
@Composable
private fun ComposerTabs(selected: ComposerTab, onSelect: (ComposerTab) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 4.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        ComposerTab.entries.forEachIndexed { index, entry ->
            val chosen = entry == selected
            val start = if (chosen || index == 0) 20.dp else 4.dp
            val end = if (chosen || index == ComposerTab.entries.lastIndex) 20.dp else 4.dp
            Box(
                Modifier.weight(1f).heightIn(min = 40.dp)
                    .clip(RoundedCornerShape(topStart = start, bottomStart = start, topEnd = end, bottomEnd = end))
                    .background(if (chosen) colors.secondary else colors.surfaceContainerLowest)
                    .selectable(selected = chosen, role = androidx.compose.ui.semantics.Role.Tab, onClick = { onSelect(entry) }),
                contentAlignment = Alignment.Center,
            ) { Text(entry.label, style = MaterialTheme.typography.labelLarge, color = if (chosen) colors.onSecondary else colors.onSurface) }
        }
    }
}

/**
 * The GIFs or Stickers tab: a four-column grid of the available pack images, each pack under its name, with an
 * Add tile first that takes a picture from the device into the user's pack (long-press a picture you added to
 * remove it). Tapping an image sends it. Empty packs get Messages-style guidance instead of a blank grid.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PackImageGrid(gifs: Boolean, packs: List<ImagePack>?, actions: StickerActions, onReload: () -> Unit, loadMedia: MediaLoader, onError: (String) -> Unit, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    var adding by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf<String?>(null) }
    var confirmRemove by remember { mutableStateOf<PackImage?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            adding = true
            scope.launch {
                try {
                    actions.add(uri)
                    onReload()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    onError(failure.message ?: str(R.string.the_picture_could_not_be_added))
                } finally {
                    adding = false
                }
            }
        }
    }
    fun pickFromDevice() {
        val request = if (gifs) {
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.SingleMimeType("image/gif"))
        } else {
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        }
        picker.launch(request)
    }
    fun send(image: PackImage) {
        if (sending != null) return
        sending = image.key
        scope.launch {
            try {
                actions.send(image, gifs)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                onError(failure.message ?: if (gifs) str(R.string.the_gif_could_not_be_sent) else str(R.string.the_sticker_could_not_be_sent))
            } finally {
                sending = null
            }
        }
    }
    val loaded = packs
    // Filtering every pack is the tab's whole list work; it only changes with the packs, the tab or the search,
    // not with the sending/adding spinners that recompose this grid. The search is split once, not per image.
    val shown = remember(loaded, gifs) {
        loaded?.map { pack -> pack.copy(images = pack.images.filter { if (gifs) it.animated else it.sticker }) }?.filter { it.images.isNotEmpty() }
    }
    val words = remember(query) { searchWords(query) }
    // Each image's searchable text is worked out once with the packs, not three ignore-case scans per keystroke.
    val indexed = remember(shown) {
        shown?.map { pack -> pack to pack.images.map { it to searchHaystack(it, pack.name) } }
    }
    val found = remember(indexed, words) {
        if (words.isEmpty()) shown.orEmpty()
        else {
            val search = PackSearch(words)
            indexed?.map { (pack, images) ->
                pack.copy(images = images.filter { (image, haystack) -> search.matches(image, pack.name, haystack) }.map { it.first })
            }?.filter { it.images.isNotEmpty() }.orEmpty()
        }
    }
    val addLabel = if (gifs) str(R.string.add_a_gif_from_your_photos) else str(R.string.add_a_sticker_from_your_photos)
    when {
        loaded == null -> Box(modifier, contentAlignment = Alignment.Center) { LoadingShapes(size = 40.dp) }
        shown.isNullOrEmpty() -> Column(
            modifier.padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(if (gifs) str(R.string.no_gifs_yet) else str(R.string.no_stickers_yet), style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Spacer(Modifier.height(6.dp))
            Text(
                if (gifs) str(R.string.add_gifs_from_your_photos_to_send)
                else str(R.string.add_stickers_from_your_photos_or_join),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
            Button(onClick = ::pickFromDevice, enabled = !adding) {
                if (adding) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = colors.onPrimary)
                else Text(if (gifs) str(R.string.add_gif) else str(R.string.add_sticker))
            }
        }
        else -> Column(modifier) {
            PackSearchField(query, { query = it }, if (gifs) str(R.string.search_gifs) else str(R.string.search_stickers))
            if (found.isEmpty()) Text(if (gifs) str(R.string.no_gifs_found) else str(R.string.no_stickers_found), style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(24.dp))
            else LazyVerticalGrid(
            columns = GridCells.Fixed(4),
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (query.isBlank()) item(key = "add") {
                Box(
                    Modifier.aspectRatio(1f).clip(RoundedCornerShape(16.dp)).background(colors.surfaceContainerHigh)
                        .combinedClickable(enabled = !adding, onClickLabel = addLabel, onClick = ::pickFromDevice)
                        .semantics { contentDescription = addLabel },
                    contentAlignment = Alignment.Center,
                ) {
                    if (adding) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
                    else Icon(Icons.Filled.Add, contentDescription = null, tint = colors.primary, modifier = Modifier.size(32.dp))
                }
            }
            for (pack in found) {
                item(key = "pack:${pack.id}", span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        pack.name,
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 2.dp),
                    )
                }
                items(pack.images.size, key = { "${pack.id}:${pack.images[it].shortcode}" }) { index ->
                    val image = pack.images[index]
                    val own = pack.id == MatrixRepository.USER_PACK_ID
                    val label = if (gifs) str(R.string.send_gif, image.body) else str(R.string.send_sticker, image.body)
                    Box(
                        Modifier.aspectRatio(1f).clip(RoundedCornerShape(16.dp)).background(colors.surfaceContainerHigh)
                            .combinedClickable(
                                onClick = { send(image) },
                                onLongClickLabel = if (own) str(R.string.remove_from_your_stickers) else null,
                                onLongClick = if (own) ({ confirmRemove = image }) else null,
                            )
                            .semantics { contentDescription = label },
                        contentAlignment = Alignment.Center,
                    ) {
                        AnimatedOrStillImage(
                            attachment = MatrixAttachment(
                                kind = AttachmentKind.Sticker,
                                filename = image.body,
                                mimetype = image.mimetype,
                                sizeBytes = image.sizeBytes,
                                durationMillis = null,
                                width = image.width,
                                height = image.height,
                                sourceJson = image.sourceJson,
                                thumbnailSourceJson = null,
                            ),
                            loadMedia = loadMedia,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize().padding(6.dp),
                            // A cell is ~85 dp: decode at cell size, not the 720 px of a bubble.
                            targetPx = GRID_PREVIEW_PX,
                            animated = image.animated,
                        )
                        if (sending == image.key) {
                            Box(Modifier.fillMaxSize().background(colors.surface.copy(alpha = 0.6f)), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
                            }
                        }
                    }
                }
            }
        }
        }
    }
    confirmRemove?.let { image ->
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            icon = { Icon(Icons.Outlined.Delete, contentDescription = null) },
            title = { Text(if (gifs) str(R.string.remove_this_gif) else str(R.string.remove_this_sticker)) },
            text = { Text(if (gifs) str(R.string.it_leaves_your_gifs_on_every_device) else str(R.string.it_leaves_your_stickers_on_every_device)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = null
                    scope.launch {
                        try {
                            actions.remove(image.shortcode)
                            onReload()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            onError(failure.message ?: str(R.string.it_could_not_be_removed))
                        }
                    }
                }) { Text(str(R.string.remove_2)) }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = null }) { Text(str(R.string.cancel)) } },
        )
    }
}

/** The words of a pack search, split once for the whole grid; empty when nothing is searched for. */
internal fun searchWords(query: String): List<String> =
    if (query.isBlank()) emptyList() else query.trim().split(SEARCH_WHITESPACE)

private val SEARCH_WHITESPACE = Regex("\\s+")

/** Whether a pack image answers a search: by what it is called, or by its pack's name. */
internal fun matchesSearch(image: PackImage, packName: String, query: String): Boolean =
    matchesSearch(image, packName, searchWords(query))

/** The same, with the search already split into [words] (see [searchWords]). */
internal fun matchesSearch(image: PackImage, packName: String, words: List<String>): Boolean =
    words.all { word ->
        image.body.contains(word, ignoreCase = true) || image.shortcode.contains(word, ignoreCase = true) || packName.contains(word, ignoreCase = true)
    }

/**
 * What a pack image is searched by, lowercased once when its pack loads: name, shortcode and pack name on
 * separate lines, so one plain [String.contains] per word answers what three ignore-case scans did. A word
 * holds no whitespace (see [searchWords]), so it cannot span a line break into the next field. Null when any
 * of the text is not plain ASCII, where lowercasing is not the same question as ignoring case; those images
 * keep the ignore-case scans above, exactly as before.
 */
internal fun searchHaystack(image: PackImage, packName: String): String? {
    val joined = image.body + "\n" + image.shortcode + "\n" + packName
    return if (joined.all { it.code < 128 }) joined.lowercase() else null
}

/** A pack search ready to run over every image: its [words] lowercased once, not once per image. */
internal class PackSearch(private val words: List<String>) {
    private val lowered: List<String?> = words.map { word -> if (word.all { it.code < 128 }) word.lowercase() else null }

    /** Whether [image] answers the search, by its precomputed [haystack] where there is one (see [searchHaystack]). */
    fun matches(image: PackImage, packName: String, haystack: String?): Boolean =
        words.indices.all { index ->
            val word = lowered[index]
            if (haystack != null && word != null) haystack.contains(word)
            else image.body.contains(words[index], ignoreCase = true) ||
                image.shortcode.contains(words[index], ignoreCase = true) ||
                packName.contains(words[index], ignoreCase = true)
        }
}

/** Messages' search pill at the top of a panel tab. */
@Composable
private fun PackSearchField(value: String, onValue: (String) -> Unit, label: String) {
    val colors = MaterialTheme.colorScheme
    androidx.compose.foundation.text.BasicTextField(
        value = value,
        onValueChange = onValue,
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
        cursorBrush = androidx.compose.ui.graphics.SolidColor(colors.primary),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
    ) { field ->
        Row(
            Modifier.heightIn(min = 40.dp).background(colors.surfaceContainerLowest, RoundedCornerShape(20.dp)).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Icons.Filled.Search, contentDescription = null, tint = colors.onSurfaceVariant)
            Box(Modifier.weight(1f)) {
                if (value.isEmpty()) Text(label, style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant)
                field()
            }
        }
    }
}
