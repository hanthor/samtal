/*
 * Copyright (c) 2026 Element Creations Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package dev.send.matrix.calls.backend

import io.element.android.call.api.ElementCallDispatchers
import io.element.android.call.api.ElementCallRoomContext
import io.element.android.call.api.ElementCallRoomContextProvider
import io.element.android.call.api.ElementCallRoomMember
import io.element.android.call.api.rtc.id.RoomId
import io.element.android.call.api.rtc.id.UserId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.Room
import timber.log.Timber

/**
 * The uncached default [ElementCallRoomContextProvider] over a Rust SDK [Client], for a host that has nothing
 * better: the room's name, whether it is a DM, and its members' names and avatars, re-read from the SDK each
 * time the room info changes.
 *
 * Element X does not use it. Its room cache reads members from disk before the network and applies its own
 * display-name fallbacks, which are product decisions; that is why the room context is a port (plan §4.3)
 * and this is only the default behind it.
 */
class SdkElementCallRoomContext(
    private val client: Client,
    private val dispatchers: ElementCallDispatchers = ElementCallDispatchers.Default,
) : ElementCallRoomContextProvider {
    /** Emits nothing for a room the client is not joined to: a provider that knows nothing says nothing. */
    override fun roomContext(roomId: RoomId): Flow<ElementCallRoomContext> = flow {
        val room = withContext(dispatchers.io) {
            runCatchingExceptions { client.getRoom(roomId.value) }.getOrNull()
        }
        if (room == null) {
            Timber.w("ElementCallMatrix: $roomId is not a joined room, no room context for the call")
            return@flow
        }
        // The first read may fetch the members from the homeserver, which a room we are joined to but have
        // never opened needs. Later reads stay in the store: a room info update is not a reason to hit the
        // network again. Nor is it a reason to re-read the whole member list from the store: during a call
        // the info changes for unread counts, the latest event and call participants, none of which move a
        // member's name or picture, and converting every member again for each of those is the whole room
        // paid per update. Members are re-read when the membership signature moves (joined/invited counts
        // or a hero's name or picture), and at most a minute stale otherwise, so a rename the signature
        // cannot see still lands. An update that changes nothing the call shows emits nothing.
        var hasLoadedMembers = false
        var members: Map<UserId, ElementCallRoomMember> = emptyMap()
        var emitted: ElementCallRoomContext? = null
        val gate = CallMemberReloadGate(MEMBER_MAX_AGE_MS)
        emitAll(
            room.roomInfoUpdates(dispatchers).map { info ->
                val signature = buildString {
                    append(info.joinedMembersCount).append('/').append(info.invitedMembersCount)
                    for (hero in info.heroes) {
                        append('/').append(hero.userId).append(':').append(hero.displayName).append(':').append(hero.avatarUrl)
                    }
                }
                if (gate.shouldReload(signature, System.currentTimeMillis())) {
                    val loaded = room.loadMembers(roomId, fromStoreOnly = hasLoadedMembers)
                    if (loaded == null) {
                        // Keep the names already showing and try again on the next update, rather than
                        // blanking every member for one failed read.
                        gate.forget()
                    } else {
                        members = loaded
                        hasLoadedMembers = true
                    }
                }
                val context = ElementCallRoomContext(
                    displayName = info.displayName,
                    isDm = info.isDm,
                    members = members,
                )
                val last = emitted
                if (last != null && last.displayName == context.displayName && last.isDm == context.isDm &&
                    last.members === context.members
                ) {
                    null
                } else {
                    emitted = context
                    context
                }
            }.filterNotNull()
        )
    }

    /** The members as the store has them, or null when they could not be read at all. */
    private suspend fun Room.loadMembers(roomId: RoomId, fromStoreOnly: Boolean): Map<UserId, ElementCallRoomMember>? =
        withContext(dispatchers.io) {
            runCatchingExceptions {
                val iterator = if (fromStoreOnly) membersNoSync() else members()
                iterator.use { it.nextChunk(it.len()).orEmpty() }
                    .mapNotNull { member ->
                        val userId = runCatchingExceptions { UserId(member.userId) }.getOrNull() ?: return@mapNotNull null
                        userId to ElementCallRoomMember(
                            userId = userId,
                            displayName = member.displayName,
                            avatarUrl = member.avatarUrl,
                        )
                    }
                    .toMap()
            }.onFailure {
                Timber.w(it, "ElementCallMatrix: cannot load the members of $roomId")
            }.getOrNull()
        }
}

/** How stale a call's member names and pictures may be before an info update re-reads them anyway. */
private const val MEMBER_MAX_AGE_MS = 60_000L

/**
 * Whether a room info update is worth re-reading the member list for: the first read, a changed membership
 * [signature] (joined/invited counts and the heroes' names and pictures, as the caller builds it), or a list
 * older than [maxAgeMillis]. Everything else the info carries — unread counts, the latest event, who is in
 * the call — leaves every member as they were, and re-reading them is converting the whole room again.
 */
internal class CallMemberReloadGate(private val maxAgeMillis: Long) {
    private var signature: String? = null
    private var loadedAtMillis: Long? = null

    fun shouldReload(signature: String, nowMillis: Long): Boolean {
        val loadedAt = loadedAtMillis
        if (loadedAt != null && signature == this.signature && nowMillis - loadedAt < maxAgeMillis) return false
        this.signature = signature
        loadedAtMillis = nowMillis
        return true
    }

    /** The read this gate allowed failed: the next update may try again, whatever the signature says. */
    fun forget() {
        loadedAtMillis = null
    }
}
