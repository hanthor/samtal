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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/** State events that say which bridge a room belongs to; bridges set both, the second from before the proposal had a name. */
internal val BRIDGE_EVENT_TYPES = listOf("m.bridge", "uk.half-shot.bridge")

/** The state [RoomMarkStore] asks for. */
internal val ROOM_STATE_TYPES = BRIDGE_EVENT_TYPES + ROOM_FEATURES_TYPE

/** Bridges name their protocol after their software in places. */
private val PROTOCOL_IDS = mapOf("discordgo" to "discord", "slackgo" to "slack", "telegramgo" to "telegram", "gmessages" to "googlemessages")
private val PROTOCOL_NAMES = mapOf(
    "whatsapp" to "WhatsApp", "googlechat" to "Google Chat", "googlemessages" to "Google Messages", "imessage" to "iMessage", "irc" to "IRC",
    "linkedin" to "LinkedIn", "xmpp" to "XMPP", "sms" to "SMS",
)
private const val MAX_NETWORK_NAME = 40

/** Reads the content of a bridge's state event; null when the room is no longer bridged or it names no network. */
internal fun parseBridge(content: JSONObject?, sender: String? = null): BridgedNetwork? {
    val protocol = content?.optJSONObject("protocol") ?: return null
    fun text(json: JSONObject?, key: String) = (json?.opt(key) as? String)?.trim()?.take(MAX_NETWORK_NAME)?.ifBlank { null }
    val named = text(protocol, "displayname")
    val raw = (text(protocol, "id") ?: named ?: return null).lowercase()
    val id = PROTOCOL_IDS[raw] ?: raw
    return BridgedNetwork(
        id = id,
        name = named ?: PROTOCOL_NAMES[id] ?: id.replaceFirstChar { it.uppercase() },
        avatarUrl = (protocol.opt("avatar_url") as? String)?.takeIf { it.startsWith("mxc://") },
        part = text(content.optJSONObject("network"), "displayname"),
        botId = (content.opt("bridgebot") as? String)?.takeIf { it.startsWith("@") },
        // The second name tells a group chat without a name apart from a DM; the first calls both "dm".
        roomType = listOf("com.beeper.room_type.v2", "com.beeper.room_type").firstNotNullOfOrNull { (content.opt(it) as? String)?.ifBlank { null } },
        channel = content.optJSONObject("channel")?.opt("id") as? String,
        title = text(content.optJSONObject("channel"), "displayname"),
        picture = (content.optJSONObject("channel")?.opt("avatar_url") as? String)?.takeIf { it.startsWith("mxc://") },
        fromBot = sender != null && sender == content.opt("bridgebot"),
        login = (content.optJSONObject("channel")?.opt("fi.mau.receiver") as? String)?.ifBlank { null },
    )
}

internal fun BridgedNetwork.toJson(): JSONObject =
    JSONObject().put("id", id).put("name", name).put("avatar", avatarUrl).put("part", part).put("bot", botId).put("type", roomType).put("channel", channel).put("title", title).put("picture", picture).put("fromBot", fromBot).put("login", login)

internal fun bridgeFromJson(json: JSONObject): BridgedNetwork {
    fun text(key: String) = json.opt(key) as? String
    return BridgedNetwork(json.getString("id"), json.getString("name"), text("avatar"), text("part"), text("bot"), text("type"), text("channel"), text("title"), text("picture"), json.optBoolean("fromBot"), text("login"))
}

/**
 * How a bridge's person is known on their network, from their profile's bridge metadata
 * (`com.beeper.bridge.identifiers`, else `remote_id`): a username, phone number or email,
 * never the Beeper Matrix ID. `tel:`/`mailto:` prefixes are dropped for showing.
 */
internal fun bridgeIdentifiers(profile: JSONObject?): List<String> {
    if (profile == null) return emptyList()
    val listed = profile.optJSONArray("com.beeper.bridge.identifiers")
    val raw = buildList {
        if (listed != null) for (i in 0 until listed.length()) (listed.opt(i) as? String)?.let(::add)
        (profile.opt("com.beeper.bridge.remote_id") as? String)?.let(::add)
    }
    return raw.map { it.trim().removePrefix("tel:").removePrefix("mailto:") }
        .filter { it.isNotBlank() && !it.startsWith("@") || it.contains('@') && !it.endsWith(":beeper.local") }
        .distinct()
}

/** Someone a room without a name is called after. */
internal data class NamedMember(val userId: String, val name: String?)

/**
 * The one person a bridged conversation is with; null for a group. [members] are those the room is called after, [people]
 * how many are in it, this account and the bot among them.
 *
 * The bridge's bot is in every such room, and often left out of the members while still counted: the SDK then calls a
 * conversation with Maya "Maya, and 2 others", and doesn't take it for a direct one without `m.direct`.
 */
internal fun bridgedContact(members: List<NamedMember>, people: Int, bridge: BridgedNetwork, service: Collection<String> = emptyList()): NamedMember? {
    // The room may say which members are bots and the like; the bridge's own bot is one even where it doesn't.
    val others = members.filter { it.userId != bridge.botId && it.userId !in service }
    // A bridge that says nothing about the kind: one other person, and nobody else counted, is as good.
    val direct = bridge.roomType == "dm" || (bridge.roomType == null && others.size == 1 && people <= 3)
    if (!direct) return null
    // This account's own user on the network can be in the room too; the other one is the conversation's.
    return others.singleOrNull() ?: bridge.channel?.let { channel -> others.singleOrNull { it.userId.substringBefore(':').endsWith("_$channel", ignoreCase = true) } }
}

/** Where Beeper keeps the bots and contacts of an account's own bridges; nobody else has an address there. */
private const val BEEPER_BRIDGES = ":beeper.local"

/**
 * Whether [bridge]'s word is enough to take a room for the direct conversation with [userId], where the account itself
 * doesn't say so. Believed from anybody, a room's admin could pass it off as the user's chat with another member, and
 * read what is meant for them alone. So only the bot itself is believed, and only a bridge of the account's own
 * [beeper] account; a bridge elsewhere puts its conversations in the account's list of direct ones.
 */
internal fun saysDirect(bridge: BridgedNetwork, userId: String, beeper: Boolean): Boolean =
    beeper && bridge.fromBot && bridge.botId?.endsWith(BEEPER_BRIDGES) == true && userId.endsWith(BEEPER_BRIDGES)

/** [name] as a person's: null for nothing, a Matrix ID or its local part, or what the SDK says of a room with nobody to name. */
private fun human(name: String?, userId: String): String? {
    val trimmed = name?.trim()?.ifBlank { null } ?: return null
    val none = trimmed.startsWith("@") || trimmed.startsWith("!") || trimmed == userId.removePrefix("@").substringBefore(':') ||
        trimmed.startsWith("Empty Room", ignoreCase = true) || PEOPLE_ONLY.matches(trimmed)
    return trimmed.takeUnless { none }
}

/** The SDK's own wording, whatever the app's language. */
private val AND_OTHERS = Regex(""",? and \d+ others$""")
private val PEOPLE_ONLY = Regex("""\d+ people""")

/**
 * What a conversation with [userId] is called: the name the room's summary gives them ([heroName]), else the one they
 * have as a member ([memberName]), else the SDK's name for the room without its count of others, else the bridge's.
 * Null when none of them names a person.
 */
internal fun contactTitle(userId: String, heroName: String?, memberName: String?, sdkName: String, bridgeName: String?): String? =
    human(heroName, userId) ?: human(memberName, userId) ?: human(AND_OTHERS.replace(sdkName, ""), userId) ?: human(bridgeName, userId)

/**
 * The name of a bridged group that has none of its own, without the bridge's bot among [members]; the SDK's [name] when
 * there is no bot or nobody else to name. [others] is how many people are in the room besides this account and the bot.
 */
internal fun nameWithoutBot(name: String, hasOwnName: Boolean, members: List<NamedMember>, others: Int, botId: String?): String {
    if (hasOwnName || botId == null) return name
    // Rather the SDK's name, which may have found them elsewhere, than a Matrix ID.
    val names = members.filter { it.userId != botId }.map { it.name?.ifBlank { null } ?: return name }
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

/**
 * Decoded network marks by URL and size, as avatars are kept ([Avatar]): there are only a
 * handful of networks, but a mark sits on every bridged row, and without this each row that
 * scrolled back into the list fetched the same thumbnail through the SDK and decoded it
 * again — a thousand bridged rows meant a thousand fetches and decodes of perhaps ten
 * pictures, and the letter flashed in place of the mark meanwhile. Bounded like avatars,
 * though marks are small (18 dp on a row); a failure is not kept, so it is retried when the
 * mark is next shown, as before.
 */
private val NetworkPictures = ByteBoundedCache<ImageBitmap>(2L * 1024 * 1024, 64) { it.width.toLong() * it.height * 4 }

/** Drops every decoded network mark kept between screens; see [forgetDecodedPictures]. */
internal fun forgetNetworkPictures() = NetworkPictures.clear()

/** The picture a network's bridge gives, once it is there; null without one. */
@Composable
private fun networkPicture(network: BridgedNetwork, size: Dp): ImageBitmap? {
    val loader = LocalAvatarLoader.current
    val pixels = with(LocalDensity.current) { size.roundToPx() }
    val url = network.avatarUrl
    val key = url?.let { "$it@$pixels" }
    val picture by produceState<ImageBitmap?>(key?.let { NetworkPictures.get(it) }, key, loader) {
        val kept = key?.let { NetworkPictures.get(it) }
        if (kept != null) {
            value = kept
            return@produceState
        }
        if (url == null || loader == null || key == null) {
            value = null
            return@produceState
        }
        value = try {
            loader(url, pixels)?.asImageBitmap()?.also { NetworkPictures.put(key, it) }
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
 * avatar as it is: a lone letter there looks like somebody's profile picture. So does [SendSettings.networkMarks] when
 * it is off. Its chip and Details still name it.
 */
@Composable
internal fun BridgedAvatar(network: BridgedNetwork?, mark: Dp, at: Alignment = Alignment.BottomEnd, avatar: @Composable () -> Unit) {
    Box {
        avatar()
        val context = LocalContext.current
        val wanted by remember(context) { SendSettings.get(context) }.networkMarks.collectAsState()
        val picture = network?.takeIf { wanted }?.let { networkPicture(it, mark) }
        if (network != null && picture != null) {
            Box(Modifier.align(at).background(MaterialTheme.colorScheme.surface, CircleShape).padding(2.dp)) {
                Image(picture, contentDescription = network.name, contentScale = ContentScale.Crop, modifier = Modifier.size(mark).clip(CircleShape))
            }
        }
    }
}
