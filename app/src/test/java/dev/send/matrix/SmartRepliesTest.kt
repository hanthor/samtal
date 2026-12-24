package dev.send.matrix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartRepliesTest {
    private val now = 1_800_000_000_000

    private fun message(text: String, own: Boolean = false) =
        MatrixMessage(id = "1", sender = "@maya:example.org", text = text, own = own, timestampMillis = now - 60_000, reactions = emptyList())

    private fun first(text: String) = smartReplies(message(text), now).firstOrNull()

    @Test
    fun commonMessagesGetFittingAnswers() {
        assertEquals("You're welcome!", first("Thanks for today!"))
        assertEquals("No worries", first("I’m sorry, forgot to call"))
        assertEquals("Good, you?", first("Hey! How are you?"))
        assertEquals("Sounds good!", first("Do you want to grab lunch?"))
        assertEquals("Yes", first("Is the shop open?"))
        assertEquals("Hey!", first("hi Sam!"))
        assertEquals("Let me check", first("What time does it start?"))
    }

    @Test
    fun theMoreTellingPartWins() {
        assertEquals("I'm so sorry", first("Bad news, can you call me?"))
        assertEquals("Thank you! 🎉", first("Happy birthday! See you later"))
    }

    @Test
    fun noAnswerIsBetterThanAWrongOne() {
        for (text in listOf("", "The meeting moved to room 4", "Kommst du morgen?", "Shire is lovely", "x".repeat(200) + " thanks")) assertEquals(text, null, first(text))
    }

    @Test
    fun onlyFreshTextFromSomeoneElseIsAnswered() {
        val thanks = message("Thanks!")
        assertTrue(smartReplies(thanks, now).size <= 3)
        val unanswered = listOf(
            null, thanks.copy(own = true), thanks.copy(deleted = true), thanks.copy(timestampMillis = now - 25 * 3_600_000L),
            thanks.copy(location = SharedLocation(1.0, 2.0)), thanks.copy(live = LiveLocationMessage(now, stopped = false)),
        )
        for (case in unanswered) assertEquals(emptyList<String>(), smartReplies(case, now))
    }

    @Test
    fun inALargeRoomOnlyWhatIsMeantForThisAccountIsAnswered() {
        val question = message("Can you send me the link?")
        assertTrue(!isLargeRoom(0) && !isLargeRoom(10) && isLargeRoom(11))
        assertEquals(emptyList<String>(), smartReplies(question, now, largeRoom = true))
        val answered = smartReplies(question, now)
        assertTrue(answered.isNotEmpty())
        assertEquals(answered, smartReplies(question.copy(mentionsMe = true), now, largeRoom = true))
        val quote = ReplyQuote("\$q", "Me", own = true, text = "It's online")
        assertEquals(answered, smartReplies(question.copy(replyTo = quote), now, largeRoom = true))
        assertEquals(emptyList<String>(), smartReplies(question.copy(replyTo = quote.copy(own = false)), now, largeRoom = true))
    }

    @Test
    fun knowsWhetherAMessageIsAddressedToSomeone() {
        val me = "@ada:example.org"
        assertTrue(mentionsPerson("""<a href="https://matrix.to/#/@ada:example.org">Ada</a>: can you?""", "Ada: can you?", me))
        assertTrue(mentionsPerson("""<a href='https://matrix.to/#/%40ada%3Aexample.org'>Ada</a>""", "Ada", me))
        assertTrue(mentionsPerson(null, "ask @ada:example.org.", me))
        assertTrue(!mentionsPerson("""<a href="https://matrix.to/#/@ada:example.organic">Ada</a>""", "@ada:example.organic", me))
        assertTrue(!mentionsPerson(null, "Ada, can you?", me))
    }
}
