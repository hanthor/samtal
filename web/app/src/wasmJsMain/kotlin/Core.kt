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
    fun onRooms(changed: (String) -> Unit)
    fun openRoom(id: String, changed: (String) -> Unit): Promise<JsAny?>
    fun closeRoom()
    fun older(): Promise<JsBoolean>
    fun send(text: String): Promise<JsAny?>
    fun markRead(): Promise<JsAny?>
    fun picture(url: String, size: Int): Promise<JsAny>
    fun recover(key: String): Promise<JsAny?>
    fun recoveryState(): String
    fun signOut(): Promise<JsAny?>
}

@Serializable
internal class SignInWays(val password: Boolean, val sso: Boolean, val homeserver: String)

@Serializable
internal class CoreRoom(
    val id: String, val name: String, val encrypted: Boolean, val direct: Boolean, val invited: Boolean, val kind: String?, val text: String?, val own: Boolean,
    val sender: String?, val failed: Boolean, val timestamp: Double?, val unread: Int, val markedUnread: Boolean, val pinned: Boolean, val archived: Boolean,
    val call: Boolean, val avatar: String?,
)

@Serializable
internal class CoreMessage(
    val key: String, val id: String?, val sender: String, val senderName: String?, val avatar: String?, val own: Boolean, val timestamp: Double,
    val kind: String, val text: String, val edited: Boolean, val state: String, val reactions: List<String>,
) {
    val name: String get() = senderName?.takeIf { it.isNotBlank() } ?: sender.removePrefix("@").substringBefore(':')
    val at: Long get() = timestamp.toLong()
}

/** What a message says in words, for the ones the web app only names. */
internal fun said(kind: String?, text: String?, sender: String?): String? = when (kind) {
    null, "other" -> null
    "text" -> text
    "emote" -> "* ${sender.orEmpty()} ${text.orEmpty()}"
    "image" -> str(R.string.photo)
    "video" -> str(R.string.video)
    "audio" -> str(R.string.audio)
    "file" -> text?.ifBlank { null } ?: str(R.string.file)
    "location" -> str(R.string.location)
    "sticker" -> str(R.string.sticker)
    "poll" -> str(R.string.poll)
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
        markedUnread = markedUnread, avatarUrl = avatar, lastMessageFailed = failed, lastMessageOwn = own,
    )
}
