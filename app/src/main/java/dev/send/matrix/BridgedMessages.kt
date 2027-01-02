package dev.send.matrix

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/*
 * What bridges add to the messages they bring, beyond what Matrix has a place for. The names are Beeper's, whose
 * bridges are the ones most people run, with Beeper or on their own.
 */

private const val PER_MESSAGE_PROFILE = "com.beeper.per_message_profile"
private const val ACTION_MESSAGE = "com.beeper.action_message"
private const val LINK_PREVIEWS = "com.beeper.linkpreviews"
internal const val UNRESOLVED_MEDIA = "com.beeper.unresolved_media"
/** Both a field of a message and the event that says how many views are left. */
internal const val VIEW_LIMITED = "com.beeper.view_limited"
internal const val TRANSCRIPTION = "com.beeper.transcription"

/** Longer than any name; what comes after it is no use to anybody. */
private const val MAX_NAME = 100
private val WHITESPACE = Regex("\\s+")

/** Who wrote a message that somebody else's account passed on. */
data class RelayedProfile(
    val id: String,
    val name: String?,
    /** `mxc://`, or the JSON of an encrypted picture's source. */
    val avatar: String?,
    /** The name is also in front of the text, for apps that don't know of this. */
    val inText: Boolean,
)

/** Media that can't be looked at as often as one likes. */
data class ViewLimit(
    /** How many times, or null when it is about time. */
    val times: Int?,
    /** How long after opening, or null when it is about the number of times. */
    val millis: Long?,
    /** As the bridge wants it back. */
    val raw: String,
)

/** Such media from somebody else; it isn't among the message's attachments, so that nothing shows it by accident. */
data class ViewOnceMedia(val attachment: MatrixAttachment, val limit: ViewLimit)

/** Media the bridge left on its network; [raw] is what it wants back to fetch it. */
data class UnfetchedMedia(val type: String?, val raw: String)

/** All of it, as a message has it. */
internal data class MessageExtras(
    val profile: RelayedProfile? = null,
    /** The message stands for a call: whether it was one with video. */
    val videoCall: Boolean? = null,
    /** Empty when the sender's app looked and there is none; null when it says nothing about links. */
    val linkPreviews: List<SentLinkPreview>? = null,
    val viewLimit: ViewLimit? = null,
    val unfetched: UnfetchedMedia? = null,
) {
    /**
     * What may be believed of it. A network's messages come from the bridge's bot or one of the accounts on its server,
     * so nobody elsewhere gets to write under another name or to hide a photo. The previews of links are part of what
     * anybody writes.
     */
    fun believed(fromBridge: Boolean): MessageExtras = if (fromBridge) this else NONE.copy(linkPreviews = linkPreviews)

    companion object {
        val NONE = MessageExtras()
    }
}

/** Whether [sender] is the bridge with the bot [botId], or somebody it brings. */
internal fun fromBridge(sender: String, botId: String?): Boolean =
    botId != null && ':' in botId && (sender == botId || sender.substringAfter(':', "") == botId.substringAfter(':'))

/**
 * Whether a message's extras could show anything, before its JSON is read to find them. Of somebody
 * else's message that no bridge brought, only the previews of its links are believed
 * ([MessageExtras.believed]), and a preview only shows beside a web link: one the message was sent
 * with ([links]) or one in its [text] as shown. With neither, reading the JSON can only produce
 * extras that are then thrown away, which is most messages in most conversations.
 */
internal fun extrasWorthReading(own: Boolean, fromBridge: Boolean, text: String, links: List<TextLink>): Boolean =
    own || fromBridge || links.any { it.url.startsWith("http://", ignoreCase = true) || it.url.startsWith("https://", ignoreCase = true) } ||
        mayContainLink(text)

private val EXTRA_KEYS = listOf(PER_MESSAGE_PROFILE, ACTION_MESSAGE, LINK_PREVIEWS, UNRESOLVED_MEDIA, VIEW_LIMITED)

/** Reads the extras of a message from the [event] with its latest text. What makes no sense is left out by itself. */
internal fun parseMessageExtras(event: String): MessageExtras {
    // Nearly every message has none, and there are many of them.
    if (EXTRA_KEYS.none { it in event }) return MessageExtras.NONE
    val sent = runCatching { JSONObject(event) }.getOrNull()?.optJSONObject("content") ?: return MessageExtras.NONE
    val content = sent.optJSONObject("m.new_content") ?: sent
    return MessageExtras(
        profile = content.optJSONObject(PER_MESSAGE_PROFILE)?.let(::parseProfile),
        videoCall = content.optJSONObject(ACTION_MESSAGE)?.takeIf { it.opt("type") == "call" }?.let { it.opt("call_type") == "video" },
        linkPreviews = content.optJSONArray(LINK_PREVIEWS)?.let(::parsePreviews),
        viewLimit = content.optJSONObject(VIEW_LIMITED)?.let(::parseLimit),
        unfetched = content.optJSONObject(UNRESOLVED_MEDIA)?.let { UnfetchedMedia(it.text("media_type"), it.toString()) },
    )
}

private fun JSONObject.text(key: String): String? = (opt(key) as? String)?.trim()?.ifEmpty { null }

private fun JSONObject.mxc(key: String): String? = text(key)?.takeIf { it.startsWith("mxc://") }

/** The JSON of an encrypted file's source, as the SDK reads it; [url] is used when the file doesn't name one. */
private fun encryptedSource(file: JSONObject?, url: String? = null): String? {
    if (file == null) return null
    val address = file.mxc("url") ?: url ?: return null
    if (file.optJSONObject("key") == null || file.optJSONObject("hashes") == null || file.text("iv") == null) return null
    return JSONObject().put("file", JSONObject(file.toString()).put("url", address)).toString()
}

private fun parseProfile(profile: JSONObject): RelayedProfile? {
    val name = profile.text("displayname")?.replace(WHITESPACE, " ")?.take(MAX_NAME)
    val id = profile.text("id") ?: name ?: return null
    return RelayedProfile(id, name, encryptedSource(profile.optJSONObject("avatar_file")) ?: profile.mxc("avatar_url"), profile.opt("has_fallback") == true)
}

private fun parsePreviews(previews: JSONArray): List<SentLinkPreview> = (0 until previews.length()).mapNotNull { index ->
    val preview = previews.optJSONObject(index) ?: return@mapNotNull null
    val url = listOf("matched_url", "og:url").firstNotNullOfOrNull { key -> preview.text(key)?.takeIf { it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true) } }
    val title = preview.text("og:title")
    val description = preview.text("og:description")
    if (url == null || (title == null && description == null)) return@mapNotNull null
    val image = preview.mxc("og:image")
    val file = preview.optJSONObject("beeper:image:encryption")
    val source = if (file != null) encryptedSource(file, image) else image?.let { JSONObject().put("url", it).toString() }
    SentLinkPreview(url, title, description, source)
}

private fun parseLimit(limit: JSONObject): ViewLimit? = when (limit.opt("type")) {
    "count" -> limit.optInt("count").takeIf { it > 0 }?.let { ViewLimit(it, null, limit.toString()) }
    "time" -> limit.optLong("time").takeIf { it > 0 }?.let { ViewLimit(null, it, limit.toString()) }
    else -> null
}

/** [message] with the believed [extras] in their places. */
internal fun withExtras(message: MatrixMessage, extras: MessageExtras): MatrixMessage {
    if (extras == MessageExtras.NONE) return message
    if (extras.videoCall != null) {
        // The bridge says what happened in its own words, in its own language.
        return message.copy(text = "", spans = emptyList(), links = emptyList(), typed = null, call = CallEvent(video = extras.videoCall, outgoing = message.own, note = message.text.ifBlank { null }))
    }
    var shown = message.copy(sentPreviews = extras.linkPreviews, unfetched = extras.unfetched)
    val profile = extras.profile
    if (profile != null && !message.own) {
        shown = shown.copy(
            senderName = profile.name ?: message.senderName,
            // Without a picture of theirs it is still not that of whoever passed it on.
            senderAvatarUrl = profile.avatar,
            relayedFrom = profile.id,
        )
        if (profile.inText && profile.name != null) shown = shown.withoutPrefix("${profile.name}: ")
    }
    val limit = extras.viewLimit
    val media = message.attachment
    if (limit != null && media != null && !message.own) shown = shown.copy(attachment = null, viewOnce = ViewOnceMedia(media, limit))
    return shown
}

/** The message without [prefix] in front of its text, wherever that is kept. */
private fun MatrixMessage.withoutPrefix(prefix: String): MatrixMessage {
    if (!text.startsWith(prefix)) return this
    val cut = prefix.length
    return copy(
        text = text.substring(cut),
        spans = spans.filter { it.end > cut }.map { it.copy(start = (it.start - cut).coerceAtLeast(0), end = it.end - cut) },
        links = links.filter { it.end > cut }.map { it.copy(start = (it.start - cut).coerceAtLeast(0), end = it.end - cut) },
        typed = typed?.removePrefix(prefix),
    )
}

/** What a bridge said about its messages later on; the SDK's timeline leaves these events out. */
data class BridgeNotes(
    /** What is said in voice messages, by event ID. */
    val transcripts: Map<String, String> = emptyMap(),
    /** How many times media may still be opened, by event ID. */
    val viewsLeft: Map<String, Int> = emptyMap(),
) {
    operator fun plus(other: BridgeNotes) = BridgeNotes(
        transcripts + other.transcripts,
        // It only ever goes down, in whatever order the reports are read.
        viewsLeft + other.viewsLeft.mapValues { (id, left) -> minOf(left, viewsLeft[id] ?: left) },
    )
}

internal fun parseBridgeNote(type: String, sender: String, content: JSONObject, botId: String): BridgeNotes {
    if (!fromBridge(sender, botId)) return BridgeNotes()
    return when (type) {
        TRANSCRIPTION -> {
            val target = content.optJSONObject("com.beeper.relates_to")?.text("event_id")
            val versions = content.optJSONArray("m.text")
            val words = (0 until (versions?.length() ?: 0)).firstNotNullOfOrNull { index ->
                versions?.optJSONObject(index)?.takeIf { (it.text("mimetype") ?: "text/plain") == "text/plain" }?.text("body")
            }
            if (target != null && words != null) BridgeNotes(transcripts = mapOf(target to words)) else BridgeNotes()
        }
        VIEW_LIMITED -> {
            val target = content.optJSONObject("m.relates_to")?.text("event_id")
            val left = (content.opt("remaining_count") as? Number)?.toInt()
            if (target != null && left != null && left >= 0) BridgeNotes(viewsLeft = mapOf(target to left)) else BridgeNotes()
        }
        else -> BridgeNotes()
    }
}

/** The notes among [events], as the homeserver lists a room's events. */
internal fun parseBridgeNotes(events: JSONArray, botId: String): BridgeNotes =
    (0 until events.length()).mapNotNull(events::optJSONObject).fold(BridgeNotes()) { notes, event ->
        notes + parseBridgeNote(event.optString("type"), event.optString("sender"), event.optJSONObject("content") ?: JSONObject(), botId)
    }

internal fun withBridgeNotes(messages: List<MatrixMessage>, notes: BridgeNotes): List<MatrixMessage> =
    if (notes.transcripts.isEmpty() && notes.viewsLeft.isEmpty()) messages else messages.map { message ->
        val words = notes.transcripts[message.id]
        val left = notes.viewsLeft[message.id]
        if (words == null && left == null) message else message.copy(transcript = words, viewsLeft = left)
    }

/** [messages] of the open conversation with what its bridge says about them, as it comes in. */
@Composable
internal fun rememberBridgeNotes(repository: MatrixRepository, roomId: String, messages: List<MatrixMessage>): List<MatrixMessage> {
    val marks by repository.roomMarks.marks.collectAsState()
    val botId = marks.bridge(roomId)?.trustedBot
    var notes by remember(roomId, botId) { mutableStateOf(BridgeNotes()) }
    LaunchedEffect(roomId, botId) { if (botId != null) repository.bridgeNotes(roomId, botId).collect { notes = it } }
    return remember(messages, notes) { withBridgeNotes(messages, notes) }
}

/** What the conversation can have its bridge do; null where nothing can be asked of it. */
class BridgeActions(
    /** The network's name, for what has to be done in its own app. */
    val network: String?,
    /** Uses up one view; throws with a message to show. */
    val view: (suspend (MatrixMessage) -> Unit)? = null,
    /** The media was looked at and closed again. */
    val viewed: (MatrixMessage) -> Unit = {},
    /** Has the media fetched, which then takes this message's place. */
    val fetch: (suspend (MatrixMessage) -> Unit)? = null,
)

private val MatrixAttachment.canOpenOnce get() = kind == AttachmentKind.Image || kind == AttachmentKind.Video

internal fun viewOnceTitle(media: ViewOnceMedia): String = when (media.attachment.kind) {
    AttachmentKind.Image -> str(R.string.view_once_photo)
    AttachmentKind.Video -> str(R.string.view_once_video)
    else -> str(R.string.view_once_message)
}

/** Stands for media that may be opened once, or a few times. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ViewOnceBubble(
    message: MatrixMessage,
    media: ViewOnceMedia,
    /** The network's name, whose own app can always open it. */
    network: String?,
    /** Has the bridge agree to it and shows the media; null when it can't be asked. */
    open: (suspend (MatrixMessage) -> Unit)?,
    shape: Shape,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val left = message.viewsLeft ?: media.limit.times
    val gone = left != null && left <= 0
    val view = open?.takeIf { media.attachment.canOpenOnce && message.status == DeliveryStatus.Sent }
    BridgeRequestBubble(
        icon = Icons.Outlined.Visibility.takeIf { !gone } ?: Icons.Outlined.Info,
        title = viewOnceTitle(media),
        detail = when {
            gone -> str(R.string.opened_already)
            view == null -> network?.let { str(R.string.open_it_in_the_app_of, it) } ?: str(R.string.open_it_where_it_came_from)
            media.limit.millis != null -> ((media.limit.millis + 999) / 1000).toInt().let { plural(R.plurals.seconds_to_see_it, it) }
            else -> plural(R.plurals.can_be_opened_times, left ?: 1)
        },
        action = if (view != null && !gone) str(R.string.open) to { view(message) } else null,
        shape = shape, onTap = onTap, onLongPress = onLongPress, modifier = modifier,
    )
}

/** Under a message whose media the bridge left where it was. */
@Composable
internal fun UnfetchedMediaPart(message: MatrixMessage, media: UnfetchedMedia, fetch: suspend (MatrixMessage) -> Unit, modifier: Modifier = Modifier) {
    val label = when (media.type) {
        "image" -> str(R.string.load_photo)
        "video" -> str(R.string.load_video)
        else -> str(R.string.load_media)
    }
    Column(modifier.padding(horizontal = 8.dp)) { BridgeRequestButton(label) { fetch(message) } }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BridgeRequestBubble(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    detail: String,
    action: Pair<String, suspend () -> Unit>?,
    shape: Shape,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = shape,
        color = Color.Transparent,
        contentColor = colors.onSurface,
        border = BorderStroke(1.dp, colors.outlineVariant),
        modifier = modifier.widthIn(max = 280.dp).clip(shape)
            .combinedClickable(onClickLabel = str(R.string.show_time), onClick = onTap, onLongClickLabel = str(R.string.select_message), onLongClick = onLongPress),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = if (action != null) 2.dp else 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(icon, contentDescription = null, tint = colors.primary, modifier = Modifier.size(24.dp))
                Column {
                    Text(title, style = MaterialTheme.typography.bodyLarge)
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }
            if (action != null) BridgeRequestButton(action.first, action.second)
        }
    }
}

/** Asks once at a time, and says under it when the bridge couldn't. */
@Composable
private fun BridgeRequestButton(label: String, ask: suspend () -> Unit) {
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf("") }
    TextButton(
        enabled = !asking,
        onClick = {
            asking = true
            failed = ""
            scope.launch {
                try {
                    ask()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    failed = failure.message ?: str(R.string.the_chats_bridge_couldnt_do_that)
                } finally {
                    asking = false
                }
            }
        },
    ) { Text(if (asking) str(R.string.loading) else label) }
    if (failed.isNotEmpty()) Text(
        failed,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.padding(bottom = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
    )
}
