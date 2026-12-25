package dev.send.matrix

import org.json.JSONArray
import org.json.JSONObject

/** The state event in which a Beeper bridge says what the network behind a room can do. */
internal const val ROOM_FEATURES_TYPE = "com.beeper.room_features"

/** Capability message types which aren't a `msgtype`. */
internal const val FEATURE_VOICE = "org.matrix.msc3245.voice"
internal const val FEATURE_GIF = "fi.mau.gif"
internal const val FEATURE_STICKER = "m.sticker"

/** What can be sent of one kind of file: MIME types or patterns to their support level, and the size limit. */
internal data class FileFeatures(val mimeTypes: Map<String, Int>, val maxSize: Long? = null)

/**
 * The content of [ROOM_FEATURES_TYPE], as far as Samtal offers the actions (mautrix-go `event/capabilities.go`). A support
 * level above 0 is partial or full support; anything else, or nothing said, is none. A room without the event has no
 * [RoomFeatures] at all, and nothing is held back there.
 */
internal data class RoomFeatures(
    val reply: Int = 0,
    val edit: Int = 0,
    val editMaxCount: Int? = null,
    /** Seconds. */
    val editMaxAge: Long? = null,
    val delete: Int = 0,
    /** Seconds. */
    val deleteMaxAge: Long? = null,
    val reaction: Int = 0,
    /** The only reactions the network takes; null for any emoji. */
    val allowedReactions: List<String>? = null,
    val poll: Int = 0,
    val location: Int = 0,
    val maxTextLength: Int? = null,
    val file: Map<String, FileFeatures> = emptyMap(),
) {
    val canReply get() = reply > 0
    val canReact get() = reaction > 0
    val canPoll get() = poll > 0
    val canSendLocation get() = location > 0

    /** [edited] is all that is known of earlier edits, so a limit above one can't be checked here. */
    fun canEdit(ageMillis: Long, edited: Boolean): Boolean =
        edit > 0 && within(ageMillis, editMaxAge) && !(edited && editMaxCount == 1)

    fun canDelete(ageMillis: Long): Boolean = delete > 0 && within(ageMillis, deleteMaxAge)

    private fun within(ageMillis: Long, maxSeconds: Long?) = maxSeconds == null || ageMillis / 1000 <= maxSeconds

    /** [key] spelled the way the network takes it (it can differ in the emoji variation selector), or null if it doesn't. */
    fun reactionKey(key: String): String? = when {
        !canReact -> null
        allowedReactions == null -> key
        else -> allowedReactions.firstOrNull { bare(it) == bare(key) }
    }

    /** Whether anything at all of [kind] can be sent. */
    fun canSend(kind: String): Boolean = file[kind]?.mimeTypes?.values?.any { it > 0 } == true

    fun checkFile(kind: String, mimeType: String, size: Long): FileCheck {
        val features = file[kind] ?: return FileCheck.Unsupported
        val wanted = baseType(mimeType)
        val level = listOf(wanted, wanted.substringBefore('/') + "/*", "*/*").firstNotNullOfOrNull { pattern ->
            features.mimeTypes.filterKeys { baseType(it) == pattern }.values.maxOrNull()
        }
        return when {
            level == null || level <= 0 -> FileCheck.Unsupported
            features.maxSize != null && size > features.maxSize -> FileCheck.TooLarge(features.maxSize)
            else -> FileCheck.Ok
        }
    }

    /** The capability a file of [mimeType] sent as an attachment falls under; audio goes out as a plain file. */
    fun attachmentKind(mimeType: String): String = when {
        baseType(mimeType) == "image/gif" && FEATURE_GIF in file -> FEATURE_GIF
        mimeType.startsWith("image/") -> "m.image"
        mimeType.startsWith("video/") -> "m.video"
        else -> "m.file"
    }

    fun toJson(): JSONObject = JSONObject()
        .put("reply", reply).put("edit", edit).putOpt("edit_max_count", editMaxCount).putOpt("edit_max_age", editMaxAge)
        .put("delete", delete).putOpt("delete_max_age", deleteMaxAge)
        .put("reaction", reaction).putOpt("allowed_reactions", allowedReactions?.let { JSONArray(it) })
        .put("poll", poll).put("location_message", location).putOpt("max_text_length", maxTextLength)
        .put("file", JSONObject().also { all ->
            file.forEach { (kind, features) ->
                all.put(kind, JSONObject().put("mime_types", JSONObject().also { types -> features.mimeTypes.forEach { (type, level) -> types.put(type, level) } }).putOpt("max_size", features.maxSize))
            }
        })

    private fun baseType(mimeType: String) = mimeType.substringBefore(';').trim().lowercase()

    private fun bare(emoji: String) = emoji.replace("️", "")
}

internal sealed interface FileCheck {
    data object Ok : FileCheck
    data object Unsupported : FileCheck
    data class TooLarge(val maxSize: Long) : FileCheck
}

/** Null when [content] is empty, which is how the event is taken back. */
internal fun parseRoomFeatures(content: JSONObject?): RoomFeatures? {
    if (content == null || content.length() == 0) return null
    fun positive(name: String): Long? = content.optLong(name).takeIf { it > 0 }
    val files = content.optJSONObject("file") ?: JSONObject()
    return RoomFeatures(
        reply = content.optInt("reply"),
        edit = content.optInt("edit"),
        editMaxCount = positive("edit_max_count")?.toInt(),
        editMaxAge = positive("edit_max_age"),
        delete = content.optInt("delete"),
        deleteMaxAge = positive("delete_max_age"),
        reaction = content.optInt("reaction"),
        allowedReactions = content.optJSONArray("allowed_reactions")?.let { list -> List(list.length()) { list.optString(it) }.filter { it.isNotEmpty() } },
        poll = content.optInt("poll"),
        location = content.optInt("location_message"),
        maxTextLength = positive("max_text_length")?.toInt(),
        file = files.keys().asSequence().associateWith { kind ->
            val features = files.optJSONObject(kind) ?: JSONObject()
            val types = features.optJSONObject("mime_types") ?: JSONObject()
            FileFeatures(types.keys().asSequence().associateWith { types.optInt(it) }, features.optLong("max_size").takeIf { it > 0 })
        },
    )
}
