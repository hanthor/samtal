package dev.send.matrix

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject

/** The network behind a conversation that a bridge brings to Matrix, as the bridge announces it in the room (MSC2346). */
data class BridgedNetwork(
    /** The same for every bridge to that network, as far as the known ones go. */
    val id: String,
    val name: String,
    /** The network's own mark, `mxc://`, where the bridge gives one. */
    val avatarUrl: String? = null,
    /** The part of the network it comes from, such as a Slack workspace or an IRC server. */
    val part: String? = null,
    /** The bridge's own account in the room, which is nobody to write with. */
    val botId: String? = null,
    /** The room is the network's chat of two, as far as the bridge says. */
    val oneToOne: Boolean = false,
)

/** State events that say which bridge a room belongs to; bridges set both, the second from before the proposal had a name. */
internal val BRIDGE_EVENT_TYPES = listOf("m.bridge", "uk.half-shot.bridge")

/** Bridges name their protocol after their software in places. */
private val PROTOCOL_IDS = mapOf("discordgo" to "discord", "slackgo" to "slack", "telegramgo" to "telegram", "gmessages" to "googlemessages")
private val PROTOCOL_NAMES = mapOf(
    "whatsapp" to "WhatsApp", "googlechat" to "Google Chat", "googlemessages" to "Google Messages", "imessage" to "iMessage", "irc" to "IRC",
    "linkedin" to "LinkedIn", "xmpp" to "XMPP", "sms" to "SMS",
)
private const val MAX_NETWORK_NAME = 40

/** Reads the content of a bridge's state event; null when the room is no longer bridged or it names no network. */
internal fun parseBridge(content: JSONObject?): BridgedNetwork? {
    val protocol = content?.optJSONObject("protocol") ?: return null
    fun text(json: JSONObject?, key: String) = (json?.opt(key) as? String)?.trim()?.take(MAX_NETWORK_NAME)?.ifBlank { null }
    val named = text(protocol, "displayname")
    val raw = (text(protocol, "id") ?: named ?: return null).lowercase()
    val id = PROTOCOL_IDS[raw] ?: raw
    // The older field says "dm" for a group DM too, so it only counts where the newer one is missing.
    val roomType = content.opt("com.beeper.room_type.v2") ?: content.opt("com.beeper.room_type")
    return BridgedNetwork(
        id = id,
        name = named ?: PROTOCOL_NAMES[id] ?: id.replaceFirstChar { it.uppercase() },
        avatarUrl = (protocol.opt("avatar_url") as? String)?.takeIf { it.startsWith("mxc://") },
        part = text(content.optJSONObject("network"), "displayname"),
        botId = (content.opt("bridgebot") as? String)?.takeIf { it.startsWith("@") },
        oneToOne = roomType == "dm",
    )
}

internal fun BridgedNetwork.toJson(): JSONObject =
    JSONObject().put("id", id).put("name", name).put("avatar", avatarUrl).put("part", part).put("bot", botId).put("dm", oneToOne)

internal fun bridgeFromJson(json: JSONObject): BridgedNetwork {
    fun text(key: String) = json.opt(key) as? String
    return BridgedNetwork(json.getString("id"), json.getString("name"), text("avatar"), text("part"), text("bot"), json.optBoolean("dm"))
}

/**
 * Whether [userId] is one of the accounts [botId] makes for its network's people, as mautrix names them: `@whatsappbot`
 * has `@whatsapp_…` on its own server. Whoever makes a room writes its bridge state, `bridgebot` included, so without
 * this any room could be shown as the chat with someone it merely invites.
 */
private fun isContactOf(botId: String?, userId: String): Boolean {
    val network = botId?.removePrefix("@")?.substringBefore(':')?.takeIf { it.endsWith("bot") }?.removeSuffix("bot")
    return !network.isNullOrEmpty() && userId.startsWith("@${network}_") && userId.substringAfter(':') == botId.substringAfter(':')
}

/**
 * Reads that rows of the conversation list don't wait for: at most [parallel] at a time, one for each key. A key whose
 * [read][later] came through isn't read again; one that failed is, when next asked for.
 */
internal class LaterReads(private val scope: CoroutineScope, parallel: Int) {
    private val slots = Semaphore(parallel)
    private val taken = ConcurrentHashMap.newKeySet<String>()

    /** Always null, the answer for now; [done] follows a [read] that returned true. */
    fun <T> later(key: String, read: suspend () -> Boolean, done: suspend () -> Unit): T? {
        if (taken.add(key)) scope.launch {
            var came = false
            try {
                came = slots.withPermit { read() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.w("LaterReads", "$key unavailable", error)
            } finally {
                if (!came) taken.remove(key)
            }
            if (came) done()
        }
        return null
    }

    fun clear() = taken.clear()
}

/** Whether a conversation is one of two: because Matrix says so, or only because its bridge does. */
internal data class DirectChat<T>(
    val matrix: Boolean,
    /** The other person, where it is the bridge that makes it a chat of two. */
    val bridged: T? = null,
) {
    val direct get() = matrix || bridged != null
    val byBridge get() = !matrix && bridged != null
}

/**
 * Matrix says whether a conversation is one of two, or its bridge does and there is one other in it besides the bot, which
 * a group DM known only by the older room type isn't, and that other is the bot's own contact ([isContactOf]). That goes
 * by [activeCount], who is joined or invited, and by the members: a named room comes without heroes, and old heroes stay
 * when more people join. The members are those [stored] here, or those [asked] for where that isn't everyone (null when
 * they can't be had, or not yet).
 */
internal suspend fun <T> directChat(
    matrixDirect: Boolean,
    bridge: BridgedNetwork?,
    ownUserId: String?,
    activeCount: Long,
    userId: (T) -> String,
    stored: suspend () -> List<T>,
    asked: suspend () -> List<T>?,
): DirectChat<T> {
    // Two, or three with the bot; a bigger room's members aren't read at all.
    if (matrixDirect || bridge?.oneToOne != true || activeCount !in 2..3) return DirectChat(matrixDirect)
    val here = stored()
    val members = if (here.size < activeCount) asked() ?: here else here
    val other = members.singleOrNull { userId(it) != ownUserId && userId(it) != bridge.botId }?.takeIf { isContactOf(bridge.botId, userId(it)) }
    val bots = if (members.any { userId(it) == bridge.botId }) 1 else 0
    return DirectChat(false, other?.takeIf { activeCount - 1 - bots == 1L })
}

/** Someone a room without a name is called after. */
internal data class NamedMember(val userId: String, val name: String?)

/**
 * The name of a room that has none of its own, without the bridge's bot among [members]; the SDK's [name] when the bot
 * isn't part of it. [others] is how many people are in the room besides this account and the bot.
 */
internal fun nameWithoutBot(name: String, hasOwnName: Boolean, members: List<NamedMember>, others: Int, botId: String?): String {
    if (hasOwnName || botId == null || members.none { it.userId == botId }) return name
    val names = members.filter { it.userId != botId }.map { it.name?.ifBlank { null } ?: it.userId }
    val more = others - names.size
    return when {
        names.isEmpty() -> name
        more > 0 -> plural(R.plurals.and_others, more, names.joinToString(", "))
        names.size == 1 -> names[0]
        else -> str(R.string.and, names.dropLast(1).joinToString(", "), names.last())
    }
}

/** What Details says in place of "End-to-end encrypted" for a bridged conversation. */
internal fun bridgeEncryptionSummary(network: BridgedNetwork): String =
    str(R.string.messages_are_encrypted_to_the_bridge_not, network.name)

/** The picture a network's bridge gives, once it is there; null without one. */
@Composable
private fun networkPicture(network: BridgedNetwork, size: Dp): ImageBitmap? {
    val loader = LocalAvatarLoader.current
    val pixels = with(LocalDensity.current) { size.roundToPx() }
    val url = network.avatarUrl
    val picture by produceState<ImageBitmap?>(null, url, loader, pixels) {
        value = if (url == null || loader == null) null else try {
            loader(url, pixels)?.asImageBitmap()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            android.util.Log.i("Bridges", "The mark of ${network.name} is unavailable: ${failure.message}")
            null
        }
    }
    return picture
}

/**
 * A network's mark: the picture its bridge gives, or its first letter. For places that name the network next to it, such
 * as its filter chip. Without [described] TalkBack skips it.
 */
@Composable
internal fun NetworkMark(network: BridgedNetwork, size: Dp, modifier: Modifier = Modifier, described: Boolean = true) {
    val density = LocalDensity.current
    val semantics = modifier.clearAndSetSemantics { if (described) contentDescription = network.name }
    val shown = networkPicture(network, size)
    if (shown != null) {
        Image(shown, contentDescription = null, contentScale = ContentScale.Crop, modifier = semantics.size(size).clip(CircleShape))
    } else {
        val (background, foreground) = avatarPalette(network.name)
        Box(semantics.size(size).background(background, CircleShape), contentAlignment = Alignment.Center) {
            // The letter belongs to the circle and doesn't grow with the font size.
            val fontSize = with(density) { (size * 0.6f).toSp() }
            Text(network.name.first().uppercase(), color = foreground, style = TextStyle(fontSize = fontSize, lineHeight = fontSize, fontWeight = FontWeight.Medium))
        }
    }
}

/**
 * [avatar] with the network's picture at one of its corners. A network whose bridge gives none (IRC's, for one) leaves the
 * avatar as it is: a lone letter there looks like somebody's profile picture. Its chip and Details still name it.
 */
@Composable
internal fun BridgedAvatar(network: BridgedNetwork?, mark: Dp, at: Alignment = Alignment.BottomEnd, avatar: @Composable () -> Unit) {
    Box {
        avatar()
        val picture = network?.let { networkPicture(it, mark) }
        if (network != null && picture != null) {
            Box(Modifier.align(at).background(MaterialTheme.colorScheme.surface, CircleShape).padding(2.dp)) {
                Image(picture, contentDescription = network.name, contentScale = ContentScale.Crop, modifier = Modifier.size(mark).clip(CircleShape))
            }
        }
    }
}
