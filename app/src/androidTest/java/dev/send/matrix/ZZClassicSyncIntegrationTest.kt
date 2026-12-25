package dev.send.matrix

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** [ClassicSync], which Beeper's accounts use, against the local Synapse: invitations, encrypted messages both ways and the network. */
@RunWith(AndroidJUnit4::class)
class ZZClassicSyncIntegrationTest {
    @get:Rule val notificationPermission: GrantPermissionRule = GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val repository get() = MatrixRepository.get(context)

    private fun syncAnew(classic: Boolean) = runBlocking(Dispatchers.IO) {
        repository.close()
        MatrixRepository.classicSyncEverywhere = classic
        check(repository.restore()) { "Alice's session is gone" }
        repository.startSync()
    }

    @After
    fun backToTheOtherSync() {
        if (MatrixRepository.classicSyncEverywhere) syncAnew(classic = false)
    }

    @Test
    fun conversationsArriveAndCanBeAnswered() {
        composeRule.signInAsAliceIfNeeded()
        syncAnew(classic = true)
        val stamp = System.currentTimeMillis()
        fun state() = "${repository.roomListServiceState.value}; " + repository.joinedRooms.value.joinToString { "${it.id} ${it.lastMessage} ${it.bridge?.id}" }
        fun waitFor(what: String, condition: () -> Boolean) = composeRule.waitUntilShown(what, ::state, 60_000, condition)
        RestDevice(BOB).use { server ->
            TestBob(context, "classic-sync-bob").use { bob ->
                val room = server.createOpenRoom("Classic $stamp", invited = ALICE)
                server.bridge(room, "whatsapp")
                waitFor("the invitation") { repository.messageRequests.value.any { it.roomId == room } }
                runBlocking(Dispatchers.IO) { repository.acceptRequest(room) }
                waitFor("the conversation") { repository.joinedRooms.value.any { it.id == room } }
                bob.join(room)
                bob.send(room, "From Bob $stamp")
                waitFor("Bob's message") { repository.joinedRooms.value.any { it.id == room && it.lastMessage.orEmpty().contains("From Bob $stamp") } }
                // Read without the SDK's help too, which gives up on a large account.
                val newest = runBlocking(Dispatchers.IO) { repository.newestStored(room) }
                assertEquals("From Bob $stamp", newest?.text?.text)
                assertEquals(repository.joinedRooms.value.first { it.id == room }.lastTimestampMillis, newest?.timeMillis)
                runBlocking(Dispatchers.IO) { repository.roomMarks.refresh() }
                waitFor("the network") { repository.joinedRooms.value.any { it.id == room && it.bridge?.id == "whatsapp" } }
                runBlocking(Dispatchers.IO) {
                    repository.openRoom(room).use { opened -> repository.timeline(opened).use { repository.sendText(it, opened, "From Alice $stamp") } }
                }
                waitFor("Alice's message at Bob") { bob.saw("From Alice $stamp") != null }
                runBlocking(Dispatchers.IO) { repository.deleteConversations(listOf(room)) }
            }
        }
    }
}
