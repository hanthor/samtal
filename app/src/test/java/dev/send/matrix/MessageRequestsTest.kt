package dev.send.matrix

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h914dp-420dpi")
class MessageRequestsTest {
    @get:Rule val compose = createComposeRule()

    private fun request(who: String, direct: Boolean = true, encrypted: Boolean = true) = MessageRequest(
        roomId = "!${who.lowercase()}:example.org", name = if (direct) who else "Camping", direct = direct, encrypted = encrypted,
        inviterId = "@${who.lowercase()}:example.org", inviterName = who, inviterAvatarUrl = "mxc://example.org/${who.lowercase()}", memberCount = 5,
    )

    private val answers = mutableListOf<String>()
    private val actions = MessageRequestActions(
        accept = { answers += "accept ${it.inviterName}" },
        decline = { answers += "decline ${it.inviterName}" },
        block = { request, report -> answers += "block ${request.inviterName} $report" },
    )

    private fun shot(name: String) {
        val folder = System.getProperty("send.screenshots")?.takeIf { it.isNotBlank() } ?: return
        compose.waitForIdle()
        val file = File(folder, "$name.png").apply { parentFile?.mkdirs() }
        val screen = compose.onAllNodes(SemanticsMatcher("is root") { it.isRoot })[0]
        file.outputStream().use { screen.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun namesWhoAsks() {
        assertEquals("Maya", requestSenders(listOf(request("Maya"))))
        assertEquals("Maya and Sam", requestSenders(listOf(request("Maya"), request("Sam"))))
        assertEquals("Maya and 2 others", requestSenders(listOf(request("Maya"), request("Sam"), request("Alex"))))
        assertEquals("Maya", requestSenders(listOf(request("Maya"), request("Maya", direct = false))))
    }

    @Test
    fun blockedPeopleCannotAsk() {
        val requests = listOf(request("Maya"), request("Spammer"))
        assertEquals(listOf("Maya"), openRequests(requests, setOf("@spammer:example.org")).map { it.inviterName })
    }

    @Test
    fun theListLeadsToTheRequests() {
        var opened = 0
        compose.setContent {
            SendTheme(ThemeChoice.Light) {
                HomeScreen(
                    rooms = listOf(MatrixRoom("!a:example.org", "Alex", encrypted = true, direct = true, lastMessage = "See you there")),
                    onOpen = {}, error = "", notice = "", creatingDirectRoom = false, onCreateDirectRoom = { _, _ -> }, onCreateGroup = { _, _, _ -> },
                    onAccount = {}, onVerifyDevice = null,
                    messageRequests = listOf(request("Maya"), request("Sam", direct = false)), onMessageRequests = { opened++ },
                )
            }
        }
        compose.onNodeWithText("Message requests").assertIsDisplayed()
        shot("requests-row")
        compose.onNodeWithText("Maya and Sam").performClick()
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test
    fun answersARequestAndLoadsNoStrangersPicture() {
        val loaded = mutableListOf<String>()
        compose.setContent {
            SendTheme(ThemeChoice.Light) {
                CompositionLocalProvider(LocalAvatarLoader provides { url, _ -> loaded += url; null }) {
                    MessageRequestsScreen(listOf(request("Maya"), request("Sam", direct = false)), setOf("@sam:example.org"), actions, onBack = {})
                }
            }
        }
        compose.onNodeWithText("@maya:example.org").assertIsDisplayed()
        compose.onNodeWithText("Invites you to “Camping”").assertIsDisplayed()
        shot("requests")
        compose.onAllNodesWithText("Accept").onFirst().performClick()
        compose.onAllNodesWithText("Decline").onFirst().performClick()
        compose.onAllNodesWithText("Block").onFirst().performClick()
        compose.onNodeWithText("Block Maya?").assertIsDisplayed()
        compose.onNodeWithText("Yes").performClick()
        compose.runOnIdle {
            assertEquals(listOf("accept Maya", "decline Maya", "block Maya true"), answers)
            assertEquals(listOf("mxc://example.org/sam"), loaded.distinct())
        }
    }

    @Test
    fun anUnencryptedInvitationSaysSoAndCanBeAccepted() {
        compose.setContent {
            SendTheme(ThemeChoice.Dark) { MessageRequestsScreen(listOf(request("Maya", encrypted = false)), emptySet(), actions, onBack = {}) }
        }
        compose.onNodeWithText("isn't end-to-end encrypted", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Accept").performClick()
        compose.runOnIdle { assertEquals(listOf("accept Maya"), answers) }
    }
}
