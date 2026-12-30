package dev.send.matrix

import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsNotEnabled
import android.graphics.Bitmap
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Send's screens on the JVM: the real composables on fixtures, without an emulator. Covers how the conversation,
 * its panels and menus, and the account page behave. With `-PsendScreenshots=<folder>` (see docs/DEVELOPMENT.md)
 * each test also saves what it drew, for comparing with Google Messages by eye.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class ScreenUiTest {
    @get:Rule val compose = createComposeRule()

    private val today = LocalDateTime.now().toLocalDate().atTime(9, 0)
    private fun at(time: LocalDateTime) = time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun message(id: String, text: String, own: Boolean = false, minute: Long = 0, who: String = "Maya", status: DeliveryStatus = DeliveryStatus.Sent, day: Long = 0) =
        MatrixMessage(
            id = "\$$id",
            sender = if (own) "@me:example.org" else "@${who.lowercase()}:example.org",
            text = text,
            own = own,
            timestampMillis = at(today.minusDays(day).plusMinutes(minute)),
            reactions = emptyList(),
            senderName = who.takeIf { !own },
            status = status,
        )

    private val chat = listOf(
        message("1", "Hey, are you free to talk?", day = 1),
        message("2", "Made it home. Thanks for today!", minute = 1, day = 1),
        message("3", "Sure thing", own = true, minute = 2),
        message("4", "Dinner on Thursday? The new place by the river has a table at seven.", minute = 5),
        message("5", "I can book it now", minute = 6),
    )

    private val groupChat = listOf(
        message("1", "Who's bringing the tent?", who = "Maya"),
        message("2", "It's in my car", who = "Sam", minute = 1),
        message("3", "And the stove", who = "Sam", minute = 2),
        message("4", "Perfect", own = true, minute = 3),
    )

    private val calls = mutableListOf<String>()
    private val details = detailsActions()

    private fun detailsActions(loaded: RoomDetails? = null) = ConversationDetailsActions(
        leave = { calls += "leave" }, reportSpam = { calls += "report:$it" }, setTheme = { calls += "theme:${it.theme}:${it.wallpaper}" }, muteUntil = { calls += "muteUntil:$it" }, snooze = { calls += "snooze:$it" },
        load = {
            loaded ?: RoomDetails(
                roomId = "!a:example.org", name = "Camping", topic = null, avatarUrl = null, direct = false, encrypted = true,
                people = listOf(RoomPerson("@me:example.org", "Me", null, isMe = true)), notifications = NotificationLevel.All,
                canInvite = true, canRename = true, canSetTopic = true, canSetAvatar = true, dmUserId = null, dmIdentity = null,
            )
        },
        setNotifications = {}, invite = { calls += "invite:$it" }, rename = {}, setTopic = {}, setAvatar = {},
        archive = { calls += "archive" }, delete = { calls += "delete" }, block = { calls += "block:$it" }, message = {},
    )
    private val mayaDetails = RoomPerson("@maya:example.org", "Maya", null).let { maya ->
        RoomDetails(
            roomId = "!a:example.org", name = "Maya", topic = null, avatarUrl = null, direct = true, encrypted = true,
            people = listOf(maya, RoomPerson("@me:example.org", "Me", null, isMe = true)), notifications = NotificationLevel.All,
            canInvite = true, canRename = false, canSetTopic = false, canSetAvatar = false, dmUserId = maya.userId, dmIdentity = null,
        )
    }
    private val stickers = StickerActions(loadPacks = { emptyList() }, send = { _, _ -> }, add = { error("unused") }, remove = {})

    private fun shot(name: String) {
        val folder = System.getProperty("send.screenshots")?.takeIf { it.isNotBlank() } ?: return
        compose.waitForIdle()
        val file = File(folder, "$name.png").apply { parentFile?.mkdirs() }
        // The screen itself: menus and dialogs are windows of their own, which this capture can't reach.
        val screen = compose.onAllNodes(SemanticsMatcher("is root") { it.isRoot })[0]
        file.outputStream().use { screen.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun show(dark: Boolean = false, content: @Composable () -> Unit) =
        compose.setContent { SendTheme(if (dark) ThemeChoice.Dark else ThemeChoice.Light) { content() } }

    private fun showChat(
        messages: List<MatrixMessage> = chat,
        direct: Boolean = true,
        unread: Int = 0,
        starred: Set<String> = emptySet(),
        dark: Boolean = false,
        text: String = "",
        settings: ChatSettings = ChatSettings(),
        ownUserId: String? = null,
        expressive: Boolean = false,
        suggestReplies: Boolean = false,
        onTextZoom: ((Float) -> Unit)? = null,
        roomDetails: ConversationDetailsActions = details,
        onSendMentioning: ((String, List<RoomPerson>) -> Unit)? = null,
        onKeepDraft: ((String) -> Unit)? = null,
        shown: () -> Boolean = { true },
        reminded: () -> Set<String> = { emptySet() },
        onRemind: ((MatrixMessage, Long?) -> Unit)? = null,
        transcriber: Transcriber? = null,
        loadMedia: MediaLoader = { _, _ -> error("No media in this fixture.") },
        directByBridge: Boolean = false,
        callsReach: Boolean = true,
    ) = show(dark) { ChatThemed(ChatTheme.of(settings.theme)) {
        var draft by remember { mutableStateOf(text) }
        if (shown()) ConversationScreen(
            title = if (direct) "Maya" else "Camping",
            isDirect = direct,
            directByBridge = directByBridge,
            callsReach = callsReach,
            draft = draft,
            onDraft = { draft = it },
            messages = messages,
            onBack = { calls += "back" },
            onSend = { calls += "send:$draft" },
            onOlder = {},
            onReact = { id, emoji -> calls += "react:$id:$emoji" },
            onCall = {},
            onSendAttachment = {},
            onSendVoice = {},
            loadMedia = loadMedia,
            transcriber = transcriber,
            uploading = false,
            error = "",
            decryptionActionLabel = null,
            onDecryptionAction = {},
            onToggleMute = { calls += "mute" },
            onDelete = { calls += "deleteMessage:${it.id}" },
            starredIds = starred,
            onToggleStar = { _, _ -> },
            loadStarred = { emptyList() },
            details = roomDetails,
            onSendMentioning = onSendMentioning?.let { send -> { _, mentions -> send(draft, mentions) } },
            onKeepDraft = onKeepDraft,
            remindedIds = reminded(),
            onRemind = onRemind,
            onSchedule = { _, _, _ -> },
            stickers = stickers,
            unreadCount = unread,
            dmUserId = "@maya:example.org".takeIf { direct },
            onResend = { calls += "resend:${it.id}" },
            chatSettings = settings,
            ownUserId = ownUserId,
            expressive = expressive,
            suggestReplies = suggestReplies,
            onTextZoom = onTextZoom,
            onSendLocation = { calls += "location:${it.geoUri}" },
        )
    } }

    private class StandInTranscriber(override val available: Boolean = true) : Transcriber {
        override val permitted = true
        override suspend fun transcribe(clip: java.io.File) = "Running ten minutes late, order me a coffee please."
    }

    private fun voiceMessages() = listOf("voice-in" to false, "voice-out" to true).mapIndexed { index, (id, mine) ->
        chat.first().copy(
            id = id, key = id, text = "", own = mine, reactions = emptyList(),
            attachment = MatrixAttachment(AttachmentKind.Voice, "voice.ogg", "audio/ogg", 9_000, 5_000, null, null, "{}$index", null, List(40) { (it % 7) / 7f }),
        )
    }

    private val missedCall = listOf(message("1", "").copy(call = CallEvent(video = false, outgoing = false)))

    @Test
    fun aChatOfTwoOffersToCallBackAndToCreateAGroup() {
        showChat(missedCall, roomDetails = detailsActions(mayaDetails))
        compose.onNodeWithText("Call back").assertIsDisplayed()
        menu("Details")
        compose.onNodeWithTag(DETAILS_LIST_TAG).performScrollToNode(hasText("Create group"))
        // Its dialog is covered on the emulator (DetailsSettingsUiTest): a text field in a dialog never comes to rest on the JVM.
        compose.onNodeWithText("Create group").assertIsDisplayed()
    }

    @Test
    fun aChatOfTwoOnlyToItsBridgeOffersNeither() {
        showChat(missedCall, directByBridge = true, roomDetails = detailsActions(mayaDetails.copy(directByBridge = true)))
        compose.onNodeWithText("Call back").assertDoesNotExist()
        menu("Details")
        compose.onNodeWithTag(DETAILS_LIST_TAG).performScrollToNode(hasText("1 other person"))
        compose.onNodeWithText("Create group").assertDoesNotExist()
    }

    @Test
    fun noCallingBackWhereACallReachesNobody() {
        showChat(missedCall, callsReach = false)
        compose.onNodeWithText("Call back").assertDoesNotExist()
    }

    @Test
    fun aBridgeFailureShowsOnAnyOwnMessageAndOffersNoResend() {
        showChat(
            listOf(
                message("1", "Did this arrive?", own = true).copy(bridged = BridgeDelivery.Failed),
                message("2", "And this?", own = true, minute = 1),
            ),
        )
        compose.onNodeWithText("Not delivered", substring = true).assertIsDisplayed().performClick()
        compose.onNodeWithText("Send again").assertDoesNotExist()
    }

    @Test
    fun aDeletedMessageTheBridgeFailedLeavesNoEmptyLabel() {
        showChat(
            listOf(
                message("1", "", own = true).copy(deleted = true, bridged = BridgeDelivery.Failed),
                message("2", "And this?", own = true, minute = 1),
            ),
        )
        compose.onNodeWithText("Not delivered", substring = true).assertDoesNotExist()
        val emptyText = SemanticsMatcher("has an empty text") { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text.isEmpty() } == true
        }
        compose.onAllNodes(emptyText, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun aWallpaperIsBehindTheMessages() {
        showChat(settings = ChatSettings(theme = "Teal", wallpaper = "Ocean"))
        shot("wallpaper")
        compose.onNodeWithTag(WALLPAPER_TAG).assertExists()
        compose.onNodeWithText("I can book it now").assertExists()
    }

    @Test
    fun aPhotoFromAnotherDeviceLeavesTheChatPlain() {
        showChat(settings = ChatSettings(wallpaper = PHOTO_WALLPAPER + "elsewhere"))
        compose.onNodeWithTag(WALLPAPER_TAG).assertDoesNotExist()
    }

    @Test
    fun aSendersPictureInAGroupShowsThePerson() {
        showChat(direct = false, roomDetails = detailsActions())
        compose.onAllNodesWithTag(SENDER_AVATAR_TAG).onFirst().performClick()
        compose.onNodeWithTag(PERSON_SHEET_TAG).assertExists()
        compose.onNodeWithText("Block").performClick()
        compose.onNodeWithText("Block Maya?").assertExists()
        compose.onNodeWithText("Yes").performClick()
        compose.runOnIdle { assertTrue(calls.toString(), calls.any { it.startsWith("block:@") }) }
        compose.onNodeWithTag(PERSON_SHEET_TAG).assertDoesNotExist()
    }

    @Test
    fun aVoiceMessageShowsItsTranscript() {
        showChat(messages = voiceMessages(), transcriber = StandInTranscriber(), loadMedia = { _, name -> java.io.File(name) })
        compose.onAllNodesWithText("View transcript").assertCountEquals(2)
        compose.onAllNodesWithText("View transcript")[0].performClick()
        compose.onNodeWithText("Running ten minutes late", substring = true).assertIsDisplayed()
        shot("voice-transcript")
        compose.onNodeWithText("Hide transcript").performClick()
        compose.onNodeWithText("Running ten minutes late", substring = true).assertDoesNotExist()
    }

    @Test
    fun aPhoneThatCannotTranscribeDoesNotOfferIt() {
        showChat(messages = voiceMessages(), transcriber = StandInTranscriber(available = false))
        compose.onAllNodesWithContentDescription("Play voice message", useUnmergedTree = true).assertCountEquals(2)
        compose.onNodeWithText("View transcript").assertDoesNotExist()
    }

    @Test
    fun conversationListShowsNamesSnippetsAndUnreadCounts() {
        val now = at(today)
        show {
            HomeScreen(
                rooms = listOf("Maya Chen" to 2, "Camping" to 0, "Sam" to 0, "Work" to 0).mapIndexed { index, (name, unread) ->
                    MatrixRoom("!$index:example.org", name, encrypted = true, direct = index != 1, lastMessage = "Dinner on Thursday?", lastTimestampMillis = now - index * 90 * 60_000L, unreadCount = unread)
                },
                onOpen = { calls += "open:${it.name}" }, error = "", notice = "", creatingDirectRoom = false,
                onCreateDirectRoom = { _, _ -> }, onCreateGroup = { _, _, _ -> }, onAccount = {}, onVerifyDevice = null,
            )
        }
        shot("home")
        compose.onNodeWithText("Start chat").assertIsDisplayed()
        compose.onNodeWithText("Maya Chen").performClick()
        assertEquals(listOf("open:Maya Chen"), calls)
    }

    @Test
    fun groupsNameEachSenderOncePerClusterAndDirectChatsDoNot() {
        showChat(groupChat, direct = false)
        shot("group")
        compose.onAllNodesWithText("Sam").assertCountEquals(1)
        compose.onAllNodesWithText("Maya").assertCountEquals(1)
    }

    @Test
    fun directChatsDoNotNameTheSender() {
        showChat()
        shot("conversation")
        // Only the header.
        compose.onAllNodesWithText("Maya").assertCountEquals(1)
    }

    @Test
    fun theUnreadLineMarksWhatArrivedWhileAway() {
        showChat(unread = 2)
        shot("unread")
        compose.onNodeWithText("Unread").assertIsDisplayed()
    }

    @Test
    fun nothingUnreadMeansNoUnreadLine() {
        showChat()
        compose.onAllNodesWithText("Unread").assertCountEquals(0)
    }

    @Test
    fun theAttachButtonOpensAndClosesTheShortcuts() {
        showChat()
        compose.onNodeWithContentDescription("Attach file").performClick()
        compose.onNodeWithTag(ATTACHMENT_PANEL_TAG).assertIsDisplayed()
        shot("attachments")
        for (label in listOf("Gallery", "Camera", "GIFs", "Stickers", "Files", "One-time location", "Contacts", "Schedule send")) compose.onNodeWithText(label).assertIsDisplayed()
        compose.onNodeWithContentDescription("Close attachments").performClick()
        compose.onNodeWithTag(ATTACHMENT_PANEL_TAG).assertDoesNotExist()
    }

    @Test
    fun theGifShortcutOpensTheGifTab() {
        showChat()
        compose.onNodeWithContentDescription("Attach file").performClick()
        compose.onNodeWithText("GIFs").performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("No GIFs yet", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        shot("gifs")
    }

    @Test
    fun thePackTabsShareOneLoad() {
        var loads = 0
        val counting = StickerActions(loadPacks = { loads += 1; emptyList() }, send = { _, _ -> }, add = { error("unused") }, remove = {})
        show {
            ComposerPanel(onEmoji = {}, stickers = counting, loadMedia = { _, _ -> error("unused") }, onError = {}, modifier = Modifier.height(320.dp))
        }
        compose.waitForIdle()
        assertEquals("opening on Emoji fetches no packs", 0, loads)
        compose.onNodeWithText("GIFs").performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("No GIFs yet", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Stickers").performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("No stickers yet", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("Emoji").onFirst().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("GIFs").performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("No GIFs yet", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("switching pack tabs does not fetch the packs again", 1, loads)
    }

    @Test
    fun schedulingNothingAsksForAMessageFirst() {
        showChat()
        compose.onNodeWithContentDescription("Attach file").performClick()
        compose.onNodeWithText("Schedule send").performClick()
        compose.onNodeWithText("Write a message first, then schedule it.").assertIsDisplayed()
    }

    @Test
    fun theEmojiPanelHasTabsAndTogglesBackToTheKeyboard() {
        showChat(text = "Hi")
        compose.onNodeWithContentDescription("Emoji").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Delete last character").fetchSemanticsNodes().isNotEmpty() }
        shot("emoji")
        compose.onNodeWithText("Stickers").assertIsDisplayed()
        compose.onNodeWithContentDescription("Delete last character").performClick()
        compose.onNodeWithText("H").assertIsDisplayed()
        compose.onNodeWithContentDescription("Keyboard").performClick()
        compose.onNodeWithText("Stickers").assertDoesNotExist()
    }

    private fun menu(item: String) {
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText(item).performClick()
    }

    /** ⋮ → Details, then the row that says [item]. */
    private fun inDetails(item: String) {
        menu("Details")
        compose.onNodeWithTag(DETAILS_LIST_TAG).performScrollToNode(hasText(item))
        compose.onNodeWithText(item).performClick()
    }

    @Test
    fun theMenuKeepsToWhatIsWantedOften() {
        showChat(groupChat, direct = false)
        compose.onNodeWithContentDescription("More options").performClick()
        for (item in listOf("Details", "Search", "Mute", "Archive")) compose.onNodeWithText(item).assertIsDisplayed()
        for (item in listOf("Add people", "Starred", "Chat theme", "Trash", "Leave group")) compose.onNodeWithText(item).assertDoesNotExist()
        compose.onNodeWithText("Archive").performClick()
        compose.runOnIdle { assertEquals(listOf("archive"), calls) }
    }

    @Test
    fun blockingFromADirectChatReportsSpamUnlessUnticked() {
        showChat(roomDetails = detailsActions(mayaDetails))
        inDetails("Block & report spam")
        compose.onNodeWithText("Block Maya?").assertIsDisplayed()
        assertEquals(emptyList<String>(), calls)
        compose.onNodeWithText("Yes").performClick()
        compose.onNodeWithText("Block & report spam").performClick()
        compose.onNodeWithText("Report as spam").performClick()
        compose.onNodeWithText("Yes").performClick()
        compose.runOnIdle { assertEquals(listOf("report:@maya:example.org", "block:@maya:example.org"), calls) }
    }

    @Test
    fun aSuggestedReplyIsPutInTheComposerNotSent() {
        showChat(messages = listOf(message("1", "Are you free on Thursday?")), suggestReplies = true)
        shot("smart-replies")
        compose.onNodeWithText("Not right now").performClick()
        compose.waitForIdle()
        assertEquals(emptyList<String>(), calls)
        // The suggestions step aside for what is being written.
        compose.onAllNodesWithText("Can I call you later?").assertCountEquals(0)
        compose.onNodeWithContentDescription("Send").performClick()
        assertEquals(listOf("send:Not right now"), calls)
    }

    @Test
    fun suggestionsCanBeTurnedOff() {
        showChat(messages = listOf(message("1", "Are you free on Thursday?")))
        compose.onAllNodesWithText("Not right now").assertCountEquals(0)
    }

    @Test
    fun trashAsksFirst() {
        showChat()
        inDetails("Trash")
        compose.onNodeWithText("Move chat to trash?").assertIsDisplayed()
        compose.onNodeWithText("Move to trash").performClick()
        compose.runOnIdle { assertEquals(listOf("delete"), calls) }
    }

    @Test
    fun theDetailsOpenTheChatThemes() {
        showChat(settings = ChatSettings(theme = "Teal"))
        shot("theme-teal")
        inDetails("Chat theme")
        compose.onNodeWithTag(CHAT_THEME_PAGE_TAG).assertIsDisplayed()
        compose.onNodeWithText("Apply").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Violet").performScrollTo().performClick()
        compose.onNodeWithText("Night").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("nothing changes before Apply", emptyList<String>(), calls) }
        compose.onNodeWithText("Apply").performClick()
        compose.runOnIdle { assertEquals(listOf("theme:Violet:Night"), calls) }
        compose.onNodeWithTag(CHAT_THEME_PAGE_TAG).assertDoesNotExist()
    }

    @Test
    fun searchCountsResultsAndStepsThroughThem() {
        showChat(chat + message("6", "Dinner it is", own = true, minute = 8))
        menu("Search")
        compose.onNode(hasSetTextAction() and hasText("Search messages")).performTextInput("dinner")
        compose.onNodeWithText("1/2 results found").assertIsDisplayed()
        shot("search")
        compose.onNodeWithContentDescription("Older match").performClick()
        compose.onNodeWithText("2/2 results found").assertIsDisplayed()
        compose.onNodeWithContentDescription("Newer match").performClick()
        compose.onNodeWithText("1/2 results found").assertIsDisplayed()
    }

    @Test
    fun emojiAloneAreLargeAndReactionsAndPlacesShow() {
        showChat(
            chat.dropLast(1) + listOf(
                message("e", "🎉🥳", minute = 6),
                message("p", "Location: geo:52.52,13.405", minute = 7).copy(location = SharedLocation(52.52, 13.405, null)),
                message("r", "See you there", own = true, minute = 8).copy(
                    reactions = listOf("👍", "❤️"),
                    reactionSenders = mapOf("👍" to listOf("@maya:example.org", "@me:example.org"), "❤️" to listOf("@maya:example.org")),
                ),
            ),
            ownUserId = "@me:example.org",
        )
        shot("rich")
        compose.onNodeWithContentDescription("Reactions").performClick()
        compose.onNodeWithTag(REACTIONS_SHEET_TAG).assertIsDisplayed()
        // Only your own reaction can be taken back.
        compose.onAllNodesWithText("Tap to remove").assertCountEquals(1)
        compose.onNodeWithText("Tap to remove").performClick()
        compose.runOnIdle { assertEquals(listOf("react:\$r:👍"), calls) }
    }

    @Test
    fun aFestiveMessagePlaysAnEffectOnlyWhenItArrives() {
        val messages = mutableStateOf(chat + message("old", "Happy birthday!", minute = 7))
        compose.setContent { SendTheme(ThemeChoice.Light) { ScreenEffects(messages.value, enabled = true) } }
        compose.waitForIdle()
        compose.onNodeWithTag(SCREEN_EFFECT_TAG).assertDoesNotExist()
        compose.mainClock.autoAdvance = false
        val arrived = message("new", "Congratulations!", minute = 8).copy(timestampMillis = System.currentTimeMillis() + 1_000)
        compose.runOnUiThread { messages.value += arrived }
        repeat(5) {
            compose.runOnUiThread { Snapshot.sendApplyNotifications() }
            compose.mainClock.advanceTimeByFrame()
        }
        compose.mainClock.advanceTimeBy(1_500)
        compose.onNodeWithTag(SCREEN_EFFECT_TAG).assertExists()
        System.getProperty("send.screenshots")?.takeIf { it.isNotBlank() }?.let {
            File(it, "confetti.png").outputStream().use { out -> compose.onNodeWithTag(SCREEN_EFFECT_TAG).captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, out) }
        }
        compose.mainClock.advanceTimeBy(4_000)
        compose.onNodeWithTag(SCREEN_EFFECT_TAG).assertDoesNotExist()
    }

    @Test
    fun pinchingGrowsTheTextAndKeepsTheSize() {
        val zooms = mutableListOf<Float>()
        showChat(onTextZoom = { zooms += it })
        val node = compose.onNodeWithText("Sure thing")
        val before = node.fetchSemanticsNode().size.height
        compose.onRoot().performTouchInput {
            pinch(center - Offset(100f, 0f), center - Offset(200f, 0f), center + Offset(100f, 0f), center + Offset(200f, 0f), durationMillis = 300)
        }
        compose.waitForIdle()
        assertEquals(1, zooms.size)
        assertTrue("zoomed to ${zooms[0]}", zooms[0] > 1.4f)
        assertTrue(node.fetchSemanticsNode().size.height > before)
        shot("zoomed")
        // A second pinch starts from that size.
        compose.onRoot().performTouchInput {
            pinch(center - Offset(200f, 0f), center - Offset(100f, 0f), center + Offset(200f, 0f), center + Offset(100f, 0f), durationMillis = 300)
        }
        compose.waitForIdle()
        assertTrue("back to ${zooms.last()}", zooms.size == 2 && zooms[1] < zooms[0])
    }

    @Test
    fun theListMarksFailedAndMutedForNowAndFilters() {
        val now = System.currentTimeMillis()
        show {
            HomeScreen(
                rooms = listOf(
                    MatrixRoom("!a:x", "Maya Chen", encrypted = true, direct = true, lastMessage = "You: Sure thing", lastTimestampMillis = now - 5 * 60_000L - 1_000, lastMessageFailed = true),
                    MatrixRoom("!b:x", "Camping", encrypted = true, direct = false, lastMessage = "Sam: And the stove", lastTimestampMillis = now, unreadCount = 3),
                    MatrixRoom("!c:x", "Sam", encrypted = true, direct = true, lastMessage = "Ok", lastTimestampMillis = now - 26 * 3_600_000L),
                ),
                onOpen = {}, error = "", notice = "", creatingDirectRoom = false,
                onCreateDirectRoom = { _, _ -> }, onCreateGroup = { _, _, _ -> }, onAccount = {}, onVerifyDevice = null,
                mutedForNowIds = setOf("!c:x"), starredRoomIds = setOf("!a:x"),
                listActions = ConversationListActions({ _, _ -> }, { _, _ -> }, { _, _ -> }, { _, _ -> }, {}, {}, setMutedUntil = { rooms, until -> calls += "muteFor:${rooms.single().name}:${until != null}" }),
            )
        }
        shot("home-states")
        compose.onNodeWithText("5 min").assertIsDisplayed()
        compose.onNodeWithContentDescription("Not sent").assertIsDisplayed()
        compose.onNodeWithContentDescription("Muted for now").assertIsDisplayed()
        // Selecting: "Mute for…" asks how long, ending it doesn't.
        compose.onNodeWithText("Camping").performTouchInput { longClick() }
        shot("home-selection")
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Mute for…").performClick()
        compose.onNodeWithText("8 hours").performClick()
        compose.onNodeWithText("Sam").performTouchInput { longClick() }
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Turn notifications back on").performClick()
        compose.runOnIdle { assertEquals(listOf("muteFor:Camping:true", "muteFor:Sam:false"), calls) }
        compose.onNodeWithContentDescription("Search").performClick()
        compose.onNodeWithText("Groups").performClick()
        shot("home-search")
        compose.onNodeWithText("Camping").assertIsDisplayed()
        compose.onNodeWithText("Maya Chen").assertDoesNotExist()
        compose.onNodeWithText("Starred").performClick()
        compose.onNodeWithText("Maya Chen").assertIsDisplayed()
        compose.onNodeWithText("Camping").assertDoesNotExist()
        compose.onNodeWithContentDescription("Close search").performClick()
        compose.onNodeWithText("Camping").assertIsDisplayed()
    }

    @Test
    fun aPersonsCardMessagesAndBlocks() {
        show { PersonCard(RoomPerson("@sam:example.org", "Sam", null), onMessage = { calls += "message" }, onBlock = { calls += "block" }) }
        shot("person")
        compose.onNodeWithText("Message").performClick()
        compose.onNodeWithText("Block").performClick()
        assertEquals(listOf("message", "block"), calls)
    }

    @Test
    fun sharingAPlaceShowsItBeforeSending() {
        show { ShareLocationContent(find = { SharedLocation(52.52, 13.405, 12.0) }, onSend = { calls += it.geoUri }) }
        shot("location")
        compose.onNodeWithText("Send").performClick()
        assertEquals(1, calls.size)
        assertTrue(calls[0], calls[0].startsWith("geo:52.52"))
    }

    @Test
    fun detailsShowThemeTimedMuteAndPeople() {
        show {
            ConversationDetailsScreen(
                title = "Maya", isDirect = true, avatarUrl = null, actions = detailsActions(mayaDetails), refreshKey = 0, muted = false,
                shared = SharedContentHolder(SharedContentState(emptyList(), true)), loadMedia = { _, _ -> error("unused") }, onCall = {}, onSearch = {}, onStarred = {}, starredCount = 1,
                onMedia = {}, onOpenMedia = {}, onBack = {}, settings = ChatSettings(theme = "Violet", mutedUntilMillis = MUTE_FOREVER),
                onChatTheme = { calls += "pickTheme" },
            )
        }
        shot("details")
        val list = compose.onNodeWithTag(DETAILS_LIST_TAG)
        list.performScrollToNode(hasText("Chat theme"))
        compose.onNodeWithText("Chat theme").performClick()
        compose.onNodeWithText("Turn off").performClick()
        list.performScrollToNode(hasText("Create group"))
        shot("details-people")
        compose.onNodeWithText("1 other person").assertIsDisplayed()
        assertEquals(listOf("pickTheme", "muteUntil:null"), calls)
    }

    @Test
    fun detailsOfABigGroupBuildAHundredPeopleRows() {
        val people = (1..150).map { RoomPerson("@person$it:example.org", "Person $it", null, isMe = it == 1) }
        val loaded = RoomDetails(
            roomId = "!big:example.org", name = "Big group", topic = null, avatarUrl = null, direct = false, encrypted = true,
            people = people, notifications = NotificationLevel.All,
            canInvite = true, canRename = false, canSetTopic = false, canSetAvatar = false, dmUserId = null, dmIdentity = null,
        )
        show {
            ConversationDetailsScreen(
                title = "Big group", isDirect = false, avatarUrl = null, actions = detailsActions(loaded), refreshKey = 0, muted = false,
                shared = SharedContentHolder(SharedContentState(emptyList(), true)), loadMedia = { _, _ -> error("unused") }, onCall = {}, onSearch = {}, onStarred = null,
                onMedia = {}, onOpenMedia = {}, onBack = {},
            )
        }
        val list = compose.onNodeWithTag(DETAILS_LIST_TAG)
        // The header counts everyone, even though only a hundred rows are built below.
        list.performScrollToNode(hasText("150 people"))
        compose.onNodeWithText("150 people").assertIsDisplayed()
        list.performScrollToNode(hasText("+50 more"))
        compose.onNodeWithText("+50 more").assertIsDisplayed()
        compose.onNodeWithText("Person 100").assertExists()
        compose.onNodeWithText("Person 101").assertDoesNotExist()
    }

    @Test
    fun starredMessagesOpenAndUnstar() {
        show {
            StarredMessagesScreen(
                title = "Maya", isDirect = true,
                starredIds = setOf("\$4"),
                load = { listOf(StarredMessage("\$4", "Maya", false, "Dinner on Thursday?", System.currentTimeMillis() - 5 * 60_000L)) },
                onOpen = { calls += "open:$it" }, onUnstar = { calls += "unstar:$it" }, onBack = { calls += "back" },
            )
        }
        shot("starred")
        compose.onNodeWithText("Dinner on Thursday?").performClick()
        compose.onNodeWithContentDescription("Unstar").performClick()
        compose.onNodeWithContentDescription("Close").performClick()
        assertEquals(listOf("open:\$4", "unstar:\$4", "back"), calls)
    }

    @Test
    fun settingsSwitchPinchToZoomAndEffects() {
        show {
            SettingsScreen(
                notificationSummary = "On", onNotifications = {}, sounds = true, onSounds = {}, theme = ThemeChoice.System, onTheme = {},
                linkPreviews = true, onLinkPreviews = {}, securitySummary = "Device verified", onSecurity = {}, onDevices = {}, onBlocked = {},
                onArchived = {}, onAbout = {}, onBack = {},
                pinchToZoom = true, onPinchToZoom = { calls += "zoom:$it" }, expressive = false, onExpressive = { calls += "effects:$it" }, onBubbles = { calls += "bubbles" },
            )
        }
        shot("settings")
        compose.onNodeWithText("Bubbles").performScrollTo().performClick()
        compose.onNodeWithText("Pinch to zoom").performScrollTo().performClick()
        compose.onNodeWithText("Reactions & effects").performScrollTo().performClick()
        compose.onNodeWithText("Show expressive animations").performClick()
        assertEquals(listOf("bubbles", "zoom:false", "effects:true"), calls)
    }

    @Test
    fun aChatThemeIsPicked() {
        show { ChatThemeScreen(ChatLook(ChatTheme.Rose, "Sunset"), photos = null, onApply = { calls += it.toString() }, onBack = {}) }
        shot("theme-picker")
        compose.onNodeWithContentDescription("Preview: Rose, Sunset").assertExists()
        compose.onNodeWithText("Reset to default").performClick()
        compose.onNodeWithText("Apply").performClick()
        assertEquals(listOf(ChatLook().toString()), calls)
    }

    @Test
    fun aGroupsDetailsOfferLeavingInsteadOfBlocking() {
        showChat(groupChat, direct = false)
        inDetails("Leave group")
        compose.onNodeWithText("Block & report spam").assertDoesNotExist()
        compose.onNodeWithText("Leave this group?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithTag(DETAILS_LIST_TAG).performScrollToNode(hasText("Add people"))
        compose.onNodeWithText("Add people").assertIsDisplayed()
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun aFailedMessageOffersToSendAgainOrDelete() {
        showChat(chat + message("failed", "On my way", own = true, minute = 9, status = DeliveryStatus.Failed))
        shot("not-sent")
        compose.onNodeWithText("Check options", substring = true).performClick()
        compose.onNodeWithText("Send again").performClick()
        compose.onNodeWithText("Check options", substring = true).performClick()
        compose.onNodeWithText("Delete").performClick()
        assertEquals(listOf("resend:\$failed", "deleteMessage:\$failed"), calls)
    }

    @Test
    fun pickingSeveralMessagesShowsCheckCircles() {
        showChat(starred = setOf("\$4"))
        compose.onNodeWithContentDescription("Starred").assertIsDisplayed()
        compose.onNodeWithText("I can book it now").performTouchInput { longClick() }
        shot("long-press")
        compose.onNodeWithText("Select more").performClick()
        shot("select")
        val checks = compose.onAllNodesWithContentDescription("Select message")
        checks.assertCountEquals(chat.size)
        checks[0].assertIsOn()
    }

    @Test
    fun theAccountPageMarksEverythingRead() {
        show {
            AccountSheet(
                userId = "@alice:example.org", profile = OwnProfile("Alice", null), securitySummary = "Device verified · recovery on",
                onSecurity = {}, onSignOut = {}, onDismiss = { calls += "close" }, onSettings = {}, onProfile = {},
                onArchived = {}, onBlocked = {}, onTrash = {}, onMarkAllRead = { calls += "read" },
            )
        }
        shot("account")
        compose.onNodeWithText("Mark all as read").performClick()
        compose.onNodeWithContentDescription("Close").performClick()
        assertEquals(listOf("read", "close"), calls)
    }

    @Test
    fun darkConversation() {
        showChat(groupChat, direct = false, dark = true, unread = 1)
        shot("dark-group")
        compose.onNodeWithText("Perfect").assertIsDisplayed()
    }

    @Test
    @Config(fontScale = 2f)
    fun panelsFitAtDoubleFontSize() {
        showChat()
        compose.onNodeWithContentDescription("Attach file").performClick()
        shot("large-attachments")
        compose.onNodeWithText("Gallery").assertIsDisplayed()
        compose.onNodeWithContentDescription("Voice message").assertIsDisplayed()
    }

    @Test
    fun anAtSignOffersThePeopleInAGroup() {
        val sam = RoomPerson("@sam:example.org", "Sam", null)
        val loaded = kotlinx.coroutines.runBlocking { details.load() }.let { it.copy(people = it.people + sam + RoomPerson("@maya:example.org", "Maya", null)) }
        val sent = mutableListOf<Pair<String, List<RoomPerson>>>()
        showChat(groupChat, direct = false, roomDetails = detailsActions(loaded), onSendMentioning = { text, mentions -> sent += text to mentions })
        val composer = compose.onNode(hasSetTextAction())
        composer.performTextInput("Thanks @s")
        compose.waitForIdle()
        shot("mention")
        compose.onNodeWithTag(MENTION_CHOICES_TAG).assertIsDisplayed()
        compose.onNodeWithText("@sam:example.org").performClick()
        composer.performTextInput("see you")
        compose.onNodeWithContentDescription("Send").performClick()
        compose.waitForIdle()
        assertEquals(listOf("Thanks @Sam see you" to listOf(sam)), sent)
    }

    @Test
    fun aTextBeingEditedIsNotKeptAsADraft() {
        val kept = mutableListOf<String>()
        showChat(listOf(chat[2].copy(editable = true)), text = "half a thought", onKeepDraft = { kept += it })
        compose.onNodeWithText("Sure thing").performTouchInput { longClick() }
        compose.onNodeWithText("Edit").performClick()
        compose.waitForIdle()
        assertEquals(setOf("half a thought"), kept.toSet())
    }

    @Test
    fun aDraftIsKeptOnAPauseAndOnLeavingNotPerKeystroke() {
        compose.mainClock.autoAdvance = false
        val kept = mutableListOf<String>()
        var shown by mutableStateOf(true)
        showChat(onKeepDraft = { kept += it }, shown = { shown })
        compose.mainClock.advanceTimeBy(100)
        assertEquals("a blank draft is kept at once", listOf(""), kept)
        val composer = compose.onNode(hasSetTextAction())
        composer.performTextInput("hello")
        compose.mainClock.advanceTimeBy(100)
        composer.performTextInput(" there")
        compose.mainClock.advanceTimeBy(300)
        assertEquals("typing keeps nothing yet", listOf(""), kept)
        compose.mainClock.advanceTimeBy(300)
        assertEquals("a pause keeps the draft", listOf("", "hello there"), kept)
        composer.performTextReplacement("hello there!")
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithText("hello there!").assertExists()
        assertEquals(listOf("", "hello there"), kept)
        compose.runOnUiThread { shown = false }
        repeat(5) {
            compose.runOnUiThread { Snapshot.sendApplyNotifications() }
            compose.mainClock.advanceTimeByFrame()
        }
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        assertEquals("leaving keeps it at once", listOf("", "hello there", "hello there!"), kept)
    }

    @Test
    fun aMessageCanRemindYouLater() {
        val asked = mutableListOf<Pair<String, Long?>>()
        var reminded by mutableStateOf(emptySet<String>())
        showChat(reminded = { reminded }, onRemind = { message, at ->
            asked += message.id to at
            reminded = if (at == null) emptySet() else setOf(message.id)
        })
        compose.onNodeWithText("I can book it now").performTouchInput { longClick() }
        compose.waitForIdle()
        shot("remind-menu")
        compose.onNodeWithText("Remind me").performClick()
        compose.onNodeWithText("Tomorrow, 8:00", substring = true).performClick()
        compose.waitForIdle()
        assertEquals("\$5", asked.single().first)
        assertTrue(asked.single().second!! > System.currentTimeMillis())
        compose.onNodeWithText("I can book it now").performTouchInput { longClick() }
        compose.onNodeWithText("Remove reminder").performClick()
        compose.waitForIdle()
        assertEquals("\$5" to null, asked.last())
    }

    @Test
    fun aPersonIsVerifiedByName() {
        show { VerificationScreen(flow = VerificationFlow.Verified, onMatch = {}, onMismatch = {}, onCancel = {}, onDone = {}, peer = "Maya") }
        compose.onNodeWithText("Maya verified").assertIsDisplayed()
        shot("verified-person")
    }

    private fun callOn(state: dev.send.matrix.calls.CallScreenState, actions: dev.send.matrix.calls.CallScreenActions = dev.send.matrix.calls.CallScreenActions()) =
        compose.setContent { dev.send.matrix.calls.CallScreen(state, actions, video = { _, _, _ -> }, now = { 75_000L }) }

    private val voiceCall = dev.send.matrix.calls.CallScreenState("Maya", phase = dev.send.matrix.calls.CallPhase.Connected, connectedAt = 0L)

    @Test fun aVoiceCallLooksLikeAPhoneCall() {
        var camera: Boolean? = null
        callOn(voiceCall, dev.send.matrix.calls.CallScreenActions(onCamera = { camera = it }))
        compose.onNodeWithText("Maya").assertIsDisplayed()
        for (name in listOf("Mute", "Speaker", "Video", "End call", "More options")) compose.onNodeWithContentDescription(name).assertIsDisplayed()
        compose.onNodeWithContentDescription("You").assertDoesNotExist()
        compose.onNodeWithContentDescription("Video").performClick()
        assertEquals(true, camera)
    }

    @Test fun anUnverifiedSessionIsToldNobodyHearsIt() {
        var verify = 0
        callOn(voiceCall.copy(deviceUnverified = true, unheard = listOf("Maya")), dev.send.matrix.calls.CallScreenActions(onVerify = { verify++ }))
        compose.onNodeWithText("This device isn't verified").assertIsDisplayed()
        compose.onNodeWithText("You can't hear or see Maya").assertIsDisplayed()
        // One line each until asked for more.
        compose.onNodeWithText("Ask them to check Security", substring = true).assertDoesNotExist()
        compose.onNodeWithText("You can't hear or see Maya").performClick()
        compose.onNodeWithText("Ask them to check Security", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Verify").performClick()
        assertEquals(1, verify)
    }

    @Test fun aRowOfNewCallPlacesAVoiceCall() {
        var placed: Boolean? = null
        compose.setContent { NewCallScreen(listOf(MatrixRoom("!a", "Maya", encrypted = true, direct = true)), onCall = { _, video -> placed = video }, onBack = {}) }
        compose.onNodeWithText("Maya").performClick()
        assertEquals(false, placed)
    }
}
