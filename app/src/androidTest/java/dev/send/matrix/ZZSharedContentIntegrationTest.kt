package dev.send.matrix

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Files and links of an encrypted conversation on the local Synapse: found far back, and gone once deleted. */
@RunWith(AndroidJUnit4::class)
class ZZSharedContentIntegrationTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val repository get() = MatrixRepository.get(context)

    @Test
    fun oldOnesAreFoundAndDeletedOnesDisappear() {
        composeRule.signInAsAliceIfNeeded()
        composeRule.waitUntil(60_000) { repository.account.value != null }
        val stamp = System.currentTimeMillis()
        val roomId = runBlocking { repository.createEncryptedGroup("Shared $stamp", listOf(BOB)) }
        val name = "plan-$stamp.txt"
        val link = "https://example.org/$stamp"
        runBlocking(Dispatchers.IO) {
            repository.openRoom(roomId).use { room ->
                repository.timeline(room).use { timeline ->
                    val file = context.cacheDir.resolve("composer/shared-$stamp/$name").apply { parentFile?.mkdirs(); writeText("Plan") }
                    repository.sendStaged(timeline, room, SharedFile(file, name, "text/plain"))
                    repository.sendText(timeline, room, "Tickets: $link")
                    // More than one page, so that the two above have to be looked for.
                    repeat(130) { repository.sendText(timeline, room, "Message $it") }
                }
            }
            // The event ID of the last says that the queue is through.
            val content = repository.openSharedContent(roomId)
            val linkEvent: String
            val fileEvent: String
            try {
                withTimeout(180_000) {
                    while (content.state.value.files.isEmpty() || content.state.value.links.isEmpty()) {
                        content.more(SharedKind.Files)
                        delay(500)
                    }
                }
                val found = content.state.value
                assertEquals(listOf(name), found.files.map { it.attachment?.filename })
                assertEquals(listOf(link), found.links.map { it.url })
                fileEvent = found.files.single().id
                linkEvent = found.links.single().message.id
                repository.openRoom(roomId).use { room ->
                    repository.timeline(room).use { timeline ->
                        // Too old to be loaded here: deleting has to work all the same.
                        repository.redact(timeline, room, linkEvent)
                        // The link goes and the file stays. The list can start over in between, while messages still go out.
                        withTimeout(60_000) {
                            while (content.state.value.run { links.isNotEmpty() || files.size != 1 }) {
                                if (content.state.value.files.isEmpty()) content.more(SharedKind.Files)
                                delay(200)
                            }
                        }
                        repository.redact(timeline, room, fileEvent)
                        withTimeout(60_000) { while (content.state.value.files.isNotEmpty()) delay(200) }
                    }
                }
            } finally {
                content.close()
            }
            // Developer options count what is there.
            val status = repository.status().associate { it.label to it.value }
            assertEquals("running", status["Sync"])
            assertEquals(repository.joinedRooms.value.size.toString(), status["Loaded into the list"])
            assertTrue(status["Time to fill the list"], status["Time to fill the list"].orEmpty().startsWith("the first after "))
            assertEquals(true, status.getValue("Conversations and spaces on the server").toInt() >= 1)
            // Nor does what the SDK keeps on this device bring them back.
            repository.openSharedContent(roomId).use { again ->
                withTimeout(60_000) { while (!again.state.value.complete) again.more(SharedKind.Files) }
                // The SDK applies a kept deletion a moment after the message it is about.
                withTimeout(10_000) { while (again.state.value.run { files.isNotEmpty() || links.isNotEmpty() }) delay(100) }
            }
        }
    }
}
