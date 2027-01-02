package dev.send.matrix

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * How much of the conversation list is here yet, for what the list may honestly say.
 *
 * The list used to have no such state: before the first rooms arrived it said "No conversations are
 * available yet", and while the rest of a large account was still arriving it silently showed a
 * partial list, so search (and the share picker) answered from part of the account as if it were
 * all of it. Perceived speed (James): feedback first, no false empty, and never trade the
 * appearance of faster for measured speed — transitions and debounces are untouched by this.
 */
internal enum class ConversationListLoad {
    /** Nothing from the room list yet: skeleton rows, never an empty state. */
    Loading,

    /** Some conversations are here and more are expected: rows plus a loading footer. */
    Partial,

    /** What is shown is the whole list (or sync failed and what is here is what there is). */
    Ready,
}

/**
 * The load state from what the repository knows. [published] is whether the room list has handed
 * over anything at all this session (an empty hand-over counts), [loaded] how many conversations
 * it holds, [roomsOnServer] the homeserver's count including spaces ([spaces] of them are known
 * here, and spaces are not conversations in the list), [pageSize] the room list's page: fewer
 * than a page cannot be a capped first page, so once sync is [running] that is everything on the
 * phone. [settled] is the fallback for counts that never line up (a space the list never counts,
 * a classic sync that never says): the list stopped growing, so it stops claiming more is coming.
 * [failed] ends the wait outright; an error with an empty list is an empty list, said plainly.
 */
internal fun conversationListLoad(
    published: Boolean,
    loaded: Int,
    roomsOnServer: Int?,
    spaces: Int,
    pageSize: Int,
    running: Boolean,
    failed: Boolean,
    settled: Boolean,
): ConversationListLoad = when {
    failed -> ConversationListLoad.Ready
    !published -> ConversationListLoad.Loading
    roomsOnServer != null && loaded + spaces >= roomsOnServer -> ConversationListLoad.Ready
    settled -> ConversationListLoad.Ready
    running && roomsOnServer == null && loaded < pageSize -> ConversationListLoad.Ready
    loaded == 0 && !running -> ConversationListLoad.Loading
    else -> ConversationListLoad.Partial
}

/** Several accounts in one list: the least ready of them is what the list may claim. */
internal fun worstListLoad(loads: Iterable<ConversationListLoad>): ConversationListLoad = when {
    loads.any { it == ConversationListLoad.Loading } -> ConversationListLoad.Loading
    loads.any { it == ConversationListLoad.Partial } -> ConversationListLoad.Partial
    else -> ConversationListLoad.Ready
}

/**
 * Whether search must say "Searching…" instead of "No results": while the message search for
 * [messageQuery] has not been issued yet ([issuedQuery] is the last text actually handed to the
 * index — the debounce and the index opening sit between typing and issuing, and that gap used
 * to read as no results), while it is [messageLoading], or while the conversation list itself is
 * still arriving ([listLoad]), since a conversation not yet loaded cannot match by name either.
 */
internal fun searchStillSearching(
    messageQuery: String,
    issuedQuery: String,
    messageLoading: Boolean,
    listLoad: ConversationListLoad,
): Boolean =
    listLoad != ConversationListLoad.Ready ||
        messageLoading ||
        (messageQuery.isNotEmpty() && issuedQuery != messageQuery)

/**
 * The composer after a send that failed before it was queued: the sent text comes back, ahead of
 * whatever was begun meanwhile, so clearing the composer at tap time loses nothing. Where nothing
 * was begun it is simply the text again; the same restore the captioned-photo path already did.
 */
internal fun draftAfterFailedSend(current: String, sent: String): String =
    if (current.isBlank()) sent else "$sent\n$current"

/**
 * Tap → shown → first messages, for the log. The optimistic shell ([OpeningShell]) is what shows
 * at the tap now, so tap→shown is the frame the shell lands in and shown→first-diff is the wait
 * for the gate, drafts, openRoom and the timeline behind it. One open at a time; a newer tap
 * replaces an older one still waiting, as the opener itself does. No room is named.
 */
internal class OpenTimings(private val nowMs: () -> Long) {
    private var tapRoomId: String? = null
    private var tapAtMs = 0L
    private var shownAtMs: Long? = null
    private var firstDiffLogged = false

    @Synchronized
    fun tap(roomId: String) {
        tapRoomId = roomId
        tapAtMs = nowMs()
        shownAtMs = null
        firstDiffLogged = false
    }

    /** The conversation is on screen: the log line for tap→shown, or null for another room's open. */
    @Synchronized
    fun shown(roomId: String): String? {
        if (roomId != tapRoomId || shownAtMs != null) return null
        val at = nowMs()
        shownAtMs = at
        return "10WH perceived: open tapToShownMs=${at - tapAtMs}"
    }

    /** The first messages of the tapped conversation: tap→first-diff and shown→first-diff, once. */
    @Synchronized
    fun firstMessages(roomId: String, count: Int): String? {
        val shown = shownAtMs ?: return null
        if (roomId != tapRoomId || firstDiffLogged || count <= 0) return null
        firstDiffLogged = true
        val at = nowMs()
        return "10WH perceived: open tapToFirstDiffMs=${at - tapAtMs} shownToFirstDiffMs=${at - shown} messages=$count"
    }
}

/** Skeleton conversation rows while the list first loads: the shape of what is coming, no false empty. */
@Composable
internal fun ConversationSkeletonRows(count: Int = 8) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().semantics { contentDescription = str(R.string.loading_conversations) },
    ) {
        repeat(count) { row ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(48.dp).clip(CircleShape).background(colors.surfaceContainerHighest))
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    // Varying widths, as names and last messages vary; fixed, so nothing jumps about.
                    Box(
                        Modifier.fillMaxWidth(SKELETON_NAME_WIDTHS[row % SKELETON_NAME_WIDTHS.size])
                            .height(16.dp).clip(RoundedCornerShape(8.dp)).background(colors.surfaceContainerHighest),
                    )
                    Spacer(Modifier.height(8.dp))
                    Box(
                        Modifier.fillMaxWidth(SKELETON_PREVIEW_WIDTHS[row % SKELETON_PREVIEW_WIDTHS.size])
                            .height(14.dp).clip(RoundedCornerShape(7.dp)).background(colors.surfaceContainerHigh),
                    )
                }
            }
        }
    }
}

private val SKELETON_NAME_WIDTHS = listOf(0.45f, 0.6f, 0.35f, 0.55f)
private val SKELETON_PREVIEW_WIDTHS = listOf(0.8f, 0.65f, 0.9f, 0.5f)

/** Under the rows that are here while more are still arriving: the list is not silently incomplete. */
@Composable
internal fun ConversationListLoadingFooter() {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp)
            .semantics { contentDescription = str(R.string.loading_more_conversations) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LoadingShapes(size = 24.dp)
        Spacer(Modifier.width(12.dp))
        Text(
            str(R.string.loading_more_conversations),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
        )
    }
}

/**
 * The conversation a tap is opening, as its list row already knows it: name, picture and the
 * draft waiting there, shown synchronously in the tap's own frame while the gate, drafts,
 * openRoom and the timeline run behind it. Perceived speed (James): the feedback is immediate
 * and the open/close transition is the usual one, only started at the tap instead of after the
 * load — nothing is shortened, and the composer is a disabled placeholder, so nothing typed
 * into the shell can be lost or sent to the wrong conversation.
 *
 * [token] tells one tap's shell from the next: a failure or a back press clears only its own
 * shell, and a dismissed shell's open does not show the conversation after all.
 */
internal data class OpeningShell(
    val roomId: String,
    val name: String,
    val avatarUrl: String?,
    val draft: String,
    val token: Long,
)

/**
 * The shell for a tap on [room], or null where there must be none: a locked conversation the
 * gate has not opened ([mayShow] false) shows nothing of itself — not even its name — before
 * the unlock, exactly as without a shell.
 */
internal fun openingShellFor(room: MatrixRoom, mayShow: Boolean, draft: String, token: Long): OpeningShell? =
    if (!mayShow) null else OpeningShell(room.id, room.name, room.avatarUrl, draft, token)

/** After [token]'s open failed: its shell goes, a newer tap's shell stays. */
internal fun shellAfterFailure(current: OpeningShell?, token: Long): OpeningShell? =
    if (current?.token == token) null else current

/** After [roomId] is on screen: its shell goes, another conversation's shell stays. */
internal fun shellAfterShown(current: OpeningShell?, roomId: String): OpeningShell? =
    if (current?.roomId == roomId) null else current

/** Whether the open carrying [token] was backed out of while its shell showed. */
internal fun shellWasDismissed(token: Long?, dismissedToken: Long): Boolean =
    token != null && token == dismissedToken

/**
 * The shell itself: the conversation header as the row knows it (the avatar and name carry the
 * shared-element keys, so they travel from the row as they do into the real header), the loading
 * shapes where the messages will be, and the composer as a disabled placeholder holding the
 * draft that waits there. Back leaves, as it does from the conversation.
 */
@Composable
internal fun ConversationOpeningShell(shell: OpeningShell, sharedKey: String, onBack: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    // Back leaves the shell as it leaves the conversation, predictive gesture and all; the open
    // behind it is dismissed with it and does not show the conversation after all.
    val leaving = rememberPredictiveBack(onBack = onBack)
    Column(Modifier.fillMaxSize().predictiveBack(leaving).background(colors.surfaceContainer)) {
        Row(
            modifier = Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 64.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(imageVector = Icons.AutoMirrored.Filled.ArrowBack, contentDescription = str(R.string.back))
            }
            Spacer(Modifier.width(8.dp))
            Box(Modifier.sendSharedElement(sharedAvatarKey(sharedKey))) {
                Avatar(name = shell.name, size = 40.dp, url = shell.avatarUrl)
            }
            Spacer(Modifier.width(12.dp))
            Text(
                shell.name,
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp),
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).sendSharedBounds(sharedTitleKey(sharedKey)),
            )
        }
        Box(
            Modifier.weight(1f).fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .background(colors.surface)
                .semantics { contentDescription = str(R.string.loading_messages) },
        ) {
            LoadingShapes(Modifier.align(Alignment.Center))
        }
        // The composer, not yet a composer: the shape and the waiting draft, nothing to type into.
        Box(
            Modifier.fillMaxWidth().background(colors.surface)
                .navigationBarsPadding()
                .padding(horizontal = 8.dp).padding(top = 6.dp, bottom = 8.dp),
        ) {
            Box(
                Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    .clip(RoundedCornerShape(28.dp))
                    .background(colors.surfaceContainerHighest)
                    .padding(horizontal = 20.dp, vertical = 16.dp),
            ) {
                Text(
                    shell.draft.ifBlank { str(R.string.message) },
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (shell.draft.isBlank()) colors.onSurfaceVariant else colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
