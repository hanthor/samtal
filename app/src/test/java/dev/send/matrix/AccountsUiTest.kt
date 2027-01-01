package dev.send.matrix

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class AccountsUiTest {
    @get:Rule val compose = createComposeRule()

    private val alice = AccountEntry(FIRST_ACCOUNT, "@alice:example.org", "Alice Moreau", unread = 2)
    private val work = AccountEntry("0123456789ab", "@a.moreau:work.example.com", "Alice (Volunteer coordination)", unread = 3)
    private val club = AccountEntry("ab0123456789", "@chess-club:matrix.org")
    private val calls = mutableListOf<String>()
    private var current by mutableStateOf(FIRST_ACCOUNT)
    private var typed: String? = null
    private var all by mutableStateOf(false)

    private fun show(entries: List<AccountEntry> = listOf(alice, work, club), dark: Boolean = false, content: @Composable () -> Unit) = compose.setContent {
        val choice = AccountChoice(
            entries, current,
            onPick = { calls += "pick $it"; current = it },
            onAdd = { calls += "add" },
            onNewChatFrom = { id, text -> calls += "from $id"; typed = text; current = id },
            takeTyped = { typed.also { typed = null } },
            unified = all,
            onAll = { calls += "all"; all = true },
            onOnly = { calls += "pick $it"; all = false; current = it },
        )
        SendTheme(if (dark) ThemeChoice.Dark else ThemeChoice.Light) { CompositionLocalProvider(LocalAccountChoice provides choice, content = content) }
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        saveScreenshot(compose, name)
    }

    @Composable
    private fun Page() = AccountSheet(
        userId = "@alice:example.org", profile = OwnProfile("Alice Moreau", null), securitySummary = "Device verified · recovery on",
        onSecurity = {}, onSignOut = {}, onDismiss = { calls += "close" }, onSettings = {}, onProfile = {}, onArchived = {}, onBlocked = {}, onTrash = {}, onAccountPlace = { id, place -> calls += "$place $id" },
    )

    @Composable
    private fun List(newChat: Boolean = false) = HomeScreen(
        rooms = listOf(MatrixRoom("!a:example.org", "Maya", encrypted = true, direct = true, lastMessage = "See you there")),
        onOpen = {}, error = "", notice = "", creatingDirectRoom = false, onCreateDirectRoom = { id, account -> calls += "create $id" + (account?.let { " from $it" }.orEmpty()) }, onCreateGroup = { _, _, _ -> },
        onAccount = { calls += "account" }, onVerifyDevice = null, newChatRequested = newChat,
    )

    @Test
    fun theAccountPageListsTheOthers() {
        show { Page() }
        shot("accounts-page")
        compose.onNodeWithText("@a.moreau:work.example.com").assertIsDisplayed()
        compose.onNodeWithContentDescription("3 unread conversations", useUnmergedTree = true).assertExists()
        // No name set: the Matrix ID's own part stands in.
        compose.onNodeWithText("chess-club").performClick()
        compose.onNodeWithText("Add another account").performClick()
        assertEquals(listOf("close", "pick ab0123456789", "close", "add"), calls)
    }

    @Test
    fun everyAccountHasItsOwnOptions() {
        show { Page() }
        assertEquals("no account stands above the others", 1, compose.onAllNodesWithText("@alice:example.org").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("Sign out").fetchSemanticsNodes().size)
        compose.onNodeWithContentDescription("Options for Alice (Volunteer coordination)").performClick()
        shot("accounts-page-options")
        compose.onNodeWithText("Security").performClick()
        compose.onNodeWithContentDescription("Options for Alice Moreau").performClick()
        compose.onNodeWithText("Sign out").performClick()
        assertEquals(listOf("close", "Security ${work.id}", "close", "SignOut $FIRST_ACCOUNT"), calls)
    }

    @Test
    fun oneAccountOnlyOffersToAddAnother() {
        show(listOf(alice)) { Page() }
        shot("accounts-page-one")
        compose.onNodeWithText("Add account").performClick()
        assertEquals(listOf("close", "add"), calls)
    }

    @Test
    @Config(fontScale = 2f)
    fun theAccountPageFitsLargeTextInTheDark() {
        show(dark = true) { Page() }
        shot("accounts-page-large-dark")
        compose.onNodeWithText("Add another account").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Settings").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theListOfAllAccountsShowsAllTheirPictures() {
        all = true
        show { List() }
        shot("accounts-list-all")
        // The letters that stand in for the pictures: Alice Moreau, Alice (Volunteer coordination), chess-club.
        val button = compose.onNodeWithContentDescription("Account")
        button.assertIsDisplayed()
        button.performClick()
        assertEquals(listOf("account"), calls)
    }

    @Test
    @Config(fontScale = 2f)
    fun fiveAccountsFitInTheButton() {
        val five = listOf(alice, work, club, AccountEntry("cd0123456789", "@beeper:beeper.com"), AccountEntry("ef0123456789", "@dora:example.org"))
        show(five, dark = true) {
            androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainer) {
                androidx.compose.foundation.layout.Row { for (count in 1..5) AccountPictures(five.take(count), androidx.compose.ui.Modifier.padding(12.dp)) }
            }
        }
        shot("accounts-pictures")
        compose.onNodeWithText("+2").assertIsDisplayed()
    }

    @Test
    fun oneAccountShowsItsOwnPictureToo() {
        show(listOf(alice)) { List() }
        shot("accounts-list-one")
        // The letter that stands in for the picture.
        compose.onNodeWithContentDescription("Account").performClick()
        assertEquals(listOf("account"), calls)
    }

    @Test
    fun swipingThePictureSwitches() {
        show { List() }
        shot("accounts-list")
        val picture = compose.onNodeWithContentDescription("Account")
        picture.performTouchInput { swipeUp() }
        compose.waitForIdle()
        assertEquals(work.id, current)
        picture.performTouchInput { swipeDown() }
        compose.waitForIdle()
        picture.performTouchInput { swipeDown() }
        compose.waitForIdle()
        assertEquals("before the first come all of them", "All accounts", picture.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        picture.performTouchInput { swipeDown() }
        compose.waitForIdle()
        assertEquals("round past the first", club.id, current)
        assertEquals("chess-club", picture.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        // TalkBack has the same as actions.
        val actions = picture.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("Switch to Alice Moreau", "Switch to Alice (Volunteer coordination)", "Show all accounts"), actions.map { it.label })
        compose.runOnIdle { actions.first().action() }
        assertEquals(FIRST_ACCOUNT, current)
        picture.performClick()
        assertEquals("account", calls.last())
    }

    @Test
    fun aNewChatAsksWhoseItIs() {
        show { androidx.compose.runtime.key(current) { List(newChat = true) } }
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performTextInput("@bob:example.org")
        shot("accounts-new-chat")
        compose.onNodeWithTag("account-picker").performClick()
        shot("accounts-new-chat-menu")
        compose.onNodeWithText("@a.moreau:work.example.com").performClick()
        compose.waitForIdle()
        assertTrue("from ${work.id}" in calls)
        // What was typed comes along.
        compose.onNode(hasSetTextAction()).assertTextContains("@bob:example.org")
        compose.onNodeWithTag("account-picker").assertTextContains("@a.moreau:work.example.com")
    }

    @Test
    fun aShareAsksWhoseItIs() {
        val share = SharePayload("1", "A link worth reading", emptyList(), 0, null)
        show { ShareFlow(share, listOf(MatrixRoom("!a:example.org", "Maya", encrypted = true, direct = true)), emptySet(), onSend = {}, onDiscard = {}) }
        shot("accounts-share")
        compose.onNodeWithTag("account-picker").performClick()
        compose.onNodeWithText("@chess-club:matrix.org").performClick()
        assertEquals(listOf("pick ${club.id}"), calls)
    }

    @Test
    fun settingsSayWhoseTheyAre() {
        show {
            SettingsScreen(
                notificationSummary = "Push via ntfy", onNotifications = {}, sounds = true, onSounds = {}, theme = ThemeChoice.System, onTheme = {}, linkPreviews = true, onLinkPreviews = {},
                securitySummary = "Device verified · recovery on", onSecurity = {}, onDevices = {}, onBlocked = {}, onArchived = {}, onAbout = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Devices").performScrollTo()
        shot("accounts-settings")
        compose.onNodeWithText("@alice:example.org", substring = true).assertExists()
    }

    @Test
    fun unifiedSettingsListEveryAccount() {
        all = true
        show {
            SettingsScreen(
                notificationSummary = "Push via ntfy", onNotifications = {}, sounds = true, onSounds = {}, theme = ThemeChoice.System, onTheme = {}, linkPreviews = true, onLinkPreviews = {},
                securitySummary = "Device verified · recovery on", onSecurity = {}, onDevices = {}, onBlocked = {}, onArchived = {}, onAbout = {},
                onAccountSettings = { calls += "settings $it" }, onBack = {},
            )
        }
        compose.onNodeWithText("Devices").performScrollTo()
        shot("accounts-settings-unified")
        // Every account is shown, not only the current one; picking another asks for its Settings.
        compose.onNodeWithTag("settings-account-$FIRST_ACCOUNT").assertExists()
        compose.onNodeWithText("@a.moreau:work.example.com").assertExists()
        compose.onNodeWithText("@chess-club:matrix.org").assertExists()
        compose.onNodeWithTag("settings-account-${work.id}").performClick()
        assertEquals(listOf("settings ${work.id}"), calls)
        // The checked account's own row does nothing.
        compose.onNodeWithTag("settings-account-$FIRST_ACCOUNT").performClick()
        assertEquals(listOf("settings ${work.id}"), calls)
    }

    @Test
    fun addingAnAccountSkipsTheWelcome() {
        var server by mutableStateOf("")
        show {
            SignInScreen(
                homeserver = server, onHomeserver = { server = it }, user = "", onUser = {}, password = "", onPassword = {}, busy = false, error = "", onCancel = {},
                ssoPending = false, onCancelSso = {}, onQrLogin = {}, onSsoLogin = {}, onLogin = {}, onLeave = { calls += "leave" },
            )
        }
        compose.onNodeWithText("Add another account").assertIsDisplayed()
        shot("accounts-add")
        compose.onNodeWithText("Use matrix.org").performClick()
        compose.onNodeWithText("Signing in to matrix.org").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitForIdle()
        assertEquals(listOf("leave"), calls)
        assertEquals(0, compose.onAllNodesWithText("Welcome to Samtal").fetchSemanticsNodes().size)
    }

    @Test
    fun unreadCountIsWhatTheListWouldShow() {
        val now = 1_000_000L
        fun room(id: String, unread: Int = 1, dm: String? = null) =
            MatrixRoom(id, id, encrypted = true, direct = dm != null, dmUserId = dm, lastTimestampMillis = now - 10_000, unreadCount = unread)
        val rooms = listOf(
            room("!plain"), room("!marked", unread = 0).copy(markedUnread = true), room("!read", unread = 0),
            room("!archived").copy(archived = true), room("!replaced").copy(replaced = true),
            room("!hidden").copy(hiddenByLabel = true), room("!locked"), room("!trashed"),
            room("!blocked", dm = "@spam:example.org"), room("!snoozed").copy(lastTimestampMillis = now - 30_000), room("!back"),
            room("!ended").copy(lastTimestampMillis = now - 1_000),
        )
        val chats = mapOf(
            "!snoozed" to ChatSettings(snooze = Snooze(now + 60_000, now - 20_000)),
            // Its time came while nothing new arrived: back in the list, unread and all.
            "!back" to ChatSettings(snooze = Snooze(now - 5_000, now - 20_000)),
            // A newer message ended this one early.
            "!ended" to ChatSettings(snooze = Snooze(now + 60_000, now - 5_000)),
        )
        val locked = setOf("!locked"); val blocked = setOf("@spam:example.org"); val trashed = setOf("!trashed")
        val counted = unreadConversations(rooms, locked, chats, blocked, trashed, now)
        val listed = inboxConversations(withSnoozes(unlockedConversations(rooms, locked), chats, now), blocked, trashed).count { it.isUnread }
        assertEquals(listed, counted)
        assertEquals(4, counted)
    }
}
