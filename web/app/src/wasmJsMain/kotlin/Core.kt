@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.send.matrix

import kotlin.js.Promise
import kotlinx.serialization.Serializable

/** web/core: the Matrix Rust SDK, which index.html loads before this. */
@JsName("samtalCore")
internal external object Core {
    fun signInWays(typed: String): Promise<JsString>
    fun ssoAddress(homeserver: String, back: String): Promise<JsString>
    fun signInWithPassword(homeserver: String, user: String, password: String, store: String): Promise<CoreSession>
    fun signInWithToken(homeserver: String, token: String, store: String): Promise<CoreSession>
    fun restore(saved: String): Promise<CoreSession>
}

internal external interface CoreSession : JsAny {
    fun userId(): String
    fun saved(store: String): String?
    fun onTokens(changed: (signedOut: Boolean) -> Unit)
    fun onRooms(changed: (String) -> Unit, protocol: Int)
    fun openRoom(id: String, changed: (String) -> Unit, typing: (String) -> Unit): Promise<JsAny?>
    fun closeRoom()
    fun older(room: String): Promise<JsBoolean>
    fun send(room: String, text: String, replyTo: String?): Promise<JsAny?>
    fun sendFile(room: String, name: String, mime: String, bytes: JsAny, width: Int, height: Int, caption: String?, replyTo: String?): Promise<JsAny?>
    fun react(room: String, id: String, emoji: String): Promise<JsAny?>
    fun edit(room: String, id: String, text: String): Promise<JsAny?>
    fun delete(room: String, id: String): Promise<JsAny?>
    fun retry(room: String, id: String): Promise<JsAny?>
    fun media(room: String, id: String, small: Boolean): Promise<JsAny>
    fun markRead(room: String): Promise<JsAny?>
    fun picture(url: String, size: Int): Promise<JsAny>
    fun recover(key: String): Promise<JsAny?>
    fun recoveryState(): String
    fun signOut(): Promise<JsAny?>
    fun onRings(changed: (String) -> Unit)
    fun declineCall(room: String, ring: String): Promise<JsAny?>
    fun people(room: String): Promise<JsString>
    fun findPeople(words: String): Promise<JsString>
    fun startChat(people: JsArray<JsString>, name: String?): Promise<JsString>
    fun accept(room: String): Promise<JsAny?>
    fun leave(room: String): Promise<JsAny?>
    fun block(room: String, person: String, report: Boolean): Promise<JsAny?>
    fun pin(room: String, on: Boolean): Promise<JsAny?>
    fun archive(room: String, on: Boolean): Promise<JsAny?>
    fun markUnread(room: String, on: Boolean): Promise<JsAny?>
    fun mute(room: String, on: Boolean): Promise<JsAny?>
    fun forward(room: String, id: String, to: String): Promise<JsAny?>
    fun sendVoice(room: String, name: String, mime: String, bytes: JsAny, millis: Double, levels: JsAny, replyTo: String?): Promise<JsAny?>
    fun onNews(changed: (String) -> Unit): Promise<JsAny?>
    fun profile(): Promise<JsString>
    fun setName(name: String): Promise<JsAny?>
    fun setPicture(mime: String, bytes: JsAny): Promise<JsAny?>
    fun removePicture(): Promise<JsAny?>
    fun blocked(): Promise<JsString>
    fun unblock(person: String): Promise<JsAny?>
    fun showRead(on: Boolean)
    fun setTyping(room: String, on: Boolean): Promise<JsAny?>
    fun devices(): Promise<JsString>
    fun signOutDevice(id: String, password: String?, session: String?): Promise<JsString>
    fun openSearch(changed: (String) -> Unit)
    fun search(words: String)
    fun closeSearch()
    fun startPoll(room: String, question: String, answers: JsArray<JsString>, several: Boolean, open: Boolean): Promise<JsAny?>
    fun vote(room: String, poll: String, answers: JsArray<JsString>): Promise<JsAny?>
    fun endPoll(room: String, poll: String, text: String): Promise<JsAny?>
}

@Serializable
internal class SignInWays(val password: Boolean, val sso: Boolean, val homeserver: String)

/**
 * One conversation-list hand-over, protocol 2 (web/core's `RoomsHand`): [full] the whole list, or
 * [changed] the rooms that changed or arrived, each at its place in the new list, and [removed] the
 * ids that left. [seq] counts hand-overs of one subscription; a gap means one was missed and the
 * list held here can no longer be trusted, so the whole list is asked for again. [count] is how
 * long the new list is, checked against what applying the delta made.
 */
@Serializable
internal class CoreRoomsHand(
    val v: Int, val seq: Long, val recovery: String, val count: Int,
    val full: List<CoreRoom>? = null, val changed: List<CoreRoomAt>? = null, val removed: List<String> = emptyList(),
)

@Serializable
internal class CoreRoomAt(val at: Int, val room: CoreRoom)

@Serializable
internal data class CoreRoom(
    val id: String, val name: String, val encrypted: Boolean, val direct: Boolean, val invited: Boolean, val kind: String?, val text: String?, val own: Boolean,
    val sender: String?, val failed: Boolean, val timestamp: Double?, val unread: Int, val markedUnread: Boolean, val pinned: Boolean, val archived: Boolean,
    val call: Boolean, val onCall: Int, val avatar: String?, val muted: Boolean, val person: String?, val inviter: String?, val inviterName: String?, val people: Int,
)

@Serializable
internal class CoreAttachment(val name: String, val mime: String?, val size: Double?, val width: Double?, val height: Double?, val preview: Boolean, val duration: Double? = null, val levels: List<Float>? = null)

/** Someone the server's directory has. */
@Serializable
internal class CorePerson(val id: String, val name: String? = null, val avatar: String? = null)

/** How others see this account. */
@Serializable
internal class CoreProfile(val name: String? = null, val avatar: String? = null)

@Serializable
internal class CoreDevice(val id: String, val name: String? = null, val seen: Double? = null, val ip: String? = null, val current: Boolean)

/** Where signing a device out stands: "done", or "password" or "page" to confirm it with. */
@Serializable
internal class CoreSignOut(val step: String, val session: String? = null, val wrong: Boolean = false, val page: String? = null)

/** A message to tell of. */
@Serializable
internal class CoreNews(val room: String, val id: String, val sender: String, val name: String?, val kind: String, val text: String)

@Serializable
internal class CoreHit(val room: String, val id: String, val sender: String, val name: String?, val text: String, val timestamp: Double)

@Serializable
internal class CoreFound(val query: String, val hits: List<CoreHit>, val loading: Boolean)

/** [sender] is null while the message loads and empty when it can't be had. */
@Serializable
internal class CoreQuote(val id: String, val sender: String?, val senderName: String?, val kind: String?, val text: String)

@Serializable
internal class CoreReaction(val emoji: String, val count: Int, val own: Boolean)

@Serializable
internal class CoreMessage(
    val key: String, val id: String, val sender: String, val senderName: String?, val avatar: String?, val own: Boolean, val timestamp: Double,
    val kind: String, val text: String, val edited: Boolean, val state: String, val reactions: List<CoreReaction>,
    val reply: CoreQuote?, val attachment: CoreAttachment?, val editable: Boolean, val call: CoreCall? = null, val poll: CorePoll? = null,
) {
    val name: String get() = nameOf(sender, senderName)
    /** The server has it: it can be answered and reacted to. */
    val sent: Boolean get() = id.startsWith("$")
    val deleted: Boolean get() = kind == "deleted"
    val readable: Boolean get() = !deleted && kind != "undecryptable" && kind != "call"
    /** What was written, also under a picture or beside a file. */
    val words: String get() = when {
        attachment != null -> text.takeIf { it != attachment.name }.orEmpty()
        kind == "text" || kind == "emote" -> text
        else -> ""
    }
    val at: Long get() = timestamp.toLong()
}

@Serializable
internal class CoreAnswer(val id: String, val text: String)

@Serializable
internal class CorePoll(val answers: List<CoreAnswer>, val votes: Map<String, List<String>>, val most: Int, val open: Boolean, val ended: Boolean) {
    fun shown(question: String) = Poll(question, answers.map { PollOption(it.id, it.text) }, votes, most, disclosed = open, ended = ended)
}

@Serializable
internal class CoreCall(val video: Boolean, val declined: Boolean, val ongoing: Boolean, val joined: Boolean)

@Serializable
internal class CoreCallChange(val at: Double, val device: String, val user: String, val joined: Boolean)

@Serializable
internal class CoreMessages(val messages: List<CoreMessage>, val callChanges: List<CoreCallChange>) {
    /** What became of each call, by its message, worked out as on the phone. */
    fun calls(me: String): Map<String, CallEvent> {
        val rings = messages.filter { it.call != null }
        val changes = callChanges.map { CallMemberChange(it.at.toLong(), it.device, it.user, it.joined) }
        return rings.withIndex().associate { (at, ring) ->
            val call = ring.call!!
            val (answered, duration) = callOutcome(ring.at, rings.getOrNull(at + 1)?.at, ring.sender, me, changes)
            ring.key to CallEvent(call.video, outgoing = ring.own, ongoing = call.ongoing, joined = call.joined, declined = call.declined, answered = answered, durationMillis = duration)
        }
    }
}

internal fun nameOf(sender: String, name: String?) = name?.takeIf { it.isNotBlank() } ?: sender.removePrefix("@").substringBefore(':')

internal fun CoreQuote.shown(me: String): ReplyQuote = ReplyQuote(
    eventId = id, own = sender == me, text = said(kind, text, sender?.let { nameOf(it, senderName) }),
    sender = sender?.let { if (it.isEmpty()) str(R.string.original_message) else nameOf(it, senderName) },
)

/** What a message says in words, for the ones the web app only names. */
internal fun said(kind: String?, text: String?, sender: String?): String? = when (kind) {
    null, "other" -> null
    "text" -> text
    "emote" -> "* ${sender.orEmpty()} ${text.orEmpty()}"
    "image" -> text?.ifBlank { null } ?: str(R.string.photo)
    "video" -> text?.ifBlank { null } ?: str(R.string.video)
    "audio" -> text?.ifBlank { null } ?: str(R.string.audio)
    "voice" -> text?.ifBlank { null } ?: str(R.string.voice_message)
    "file" -> text?.ifBlank { null } ?: str(R.string.file)
    "location" -> str(R.string.location)
    "sticker" -> str(R.string.sticker)
    "poll" -> text?.ifBlank { null }?.let(::pollSummary) ?: str(R.string.poll)
    "deleted" -> str(R.string.message_deleted)
    "call" -> str(R.string.call)
    else -> str(R.string.encrypted_message_not_decrypted_yet)
}

internal fun CoreRoom.toRoom(): MatrixRoom {
    val words = said(kind, text, sender)
    return MatrixRoom(
        id = id, name = name, encrypted = encrypted, direct = direct,
        lastMessage = when {
            words == null -> null
            own -> str(R.string.you_2, words)
            direct || sender == null || kind == "emote" -> words
            else -> "$sender: $words"
        },
        lastTimestampMillis = timestamp?.toLong(), unreadCount = unread, callActive = call, pinned = pinned, archived = archived,
        markedUnread = markedUnread, dmUserId = person.takeIf { direct }, avatarUrl = avatar, lastMessageFailed = failed, lastMessageOwn = own,
    )
}

internal fun CoreRoom.toRequest() = MessageRequest(
    roomId = id, name = name, direct = direct, encrypted = encrypted, inviterId = inviter, inviterName = inviter?.let { nameOf(it, inviterName) } ?: name,
    inviterAvatarUrl = avatar.takeIf { direct }, memberCount = people,
)
