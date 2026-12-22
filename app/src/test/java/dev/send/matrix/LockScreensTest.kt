package dev.send.matrix

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import dev.send.matrix.notifications.NotificationContent
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The lock's own screens, and that [Locked] takes everything behind it away. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h914dp-420dpi")
class LockScreensTest {
    @get:Rule val compose = createComposeRule()

    private var answer: Unlock = Unlock.Cancelled

    @Test
    fun behindTheLockNothingIsComposedAndUnlockingBringsItBack() {
        var reason by mutableStateOf<LockGate.Reason?>(null)
        var composed = 0
        val shown = mutableListOf<LockGate.Reason?>()
        compose.setContent {
            SendTheme {
                Locked(reason, covers = 0, onComposed = { shown += it }, onUnlock = { answer.also { if (it == Unlock.Done) reason = null } }, onLeave = {}) {
                    var draft by rememberSaveable { mutableStateOf("empty") }
                    var asking by remember { mutableStateOf(false) }
                    remember { composed++ }
                    Column {
                        Text("Maya: see you at eight")
                        Text("Draft: $draft")
                        TextButton(onClick = { draft = "On my way"; asking = true }) { Text("Write") }
                    }
                    if (asking) AlertDialog(onDismissRequest = {}, confirmButton = {}, text = { Text("Delete Maya's message?") })
                }
            }
        }
        compose.onNodeWithText("Write").performClick()
        compose.onNodeWithText("Delete Maya's message?").assertIsDisplayed()

        reason = LockGate.Reason.App
        compose.waitForIdle()
        compose.onNodeWithText("Send is locked").assertIsDisplayed()
        // Not hidden: gone, the dialog's own window too, so TalkBack finds nothing either.
        compose.onAllNodes(hasText("Maya", substring = true)).assertCountEquals(0)
        compose.onAllNodes(hasText("Draft", substring = true)).assertCountEquals(0)

        answer = Unlock.Done
        compose.onNodeWithText("Unlock").performClick()
        compose.onNodeWithText("Draft: On my way").assertIsDisplayed()
        assertEquals(2, composed)
        assertEquals(listOf(null, LockGate.Reason.App, null), shown.filterIndexed { index, now -> index == 0 || now != shown[index - 1] })
    }

    @Test
    fun theLockScreens() {
        var reason by mutableStateOf(LockGate.Reason.App)
        var left = 0
        var scale by mutableStateOf(1f)
        var theme by mutableStateOf(ThemeChoice.Light)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                SendTheme(theme) { LockScreen(reason, onUnlock = { answer }, onLeave = { left++ }) }
            }
        }
        compose.waitForIdle()
        saveScreenshot(compose, "lock-send")
        compose.onAllNodesWithText("Back to your conversations").assertCountEquals(0)
        reason = LockGate.Reason.List
        compose.onNodeWithText("These conversations are locked").assertIsDisplayed()
        reason = LockGate.Reason.Conversation
        answer = Unlock.NoScreenLock
        scale = 2f
        theme = ThemeChoice.Dark
        compose.onNodeWithText("Unlock").performScrollTo().performClick()
        compose.waitForIdle()
        saveScreenshot(compose, "lock-conversation-large-dark")
        compose.onNodeWithText("Open settings").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Back to your conversations").performScrollTo().performClick()
        assertEquals(1, left)
    }

    private val chosen = mutableListOf<Any>()

    private fun privacy(theme: ThemeChoice = ThemeChoice.Light, locked: Int = 0) = compose.setContent {
        var after by remember { mutableStateOf(LockAfter.Off) }
        var content by remember { mutableStateOf(NotificationContent.Full) }
        var block by remember { mutableStateOf(false) }
        SendTheme(theme) {
            PrivacyScreen(
                after, { after = it; chosen += it }, block, { block = it; chosen += "block $it" }, content, { content = it; chosen += it },
                lockedCount = locked, onLockedConversations = { chosen += "locked" }, confirm = { title -> chosen += title; answer }, onBack = {},
            )
        }
    }

    @Test
    fun theAppLockIsOnlyChangedAfterUnlocking() {
        privacy()
        saveScreenshot(compose, "privacy")
        fun choose(label: String) {
            compose.onNode(hasText("App lock") and hasClickAction()).performScrollTo().performClick()
            compose.onNode(hasText(label) and isSelectable()).performClick()
            compose.onNodeWithText("OK").performClick()
            compose.waitForIdle()
        }
        choose("After 1 minute")
        assertEquals("cancelled: nothing changes", listOf<Any>("Lock Send with this"), chosen)
        answer = Unlock.Failed("Too many attempts.")
        choose("After 1 minute")
        compose.onNodeWithText("Too many attempts.").assertIsDisplayed()
        answer = Unlock.NoScreenLock
        choose("After 1 minute")
        compose.onNodeWithText("Set a screen lock first").assertIsDisplayed()
        compose.onNodeWithText("Not now").performClick()
        answer = Unlock.Done
        chosen.clear()
        choose("After 1 minute")
        choose("Off")
        assertEquals(listOf("Lock Send with this", LockAfter.Minute, "Turn off the app lock", LockAfter.Off), chosen)
    }

    @Test
    fun notificationsScreenshotsAndLockedConversations() {
        privacy(ThemeChoice.Dark, locked = 2)
        compose.onNode(isToggleable()).performScrollTo().assertIsOff().performClick()
        compose.onNode(isToggleable()).assertIsOn()
        compose.onNodeWithText("Notifications show").performScrollTo().performClick()
        saveScreenshot(compose, "privacy-dark")
        compose.onNodeWithText("Name only").performClick()
        compose.onNodeWithText("OK").performClick()
        compose.onNodeWithText("2 conversations").performScrollTo().performClick()
        assertEquals(listOf("block true", NotificationContent.Name, "locked"), chosen)
        // What it does and doesn't protect is said, not implied.
        compose.onNodeWithText("your other devices aren't locked", substring = true).assertExists()
    }

    @Test
    fun withoutLockedConversationsThereIsNothingToOpen() {
        privacy()
        compose.onNodeWithText("None. Lock one in its details").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(emptyList<Any>(), chosen)
    }

    @Test
    fun aConversationIsLockedInItsDetails() {
        var locked by mutableStateOf(false)
        compose.setContent { SendTheme { LockConversationRow(ConversationLock(locked) { wanted -> answer.also { if (it == Unlock.Done) locked = wanted } }) } }
        val row = compose.onNode(isToggleable())
        row.performClick()
        row.assertIsOff()
        answer = Unlock.NoScreenLock
        row.performClick()
        compose.onNodeWithText("Not now").performClick()
        answer = Unlock.Done
        row.performClick()
        row.assertIsOn()
        compose.onNodeWithText("Notifications don't say who", substring = true).assertIsDisplayed()
        row.performClick()
        row.assertIsOff()
    }

    @Test
    fun theLockedConversationsHaveTheirOwnList() {
        var rooms by mutableStateOf(listOf("Maya", "Sam").map { MatrixRoom("!$it:example.org", it, encrypted = true, direct = true, lastMessage = "Hi", lastTimestampMillis = 1_746_000_000_000) })
        val done = mutableListOf<String>()
        compose.setContent {
            SendTheme {
                LockedConversationsScreen(rooms, emptySet(), emptySet(), { done += "open ${it.name}" }, { done += "back" }, trashedRoomIds = setOf("!Sam:example.org"), onRestore = { done += "restore ${it.name}" })
            }
        }
        compose.waitForIdle()
        saveScreenshot(compose, "locked-conversations")
        compose.onNodeWithText("Maya").performClick()
        compose.onNodeWithText("Restore").performClick()
        assertEquals(listOf("open Maya", "restore Sam"), done)
        rooms = emptyList()
        compose.onNodeWithText("Conversations you lock appear here").assertIsDisplayed()
        compose.onAllNodesWithText("Restore").assertCountEquals(0)
    }

    @Test
    fun theAccountPageOffersThemOnlyWhenThereAreSome() {
        var onLocked by mutableStateOf<(() -> Unit)?>(null)
        var opened = 0
        compose.setContent { SendTheme { AccountSheet("@me:example.org", "", {}, {}, {}, {}, onArchived = {}, onLocked = onLocked) } }
        compose.onAllNodesWithText("Locked conversations").assertCountEquals(0)
        onLocked = { opened++ }
        compose.onNodeWithText("Locked conversations").performClick()
        assertEquals(1, opened)
    }

    @Test
    fun pickedFilesOutlastTheLockScreen() {
        val kept = File.createTempFile("photo", ".jpg")
        val files = androidx.compose.runtime.mutableStateListOf(SharedFile(kept, "photo.jpg", "image/jpeg"), SharedFile(File("/gone"), "gone.jpg", "image/jpeg"))
        val saved = with(SharedFilesSaver) { androidx.compose.runtime.saveable.SaverScope { true }.save(files) }!!
        assertEquals(listOf(files[0]), SharedFilesSaver.restore(saved)!!.toList())
        assertTrue(kept.delete())
    }
}
