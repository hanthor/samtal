package dev.send.matrix.calls

import dev.send.matrix.AccountContext
import dev.send.matrix.AppLock
import dev.send.matrix.R
import dev.send.matrix.notifications.NotificationContent
import dev.send.matrix.str
import io.element.android.call.api.ElementCallRoomContext
import io.element.android.call.api.ElementCallRoomContextProvider
import io.element.android.call.api.rtc.id.RoomId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/**
 * What Element Call knows of the room. It puts the name in the running call's notification, and the bar that leads back
 * to the call shows it over Send's lists, so it says no more than a notification may. The call screen has its own.
 */
internal class QuietRoomContext(private val account: AccountContext, private val rooms: ElementCallRoomContextProvider) : ElementCallRoomContextProvider {
    override fun roomContext(roomId: RoomId): Flow<ElementCallRoomContext> = combine(rooms.roomContext(roomId), AppLock.get(account).rules) { room, _ ->
        if (AppLock.rules(account).contentFor(roomId.value) == NotificationContent.Hidden) room.copy(displayName = str(R.string.samtal_call)) else room
    }
}
