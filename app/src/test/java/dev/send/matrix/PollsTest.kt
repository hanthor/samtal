package dev.send.matrix

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.MsgLikeContent
import org.matrix.rustcomponents.sdk.MsgLikeKind
import org.matrix.rustcomponents.sdk.PollAnswer
import org.matrix.rustcomponents.sdk.PollKind
import org.matrix.rustcomponents.sdk.TimelineItemContent
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import uniffi.ruma_events.MessageLikeEventType

private const val ME = "@me:example.org"
private const val MAYA = "@maya:example.org"
private const val SAM = "@sam:example.org"

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class PollsTest {
    @get:Rule val compose = createComposeRule()

    private val options = listOf(PollOption("a", "Thai"), PollOption("b", "Pizza"), PollOption("c", "Whatever is open late on a Sunday"))
    private val food = Poll("Where shall we eat?", options, votes = mapOf("a" to listOf(MAYA), "b" to listOf(SAM, ME)))
    private val calls = mutableListOf<String>()

    private fun message(id: String, poll: Poll? = null, own: Boolean = false, unshown: String? = null, text: String = poll?.question.orEmpty()) = MatrixMessage(
        id = "\$$id", sender = if (own) ME else MAYA, text = text, own = own, timestampMillis = 1_790_000_000_000, reactions = emptyList(),
        senderName = if (own) "Me" else "Maya", poll = poll, unshown = unshown,
    )

    private val actions = PollActions(
        create = { calls += "create $it" },
        vote = { id, ids -> calls += "vote $id $ids" },
        end = { calls += "end $it" },
    )

    private fun chat(messages: () -> List<MatrixMessage>, dark: Boolean = false, fontScale: Float = 1f, polls: PollActions? = actions) = compose.setContent {
        SendTheme(if (dark) ThemeChoice.Dark else ThemeChoice.Light) { AtFontScale(fontScale) {
            ConversationScreen(
                title = "Camping", isDirect = false, draft = "", onDraft = {}, messages = messages(), onBack = {}, onSend = {}, onOlder = {},
                onReact = { _, _ -> }, onCall = {}, onSendAttachment = {}, onSendVoice = {}, loadMedia = { _, _ -> error("No media.") }, uploading = false,
                error = "", decryptionActionLabel = null, onDecryptionAction = {}, ownUserId = ME, polls = polls,
            )
        } }
    }

    @Composable
    private fun AtFontScale(scale: Float, content: @Composable () -> Unit) =
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) { content() }

    @Test
    fun aVoteReplacesTheOneBeforeAndSeveralAddUp() {
        assertEquals(listOf("a"), food.voteAfterTap("a", ME))
        assertNull("Already chosen", food.voteAfterTap("b", ME))
        assertNull("Unknown answer", food.voteAfterTap("x", ME))
        assertNull(food.copy(ended = true).voteAfterTap("a", ME))
        val several = food.copy(maxSelections = 2)
        assertEquals(listOf("a", "b"), several.voteAfterTap("a", ME))
        assertEquals("Taken back", emptyList<String>(), several.voteAfterTap("b", ME))
        assertNull("No more than two", several.copy(votes = mapOf("a" to listOf(ME), "b" to listOf(ME))).voteAfterTap("c", ME))
    }

    @Test
    fun sharesAreOfThePeopleWhoVoted() {
        assertEquals(1f / 3, food.share(options[0]), 0.001f)
        assertEquals(0f, food.copy(votes = emptyMap()).share(options[0]), 0f)
        val several = food.copy(maxSelections = 3, votes = mapOf("a" to listOf(ME, SAM), "b" to listOf(ME)))
        assertEquals(1f, several.share(options[0]), 0f)
        assertEquals(0.5f, several.share(options[1]), 0f)
        val tally = pollTally(food.copy(ended = true), ME)
        assertEquals(food.voters.size, tally.voters)
        assertEquals(food.chosenBy(ME), tally.chosen)
        options.forEach { option ->
            assertEquals(food.count(option), tally.count(option))
            assertEquals(food.share(option), tally.share(option), 0f)
            assertEquals(food.copy(ended = true).won(option), tally.won(food.copy(ended = true), option))
        }
        assertFalse("Nobody wins before the end", food.won(options[1]))
        assertEquals(listOf(false, true, false), options.map(food.copy(ended = true)::won))
        assertTrue(options.none(food.copy(ended = true, votes = emptyMap())::won))
    }

    @Test
    fun theTallyAgreesWithThePollEvenForAnAnswerThePollDoesNotHave() {
        // Votes for a removed answer: Poll.count and Poll.share answer for it, Poll.voters leaves its
        // voters out, and Poll.won measures against the poll's own answers. The tally must match all three.
        val removed = PollOption("x", "Removed")
        val poll = food.copy(
            ended = true,
            votes = mapOf(
                "a" to listOf(ME),
                "b" to listOf(MAYA, SAM),
                "x" to listOf(ME, MAYA, SAM, "@jo:example.org"),
            ),
        )
        val tally = pollTally(poll, ME)
        assertEquals(poll.voters.size, tally.voters)
        assertEquals(setOf("a"), tally.chosen)
        (options + removed).forEach { option ->
            assertEquals("count ${option.id}", poll.count(option), tally.count(option))
            assertEquals("share ${option.id}", poll.share(option), tally.share(option), 0f)
            assertEquals("won ${option.id}", poll.won(option), tally.won(poll, option))
        }
        assertTrue("the most votes of the poll's own answers wins", tally.won(poll, options[1]))
        assertFalse("a removed answer with more votes wins nothing", tally.won(poll, removed))

        // A voter listed twice counts twice for the answer and once among the people, as Poll has it.
        val doubled = food.copy(votes = mapOf("a" to listOf(ME, ME)))
        val doubledTally = pollTally(doubled, ME)
        assertEquals(doubled.count(options[0]), doubledTally.count(options[0]))
        assertEquals(doubled.voters.size, doubledTally.voters)
        assertEquals(doubled.share(options[0]), doubledTally.share(options[0]), 0f)

        val answerless = pollTally(food.copy(options = emptyList(), votes = mapOf("x" to listOf(ME)), ended = true), ME)
        assertEquals(0, answerless.voters)
        assertFalse(answerless.won(food.copy(options = emptyList(), ended = true), removed))
    }

    @Test
    fun aPollNeedsAQuestionAndTwoDifferentAnswers() {
        assertNull(pollDraft(" ", listOf("Yes", "No"), several = false, disclosed = true))
        assertNull(pollDraft("Coming?", listOf("Yes", " Yes", ""), several = false, disclosed = true))
        assertEquals(PollDraft("Coming?", listOf("Yes", "No"), several = true, disclosed = false), pollDraft(" Coming? ", listOf("Yes ", "", "No"), several = true, disclosed = false))
        assertEquals(MAX_POLL_ANSWERS, pollDraft("Which?", List(25) { "$it" }, several = false, disclosed = true)?.answers?.size)
    }

    @Test
    fun readsThePollOfTheSdk() {
        val sdk = MsgLikeKind.Poll("Tea?", PollKind.UNDISCLOSED, 1uL, listOf(PollAnswer("1", "Yes"), PollAnswer("2", "No")), mapOf("1" to listOf(MAYA)), null, false)
        assertEquals(Poll("Tea?", listOf(PollOption("1", "Yes"), PollOption("2", "No")), mapOf("1" to listOf(MAYA)), 1, disclosed = false, ended = false), sdk.toPoll())
        assertTrue(sdk.copy(endTime = 5uL).toPoll().ended)
    }

    @Test
    fun saysWhatItCannotShowAndLeavesTheRest() {
        fun other(type: MessageLikeEventType) = unshownLine(TimelineItemContent.MsgLike(MsgLikeContent(MsgLikeKind.Other(type), null, null, null)))
        assertEquals("Call that Samtal can't answer", unshownLine(TimelineItemContent.CallInvite))
        assertEquals("Message that Samtal can't read", unshownLine(TimelineItemContent.FailedToParseMessageLike("m.room.message", "bad")))
        assertEquals("Poll that Samtal can't show", unshownLine(TimelineItemContent.FailedToParseMessageLike("org.matrix.msc3381.poll.start", "bad")))
        assertNull(unshownLine(TimelineItemContent.FailedToParseMessageLike("m.reaction", "bad")))
        assertEquals("Voice message that Samtal can't show", other(MessageLikeEventType.Voice))
        assertNull(other(MessageLikeEventType.CallCandidates))
        assertNull(other(MessageLikeEventType.Reaction))
        assertEquals("Album with 3 items that Samtal can't show", albumLine(3))
    }

    @Test
    fun aPollIsNamedAndOffersOnlyWhatWorks() {
        val message = message("p", food, own = true).copy(editable = true)
        assertEquals("Poll: Where shall we eat?", messagePreviewText(message))
        assertEquals("Call that Samtal can't answer", messagePreviewText(message("c", unshown = OLD_CALL_LINE)))
        with(actionsFor(message)) { assertTrue(reply && copy && delete && react && !forward && !edit) }
        assertEquals(emptyList<String>(), smartReplies(message("q", food.copy(question = "Are you coming?")), 1_790_000_000_000))
        assertTrue(AttachmentShortcut.Poll in attachmentShortcuts(stickers = false, schedule = false, poll = true))
    }

    @Test
    fun votingAndWhoVoted() {
        chat({ listOf(message("p", food)) })
        shot("poll-incoming")
        val pizza = compose.onNode(hasText("Pizza") and hasContentDescription("2 votes, 67%", substring = true))
        pizza.assertIsSelected()
        compose.onNodeWithText("Thai").assertIsNotSelected().assertHeightIsAtLeast(48.dp).performClick()
        compose.runOnIdle { assertEquals(listOf("vote \$p [a]"), calls) }
        compose.onAllNodesWithText("End poll").assertCountEquals(0)
        compose.onNodeWithText("3 people voted").performClick()
        compose.onNodeWithText("Pizza · 2").assertIsDisplayed()
        compose.onNodeWithText("You").assertIsDisplayed()
        // Sam hasn't written here: their name comes from the Matrix ID.
        compose.onNodeWithText("sam").assertIsDisplayed()
    }

    @Test
    fun hiddenResultsShowOnceThePollEnds() {
        var poll by mutableStateOf(food.copy(disclosed = false, maxSelections = 2))
        chat({ listOf(message("p", poll, own = true)) }, dark = true)
        shot("poll-hidden")
        compose.onNodeWithText("67%", substring = true).assertDoesNotExist()
        compose.onNodeWithText("3 people voted · Results show when the poll ends").assertIsDisplayed()
        assertEquals(ToggleableState.On, compose.onNodeWithText("Pizza").fetchSemanticsNode().config[SemanticsProperties.ToggleableState])
        compose.onNodeWithText("End poll").performClick()
        compose.onNodeWithText("End poll?").assertIsDisplayed()
        compose.onAllNodesWithText("End poll")[1].performClick()
        compose.runOnIdle {
            assertEquals(listOf("end \$p"), calls)
            poll = poll.copy(ended = true)
        }
        compose.onNode(hasText("Pizza") and hasContentDescription("Most votes", substring = true) and hasContentDescription("2 votes, 67%", substring = true)).assertHasNoClickAction()
        // The totals are told, who voted for what isn't.
        compose.onNodeWithText("3 people voted").performClick()
        compose.onNodeWithText("Pizza · 2").assertDoesNotExist()
        compose.onNodeWithText("End poll").assertDoesNotExist()
        shot("poll-ended")
    }

    @Test
    fun aLongPressOnAnAnswerSelectsTheMessage() {
        chat({ listOf(message("p", food)) })
        compose.onNodeWithText("Thai").performTouchInput { longClick() }
        compose.onNodeWithText("Reply").assertIsDisplayed()
        compose.runOnIdle { assertEquals(emptyList<String>(), calls) }
    }

    @Test
    fun aPollNotYetSentCannotBeAnswered() {
        chat({ listOf(message("p", food.copy(votes = emptyMap()), own = true).copy(status = DeliveryStatus.Sending)) }, fontScale = 2f)
        compose.onNodeWithText("Thai").assertHasNoClickAction()
        compose.onNodeWithText("End poll").assertDoesNotExist()
        shot("poll-large-text")
    }

    @Test
    fun whatSendCannotShowLeavesALine() {
        chat({ listOf(message("c", unshown = OLD_CALL_LINE), message("g", unshown = albumLine(3), text = "From the lake", own = true)) })
        compose.onNodeWithText("Call that Samtal can't answer").assertIsDisplayed()
        compose.onNodeWithText("From the lake").assertIsDisplayed()
        shot("unshown")
    }

    @Test
    fun aPollInAThreadIsAnsweredButNoneIsMadeThere() {
        chat({ listOf(message("p", food, own = true)) }, polls = PollActions(create = null, vote = actions.vote, end = actions.end))
        compose.onNodeWithText("Thai").performClick()
        compose.runOnIdle { assertEquals(listOf("vote \$p [a]"), calls) }
        compose.onNodeWithText("End poll").assertIsDisplayed()
        compose.onNodeWithContentDescription("Attach file").performClick()
        compose.onNodeWithText("Files").assertExists()
        compose.onNodeWithText("Poll").assertDoesNotExist()
    }

    @Test
    fun writesAPollFromTheAttachments() {
        chat({ emptyList() })
        compose.onNodeWithContentDescription("Attach file").performClick()
        compose.onNodeWithText("Poll").performClick()
        compose.onNodeWithTag(POLL_SEND_TAG).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("Question").performTextInput("Coming?")
        compose.onNodeWithText("Answer 1").performTextInput("Yes")
        compose.onNodeWithText("Answer 2").performTextInput("No")
        compose.onNodeWithText("Add answer").performClick()
        compose.onNodeWithText("Answer 3").performTextInput("Maybe")
        compose.onNodeWithText("Allow several answers").performScrollTo().performClick()
        shot("poll-create")
        compose.onNodeWithContentDescription("Remove answer 2").performScrollTo().performClick()
        compose.onNodeWithTag(POLL_SEND_TAG).performScrollTo().assertIsEnabled().performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(listOf("create ${PollDraft("Coming?", listOf("Yes", "Maybe"), several = true, disclosed = true)}"), calls) }
        compose.onNodeWithTag(POLL_SEND_TAG).assertDoesNotExist()
    }

    @Test
    fun aPollThatCouldNotBeSentIsKept() {
        var closed = 0
        compose.setContent { SendTheme(ThemeChoice.Dark) { Column { CreatePollScreen(create = { error("No connection.") }, onClose = { closed++ }) } } }
        compose.onNodeWithText("Question").performTextInput("Coming?")
        compose.onNodeWithText("Answer 1").performTextInput("Yes")
        compose.onNodeWithText("Answer 2").performTextInput("No")
        compose.onNodeWithTag(POLL_SEND_TAG).performScrollTo().performClick()
        compose.onNodeWithText("No connection.").assertExists()
        compose.onNodeWithText("Coming?").assertExists()
        shot("poll-create-dark")
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Discard poll?").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, closed) }
        compose.onNodeWithText("Discard").performClick()
        compose.runOnIdle { assertEquals(1, closed) }
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        saveScreenshot(compose, name)
    }

    @Test
    fun theEndOfAPollNamesThePoll() {
        val content = pollEndContent("\$poll", "The poll has ended.")
        assertEquals(setOf("org.matrix.msc1767.text", "org.matrix.msc3381.poll.end", "m.relates_to"), content.keys().asSequence().toSet())
        assertEquals("The poll has ended.", content.getString("org.matrix.msc1767.text"))
        assertEquals(0, content.getJSONObject("org.matrix.msc3381.poll.end").length())
        assertEquals("m.reference", content.getJSONObject("m.relates_to").getString("rel_type"))
        assertEquals("\$poll", content.getJSONObject("m.relates_to").getString("event_id"))
    }
}
