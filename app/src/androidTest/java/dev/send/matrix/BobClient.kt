package dev.send.matrix

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.ClientBuilder
import org.matrix.rustcomponents.sdk.MessageType
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.SlidingSyncVersionBuilder
import org.matrix.rustcomponents.sdk.SqliteStoreBuilder
import org.matrix.rustcomponents.sdk.SyncService
import org.matrix.rustcomponents.sdk.TextMessageContent
import org.matrix.rustcomponents.sdk.Timeline

/** Bob on a client of his own, with its store in [folder], who joins conversations and writes in them. */
internal class BobClient(private val context: Context, private val folder: String) {
    private var client: Client? = null
    private var sync: SyncService? = null
    private val rooms = mutableListOf<Room>()
    private val timelines = mutableMapOf<String, Timeline>()

    fun start(vararg roomIds: String) = runBlocking(Dispatchers.IO) {
        val root = context.filesDir.resolve(folder)
        root.deleteRecursively()
        root.mkdirs()
        val bob = ClientBuilder()
            .homeserverUrl(SYNAPSE_URL)
            .slidingSyncVersionBuilder(SlidingSyncVersionBuilder.UNSTABLE)
            .sqliteStore(SqliteStoreBuilder(root.resolve("store.db").absolutePath, "").key(ByteArray(32)))
            .sessionPaths(root.resolve("cache").absolutePath, root.resolve("crypto").absolutePath)
            .build()
        client = bob
        bob.login(BOB, DEMO_PASSWORD, "Send test ($folder)", null)
        sync = bob.syncService().finish().also { it.start() }
        for (roomId in roomIds) {
            val room = bob.joinWhenSynced(roomId)
            rooms += room
            timelines[roomId] = room.timeline()
        }
        // Joining one conversation can take long enough for a late response to touch the one before it.
        rooms.forEach { it.awaitJoined() }
    }

    fun sends(roomId: String, body: String) {
        val timeline = timelines.getValue(roomId)
        runBlocking(Dispatchers.IO) { timeline.send(checkNotNull(timeline.createMessageContent(MessageType.Text(TextMessageContent(body, null))))) }
    }

    fun close() {
        timelines.values.forEach { it.close() }
        rooms.forEach { it.close() }
        sync?.stopAndClose()
        client?.let { bob ->
            runCatching { runBlocking(Dispatchers.IO) { bob.logout() } }
            bob.close()
        }
    }
}
