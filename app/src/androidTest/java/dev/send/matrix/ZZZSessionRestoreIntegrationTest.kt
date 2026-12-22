package dev.send.matrix

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.Room

/**
 * Cold-start session restore, simulated in-process: the repository releases every SDK object (as process
 * death would), leaving only the store and the sealed session on disk, then the relaunched activity has to
 * reopen the same session through the app's own startup path.
 */
@RunWith(AndroidJUnit4::class)
class ZZZSessionRestoreIntegrationTest {
    @get:Rule(order = 0)
    val notificationPermission: GrantPermissionRule = GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun coldStartRestoresTheSessionAndSignOutClearsIt() {
        composeRule.signInAsAliceIfNeeded()
        val repository = MatrixRepository.get(context)
        composeRule.waitUntil(timeoutMillis = 60_000) { repository.account.value != null }
        val deviceId = checkNotNull(repository.account.value).deviceId
        val userId = checkNotNull(repository.account.value).userId

        // An encrypted message from before the restart.
        val message = "Sent before the restart ${System.currentTimeMillis()}"
        val roomId = runBlocking { repository.createEncryptedGroup(GROUP_NAME, listOf(BOB)) }
        var room: Room? = null
        composeRule.waitUntil(timeoutMillis = 60_000) {
            room = runBlocking { runCatching { repository.openEncryptedRoom(roomId) }.getOrNull() }
            room != null
        }
        val sendRoom = checkNotNull(room)
        val sendTimeline = runBlocking { repository.timeline(sendRoom) }
        try {
            runBlocking {
                repository.observeTimeline(sendTimeline)
                repository.sendText(sendTimeline, sendRoom, message)
            }
            composeRule.waitUntil(timeoutMillis = 60_000) {
                repository.messages.value.any { it.text == message && it.status == DeliveryStatus.Sent }
            }
        } finally {
            sendTimeline.close()
            sendRoom.close()
        }

        // Process death: nothing in memory survives.
        runBlocking { repository.close() }
        assertNull(repository.account.value)
        assertTrue(repository.joinedRooms.value.isEmpty())
        // The store on disk is encrypted with the Keystore-wrapped key. The SDK's SQLite stores encrypt values
        // (the file header stays SQLite's), so no room name or message text is readable in any of them, nor the
        // user ID outside the crypto store (which keeps the account's own ID readable; logged for the record).
        assertStoreHasNoPlaintext(listOf(GROUP_NAME, message), anywhere = true)
        assertStoreHasNoPlaintext(listOf(userId), anywhere = false)

        // Cold start through MainActivity: same session (not a new login), sync resumes, rooms come back.
        composeRule.activityRule.scenario.recreate()
        composeRule.waitUntil(timeoutMillis = 60_000) {
            composeRule.onAllNodesWithContentDescription("Search").fetchSemanticsNodes().isNotEmpty() &&
                repository.account.value != null
        }
        assertEquals(deviceId, repository.account.value?.deviceId)
        composeRule.waitUntil(timeoutMillis = 60_000) {
            composeRule.onAllNodesWithText(GROUP_NAME).fetchSemanticsNodes().isNotEmpty()
        }

        // The earlier encrypted message still decrypts, and the restored tokens carry new traffic.
        composeRule.onNodeWithText(GROUP_NAME).performClick()
        composeRule.waitUntil(timeoutMillis = 60_000) {
            composeRule.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(message).assertIsDisplayed()
        val reply = "Sent after the restart ${System.currentTimeMillis()}"
        composeRule.onNodeWithText("Message").performTextInput(reply)
        composeRule.onNodeWithContentDescription("Send").performClick()
        composeRule.waitUntil(timeoutMillis = 60_000) {
            repository.messages.value.any { it.text == reply && it.status == DeliveryStatus.Sent }
        }

        // Sign-out deletes the saved session with the store: nothing restores, and a relaunch shows the hero.
        runBlocking { repository.logout() }
        assertFalse(runBlocking { repository.restore() })
        assertTrue(context.getSharedPreferences("matrix_session_locator", Context.MODE_PRIVATE).all.isEmpty())
        composeRule.activityRule.scenario.recreate()
        try {
            composeRule.waitUntil(timeoutMillis = 30_000) {
                composeRule.onAllNodesWithText("Get started").fetchSemanticsNodes().isNotEmpty()
            }
        } catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
            // What the relaunched app shows instead, for the CI annotation.
            val tree = runCatching { composeRule.onRoot(useUnmergedTree = true).printToString(maxDepth = Int.MAX_VALUE) }.getOrElse { it.toString() }
            val texts = tree.lines().filter { "Text =" in it || "ContentDescription =" in it }.take(90).joinToString("\n")
            throw AssertionError(
                "No hero after sign-out + relaunch; account=${repository.account.value} " +
                    "state=${runCatching { composeRule.activityRule.scenario.state }.getOrNull()}; on screen:\n$texts",
                timeout,
            )
        }

        // A store from a build that wrote it unencrypted can't be opened with the key: restore discards it
        // with the saved session, and the next start is a new sign-in.
        composeRule.signInAsAlice()
        runBlocking { repository.close() }
        val store = context.filesDir.resolve(MatrixRepository.STORE_DIR)
        assertTrue(store.resolve(MatrixRepository.LEGACY_UNENCRYPTED_STORE_DIR).mkdirs())
        assertFalse(runBlocking { repository.restore() })
        assertFalse(store.exists())
        assertTrue(context.getSharedPreferences("matrix_session_locator", Context.MODE_PRIVATE).all.isEmpty())
    }

    private fun assertStoreHasNoPlaintext(needles: List<String>, anywhere: Boolean) {
        // The search index is written through temporary files that are renamed at any moment: read everything again when
        // one goes away in between, so that its contents are checked under the name it got.
        val files = (1..STORE_READS).firstNotNullOfOrNull {
            val listed = context.filesDir.resolve(MatrixRepository.STORE_DIR).walkTopDown().filter { it.isFile }.toList()
            try {
                listed.map { it to it.readBytes() }
            } catch (gone: java.io.FileNotFoundException) {
                android.util.Log.i("StoreCheck", "The store changed while it was read", gone)
                Thread.sleep(500)
                null
            }
        } ?: throw AssertionError("The store kept changing while it was read")
        assertTrue(
            "No SDK store files in ${MatrixRepository.STORE_DATA_DIR}: ${files.map { it.first.path }}",
            files.any { (file, _) -> file.parentFile?.name == MatrixRepository.STORE_DATA_DIR && file.name.endsWith(".sqlite3") },
        )
        val found = files.flatMap { (file, bytes) ->
            needles.mapNotNull { needle ->
                val at = bytes.indexOf(needle.toByteArray())
                if (at < 0) return@mapNotNull null
                val around = String(bytes.copyOfRange(maxOf(0, at - 48), minOf(bytes.size, at + needle.length + 48)), Charsets.ISO_8859_1)
                    .map { if (it in ' '..'~') it else '.' }.joinToString("")
                android.util.Log.i("StoreCheck", "${file.name}: '$needle' readable in \"$around\"")
                "${file.name}: $needle".takeIf { anywhere || !file.name.startsWith("matrix-sdk-crypto.sqlite3") }
            }
        }
        assertTrue("Plaintext in the store: $found", found.isEmpty())
    }

    private fun ByteArray.indexOf(needle: ByteArray): Int {
        outer@ for (start in 0..size - needle.size) {
            for (offset in needle.indices) if (this[start + offset] != needle[offset]) continue@outer
            return start
        }
        return -1
    }

    private companion object {
        const val STORE_READS = 10
        const val GROUP_NAME = "Restart check"
    }
}
