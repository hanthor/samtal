package dev.send.matrix

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/** The room in an [accountKey], as [splitAccountKey] has it, without taking the key apart where it is the room's own. */
private fun roomIdOf(id: String): String =
    if (id.length > 13 && id[12] == '|' && (0 until 12).all { id[it] in '0'..'9' || id[it] in 'a'..'f' }) id.substring(13) else id

/** This conversation as every account in the row has it, the one it opens in first. */
internal val MatrixRoom.copies: List<MatrixRoom> get() = if (alsoIn.isEmpty()) listOf(this) else listOf(this) + alsoIn

/** Whether [ids] has this conversation in every account of the row: one that still notifies isn't muted. */
internal fun MatrixRoom.allIn(ids: Set<String>): Boolean = copies.all { it.id in ids }

/**
 * [rooms] of several accounts with one row for each room, in the place of its first; the other accounts' are its
 * [MatrixRoom.alsoIn]. The same person met in two rooms stays two conversations. The row opens in the account that is
 * in [openRoomId] already, or has a draft there, or wrote there last ([sendAs], by room), or else the first.
 *
 * What was read in one account is read: nobody has to read a message twice.
 */
internal fun oneRowPerRoom(rooms: List<MatrixRoom>, sendAs: Map<String, String> = emptyMap(), openRoomId: String? = null): List<MatrixRoom> {
    // Where no two accounts share a conversation there is one row each already, and grouping every
    // conversation to find that out (a map entry and a list apiece, on every recomposition) is the cost.
    val seen = HashSet<String>(rooms.size)
    var shared = false
    for (room in rooms) if (!seen.add(roomIdOf(room.id))) {
        shared = true
        break
    }
    if (!shared) return rooms
    val byRoom = rooms.groupBy { splitAccountKey(it.id).second }
    return byRoom.map { (roomId, same) ->
        if (same.size == 1) return@map same.single()
        val shown = same.firstOrNull { it.id == openRoomId } ?: same.firstOrNull { it.hasDraft }
            ?: same.firstOrNull { splitAccountKey(it.id).first == sendAs[roomId] } ?: same.minBy { splitAccountKey(it.id).first != FIRST_ACCOUNT }
        // The newest as one of them has it already; what one of these accounts wrote says "You".
        val newest = if (shown.hasDraft) shown else same.sortedWith(compareByDescending<MatrixRoom> { it.lastTimestampMillis ?: 0L }.thenByDescending { it.lastMessageOwn }.thenByDescending { it.id == shown.id }).first()
        val unread = same.all { it.isUnread }
        val count = if (unread) same.minOf { it.unreadCount } else 0
        fun MatrixRoom.together() = copy(
            unreadCount = count, markedUnread = unread && (count == 0 || markedUnread), pinned = same.any { it.pinned }, labels = same.flatMapTo(LinkedHashSet()) { it.labels },
        )
        shown.together().copy(
            lastMessage = newest.lastMessage, lastMessageSpans = newest.lastMessageSpans, lastTimestampMillis = newest.lastTimestampMillis,
            lastMessageFailed = newest.lastMessageFailed, lastMessageOwn = newest.lastMessageOwn, lastMessageSending = newest.lastMessageSending,
            nudge = newest.nudge, bridge = shown.bridge ?: same.firstNotNullOfOrNull { it.bridge }, avatarUrl = shown.avatarUrl,
            alsoIn = same.filter { it.id != shown.id }.map { it.together() },
        )
    }
}

/** Which of an open room's accounts to write from. */
internal class SenderChoice(
    /** The accounts that are in the room, the one writing now included. */
    val accountIds: List<String>,
    /** Goes on in that account, with what was typed so far. */
    val onPick: (accountId: String, typed: String) -> Unit,
)

/** The accounts among [accounts] that have [roomId] in their list; one that has it locked or in the Trash isn't named. */
internal fun accountsInRoom(accounts: List<MatrixRepository>, roomId: String, lockedRooms: Set<String>, current: String): Flow<List<String>> =
    if (accounts.isEmpty()) flowOf(emptyList()) else combine(
        accounts.map { account ->
            combine(account.joinedRooms, account.trashed) { rooms, trashed ->
                account.accountId.takeIf { it == current || (rooms.any { it.id == roomId } && roomId !in trashed && accountKey(account.accountId, roomId) !in lockedRooms) }
            }.distinctUntilChanged()
        },
    ) { it.filterNotNull() }.map { it.distinct() }.distinctUntilChanged()

/**
 * The picture of the account that writes, in the composer; a tap offers the others in this room. Nothing where only one
 * account is. [mayPick] is asked first: what is attached can't come along.
 */
@Composable
internal fun SenderPicker(senders: SenderChoice, typed: String, mayPick: () -> Boolean, modifier: Modifier = Modifier) {
    val choice = LocalAccountChoice.current ?: return
    val current = choice.current ?: return
    val entries = choice.entries.filter { it.id in senders.accountIds || it.id == current.id }
    if (entries.size < 2) return
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        IconButton(
            onClick = { if (mayPick()) open = true },
            modifier = Modifier.semantics { contentDescription = str(R.string.send_as_change_account, choice.labelOf(current.id)) },
        ) { Box(Modifier.clearAndSetSemantics {}) { AccountAvatar(current, 28.dp) } }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            entries.forEach { entry ->
                val writing = entry.id == current.id
                DropdownMenuItem(
                    text = { AccountNames(entry, Modifier.padding(vertical = 4.dp)) },
                    leadingIcon = { AccountAvatar(entry, 32.dp) },
                    trailingIcon = if (!writing) null else ({ Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(20.dp)) }),
                    onClick = {
                        open = false
                        if (!writing) senders.onPick(entry.id, typed)
                    },
                    modifier = Modifier.semantics { selected = writing },
                )
            }
        }
    }
}
