package dev.send.matrix

data class MatrixRoom(
    val id: String,
    val name: String,
    val encrypted: Boolean,
    val direct: Boolean,
    /** Human-readable summary of the room's latest event, or null when there is nothing to show. */
    val lastMessage: String? = null,
    /** How parts of [lastMessage] look: bold, struck through and so on. */
    val lastMessageSpans: List<TextSpan> = emptyList(),
    val lastTimestampMillis: Long? = null,
    val unreadCount: Int = 0,
    /** A MatrixRTC call is running in the room (`RoomInfo.hasRoomCall`). */
    val callActive: Boolean = false,
    /** Who is in that call (`activeRoomCallParticipants`), this account included when it joined. */
    val callParticipants: List<String> = emptyList(),
    /** The call's members agree on video (`activeRoomCallConsensusIntent`). */
    val callVideo: Boolean = false,
    /** Pinned to the top of the list: the room's `m.favourite` tag. */
    val pinned: Boolean = false,
    /** Archived out of the main list: the room's `m.lowpriority` tag, or on Beeper its done marker. */
    val archived: Boolean = false,
    /** Marked unread by the user (`m.marked_unread`), or a thread has unread replies; independent of [unreadCount]. */
    val markedUnread: Boolean = false,
    /** For a DM, the other person's Matrix ID (the room's single hero); null for groups. */
    val dmUserId: String? = null,
    /** [direct] only because its bridge says so: Matrix itself doesn't count it as a chat of two. */
    val directByBridge: Boolean = false,
    /** Room avatar (`m.room.avatar`), or for a DM without one the other person's avatar; `mxc://` URL. */
    val avatarUrl: String? = null,
    /** [lastMessage] is an own message that couldn't be sent. */
    val lastMessageFailed: Boolean = false,
    /** The room's `u.` tags. */
    val labels: Set<String> = emptySet(),
    /** One of [labels] keeps it out of the main list. */
    val hiddenByLabel: Boolean = false,
    /** The network a bridge brings it from; null for a conversation on Matrix itself. */
    val bridge: BridgedNetwork? = null,
    /** Its account's server brings everything through bridges (Beeper), groups as much as chats of two. */
    val bridgedAccount: Boolean = false,
    /** [lastMessage] is this account's own. */
    val lastMessageOwn: Boolean = false,
    /** [lastMessage] is still on its way out: [lastTimestampMillis] is this phone's, not yet the homeserver's. */
    val lastMessageSending: Boolean = false,
    /** Snoozed: out of the list until then ([withSnoozes]). */
    val snoozedUntilMillis: Long? = null,
    /** A question left open here ([withNudges]). */
    val nudge: Nudge? = null,
    /** [lastMessage] is a draft ([withDrafts]). */
    val hasDraft: Boolean = false,
    /** The room was closed and points to this one, which takes its place. */
    val movedTo: String? = null,
    /** The room this one says it took the place of. */
    val movedFrom: String? = null,
    /** The list shows the room it moved to instead ([withReplaced]). */
    val replaced: Boolean = false,
    /** How many have joined, this account included; 0 while that isn't known. */
    val people: Int = 0,
    /** How many are invited and haven't joined yet; 0 while that isn't known. */
    val invited: Int = 0,
    /** The same room in other accounts, where one row stands for all of them ([oneRowPerRoom]). */
    val alsoIn: List<MatrixRoom> = emptyList(),
)

/** Unread for the list: new messages, or marked unread by the user. */
internal val MatrixRoom.isUnread: Boolean get() = unreadCount > 0 || markedUnread

/**
 * What conversation details reloads for: who is in the room and what the page calls it. The whole room entry
 * changes with every message (its snippet, time and unread count), and reloading details reads every member
 * again — a hundred chunks and a sort of ten thousand people in a big group, per message, while the page is open.
 * A message alone changes none of these; someone joining, leaving or being invited, a rename or a new picture do.
 */
internal val MatrixRoom.detailsKey: List<Any?>
    get() = listOf(id, name, avatarUrl, direct, directByBridge, dmUserId, encrypted, people, invited, bridge)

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
    /** What the bridge calls this kind of conversation: `dm`, `group_dm`, `space`; null or empty when it doesn't say. */
    val roomType: String? = null,
    /** The conversation's ID on the network; for a conversation with one person, often theirs. */
    val channel: String? = null,
    /** What the bridge calls the conversation and pictures it with, where it says. */
    val title: String? = null,
    val picture: String? = null,
    /** The bot named here said all this itself; whoever may change a room's settings can write it too. */
    val fromBot: Boolean = false,
    /** The account on the network that this conversation belongs to, for someone with several; bridges want it told. */
    val login: String? = null,
) {
    /** The bot, where it is certain that it is one: what it adds to messages is believed. */
    val trustedBot: String? get() = botId?.takeIf { fromBot }
}

/** A question left open for days, brought up on its row in the list, as Messages and Gmail do. */
data class Nudge(val kind: Kind, val days: Int) {
    enum class Kind { Reply, FollowUp }

    val text: String get() = when (kind) {
        Kind.Reply -> plural(R.plurals.received_days_ago_reply, days)
        Kind.FollowUp -> plural(R.plurals.sent_days_ago_follow_up, days)
    }
}
