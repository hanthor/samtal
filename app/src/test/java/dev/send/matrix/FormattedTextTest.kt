package dev.send.matrix

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Formatted messages, and Markdown sent without a formatted version, in bubbles and in the list's previews. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class FormattedTextTest {
    @get:Rule val compose = createComposeRule()

    private fun html(html: String, body: String = "body") = formattedMessage(body, html, own = false)!!
    private fun FormattedText.look(look: TextLook) = spans.filter { it.look == look }.map { text.substring(it.start, it.end) }
    private fun FormattedText.linked() = links.map { text.substring(it.start, it.end) to it.url }

    private val bot = "**[acme/app]** ci-bot[bot] closed [issue #12](https://example.org/acme/app/issues/12): *flaky* some_test_name"

    @Test
    fun markdownFromABotIsRead() {
        val message = formattedMessage(bot, null, own = false)!!
        assertEquals("[acme/app] ci-bot[bot] closed issue #12: *flaky* some_test_name", message.text)
        assertEquals(listOf("[acme/app]"), message.look(TextLook.Bold))
        assertEquals(listOf("issue #12" to "https://example.org/acme/app/issues/12"), message.linked())
        val preview = formattedPreview(bot, null, own = false)
        assertEquals(message.text, preview.text)
        assertEquals(listOf("[acme/app]"), preview.look(TextLook.Bold))
        assertTrue(preview.links.isEmpty())
    }

    @Test
    fun whatOnlyLooksLikeMarkdownStays() {
        for (text in listOf("5 * 3 * 2 = 30", "2**3**4", "some_file_name", "a ~~ b", "** note", "# comment", "[x] done", "see (this)", "it's `odd", "a < b && c > d")) {
            assertNull(text, formattedMessage(text, null, own = false))
            assertEquals(text, formattedPreview(text, null, own = false).text)
        }
        // Others may see what was typed here as it is.
        assertNull(formattedMessage(bot, null, own = true))
        assertEquals(bot, formattedPreview(bot, null, own = true).text)
    }

    @Test
    fun unmatchedMarkdownDoesNotStallOrFormat() {
        // Every opener here searches for a closing pair that never comes; bounded, it stays plain text.
        for (signs in listOf("**a ", "~~a ")) {
            val text = signs.repeat(5_000).trim()
            assertNull(formattedMessage(text, null, own = false))
            // Plain in the preview too, up to what a preview keeps.
            assertEquals(text.take(PREVIEW_TEXT_CHARS), formattedPreview(text, null, own = false).text)
        }
        // A span up to the bound is still read as bold; a longer one is left as typed.
        val longest = "a".repeat(2_000)
        assertEquals(listOf(longest), formattedMessage("**$longest**", null, own = false)!!.look(TextLook.Bold))
        assertNull(formattedMessage("**${longest}a**", null, own = false))
        // A pair inside a span ends the outer one; the inner pair still formats, and a single sign is fine.
        assertEquals(listOf("b"), formattedMessage("**a **b** c**", null, own = false)!!.look(TextLook.Bold))
        assertEquals(listOf("a * b"), formattedMessage("**a * b**", null, own = false)!!.look(TextLook.Bold))
        // Plain text with none of Markdown's signs, and text with signs but no Markdown, stay as they are.
        assertNull(formattedMessage("plain ".repeat(1_000).trim(), null, own = false))
        assertNull(formattedMessage("a # b [c] * d ~ e", null, own = false))
    }

    @Test
    fun markdownCodeKeepsItsSigns() {
        val message = formattedMessage("Run `a **b** <c>`:\n```sh\nif x; then\n  y\nfi\n```\n## Done\n~~old~~", null, own = false)!!
        assertEquals("Run a **b** <c>:\n\nif x; then\n  y\nfi\n\nDone\nold", message.text)
        assertEquals(listOf("a **b** <c>", "if x; then\n  y\nfi"), message.look(TextLook.Code))
        assertEquals(listOf("Done"), message.look(TextLook.Bold))
        assertEquals(listOf("old"), message.look(TextLook.Strike))
    }

    @Test
    fun htmlIsRead() {
        val message = html("<h3>Plan</h3><p>Some <strong>bold <em>both</em></strong> &amp; <del>gone</del>&#33;</p>\n<ul>\n<li>one</li>\n<li><p>two</p><ol start=\"3\"><li>deep</li></ol></li>\n</ul><p>End<br>line</p>")
        assertEquals("Plan\n\nSome bold both & gone!\n\n• one\n• two\n  3. deep\n\nEnd\nline", message.text)
        assertEquals(listOf("Plan", "bold both"), message.look(TextLook.Bold))
        assertEquals(listOf("both"), message.look(TextLook.Italic))
        assertEquals(listOf("gone"), message.look(TextLook.Strike))
        assertEquals("Plan Some bold both", formattedPreview("x", "<h3>Plan</h3><p>Some <b>bold</b>\n both</p>", own = false).text)
    }

    @Test
    fun brokenOrHostileHtmlDoesNoHarm() {
        assertEquals("a b", html("<mx-reply><blockquote>quoted</blockquote></mx-reply><script>x()</script><b>a</i> b").text)
        assertEquals("x < y", formattedPreview("", "x < y", own = false).text)
        assertEquals("fish & chips &unknown;", formattedPreview("", "fish & chips &unknown;", own = false).text)
        assertTrue(html("<b>go</b> <a href=\"javascript:alert(1)\">here</a>").links.isEmpty())
        for (cut in listOf("<", "<a", "<a href=\"", "</", "&", "&#", "&#xFFFFFFF;", "<b", "<mx-reply>", "<!--")) assertNotNull(formattedPreview("body", "ok $cut", own = false))
        assertNull(formattedMessage("b".repeat(70_000), "<b>${"b".repeat(70_000)}</b>", own = false))
    }

    @Test
    fun aLinkSaysWhereItLeads() {
        assertEquals("my-bank.example (evil.example)", html("<a href=\"https://evil.example/x\">my-bank.example</a>").text)
        assertEquals("https://www.a.example/x", html("<a href=\"https://a.example/x\">https://www.a.example/x</a>").text)
        // A mention isn't a link.
        assertTrue(html("<b>Hi</b> <a href=\"https://matrix.to/#/@sam:x.org\">Sam</a>").links.isEmpty())
        val found = listOf(TextLink(0, 5, "http://a"), TextLink(10, 15, "http://b"))
        assertEquals(listOf("http://c", "http://b"), mergeLinks(listOf(TextLink(2, 8, "http://c")), found).map { it.url })
    }

    @Test
    fun hiddenTextStaysHidden() {
        val html = "It was <span data-mx-spoiler>the <b>butler</b></span>!"
        assertNull(formattedMessage("It was [Spoiler](mxc://x)", html, own = false))
        assertEquals("It was Spoiler!", formattedPreview("It was [Spoiler](mxc://x)", html, own = false).text)
    }

    @Test
    fun aMessageWithoutFormattingKeepsItsSpaces() {
        assertNull(formattedMessage("a\n    b  c", "a<br>    b  c", own = false))
    }

    @Test
    fun aPreviewOfALongMessageIsCapped() {
        // A quote shows three lines, the list two: a 60,000-character body is neither parsed whole
        // nor kept whole for them, and its spans stay inside what is kept.
        val body = "**start** " + "word ".repeat(12_000)
        val preview = formattedPreview(body, null, own = false)
        assertEquals(PREVIEW_TEXT_CHARS, preview.text.length)
        assertTrue(preview.text.startsWith("start word"))
        assertEquals(listOf("start"), preview.look(TextLook.Bold))
        assertTrue(preview.spans.all { it.end <= preview.text.length })
        val rich = formattedPreview("body", "<b>" + "word ".repeat(12_000) + "</b>", own = false)
        assertEquals(PREVIEW_TEXT_CHARS, rich.text.length)
        assertTrue(rich.spans.all { it.end <= rich.text.length })
        // Own messages and plain ones are capped the same, and short ones are untouched.
        assertEquals(PREVIEW_TEXT_CHARS, formattedPreview(body, null, own = true).text.length)
        assertEquals("short", formattedPreview("short", null, own = false).text)
    }

    @Test
    fun theListAndTheBubbleShowIt() {
        val preview = formattedPreview(bot, null, own = false)
        val message = formattedMessage(bot, null, own = false)!!
        compose.setContent {
            SendTheme(ThemeChoice.Light) {
                Column {
                    ConversationRow(
                        MatrixRoom("!a:x", "Builds", encrypted = true, direct = false, lastMessage = preview.text, lastMessageSpans = preview.spans, lastTimestampMillis = 1_746_000_000_000L), muted = false, onClick = {},
                    )
                    MessageBubble(message.text, isFromMe = false, isFirstInGroup = true, isLastInGroup = true, onClick = {}, onLongPress = {}, spans = message.spans, sentLinks = message.links)
                    val rich = html("<p>Try <code>adb logcat</code> and <del>wait</del>:</p><ul><li><b>first</b></li><li><i>second</i></li></ul>")
                    MessageBubble(rich.text, isFromMe = true, isFirstInGroup = true, isLastInGroup = true, onClick = {}, onLongPress = {}, spans = rich.spans)
                }
            }
        }
        compose.onNodeWithText("• first", substring = true).assertIsDisplayed()
        saveScreenshot(compose, "formatted-text")
    }
}
