package dev.send.matrix

import org.matrix.rustcomponents.sdk.FormattedBody
import org.matrix.rustcomponents.sdk.MessageFormat
import org.matrix.rustcomponents.sdk.MessageType

/** A message as it is meant to be read: the text without its markup, how parts of it look, and where links lead. */
internal data class FormattedText(val text: String, val spans: List<TextSpan> = emptyList(), val links: List<TextLink> = emptyList())

/** The text of a message and, when it has one, the formatted version. */
internal fun MessageType.written(): Pair<String, String?>? = when (this) {
    is MessageType.Text -> content.body to content.formatted.html()
    is MessageType.Notice -> content.body to content.formatted.html()
    is MessageType.Emote -> content.body to content.formatted.html()
    is MessageType.Image -> content.caption?.let { it to content.formattedCaption.html() }
    is MessageType.Video -> content.caption?.let { it to content.formattedCaption.html() }
    is MessageType.Audio -> content.caption?.let { it to content.formattedCaption.html() }
    is MessageType.File -> content.caption?.let { it to content.formattedCaption.html() }
    else -> null
}

/** What a written message says, in one line; null for photos, files and so on. */
internal fun MessageType.preview(own: Boolean): FormattedText? = when (this) {
    is MessageType.Text, is MessageType.Notice, is MessageType.Emote -> written()?.let { (body, html) -> formattedPreview(body, html, own) }
    else -> null
}

private fun FormattedBody?.html(): String? = this?.takeIf { it.format is MessageFormat.Html }?.body

/**
 * How to show a message in a bubble; null when its [body] is to be shown as it is. Without a formatted version,
 * Markdown in what others sent (many bots do) is read as such. In own messages it is left alone: others may well see
 * it as it was typed.
 */
internal fun formattedMessage(body: String, html: String?, own: Boolean): FormattedText? {
    if ((html ?: body).length > MAX_FORMATTED) return null
    val source = html ?: (if (own) null else markdownToHtml(body)) ?: return null
    val read = HtmlReader(source, singleLine = false)
    val result = read.read()
    // What is hidden in the formatted version is marked in the plain one.
    if (read.hasSpoiler || result.text.isBlank()) return null
    if (result.spans.isEmpty() && result.links.isEmpty() && result.text.onOneLine() == body.onOneLine()) return null
    return result
}

/** Most of a preview anyone is shown: a few lines in the list, a notification or a quote. */
internal const val PREVIEW_TEXT_CHARS = 1_024

/** Most a preview parses. Beyond a few lines the rest is parsed only to be ellipsised away. */
private const val PREVIEW_PARSE_CHARS = 2_048

/**
 * The same message in one line, for the conversation list, notifications and quotes. Only the
 * first [PREVIEW_PARSE_CHARS] are read and only [PREVIEW_TEXT_CHARS] kept: a reply quoting a
 * 60,000-character message parsed the whole of it, every publish, for three lines of quote, and
 * the whole text was then kept in the list row and the quote alike. Nothing shown changes — the
 * cap is well past what those few lines hold — and a formatting span left unclosed by the cut is
 * left as typed, as one past [MAX_FORMATTED] already was.
 */
internal fun formattedPreview(body: String, html: String?, own: Boolean): FormattedText {
    val keptBody = body.take(PREVIEW_TEXT_CHARS)
    val source = html?.take(PREVIEW_PARSE_CHARS)
        ?: (if (own) null else markdownToHtml(body.take(PREVIEW_PARSE_CHARS)))
        ?: return FormattedText(keptBody)
    val read = HtmlReader(source, singleLine = true).read().takeIf { it.text.isNotBlank() } ?: return FormattedText(keptBody)
    if (read.text.length <= PREVIEW_TEXT_CHARS) return read
    return FormattedText(
        read.text.take(PREVIEW_TEXT_CHARS),
        read.spans.mapNotNull { span ->
            if (span.start >= PREVIEW_TEXT_CHARS) null else span.copy(end = minOf(span.end, PREVIEW_TEXT_CHARS))
        },
        read.links.filter { it.start < PREVIEW_TEXT_CHARS },
    )
}

private fun String.onOneLine() = trim().replace(WHITESPACE, " ")

private val WHITESPACE = Regex("\\s+")

/** Longer than what people write; not worth holding up the list for. */
private const val MAX_FORMATTED = 60_000

/**
 * The Markdown that is unlikely to be meant otherwise, as HTML; null when there is none. A single * or _ is left alone,
 * as in "5 * 3" and "some_file_name".
 */
internal fun markdownToHtml(text: String): String? {
    // Most messages have no Markdown in them at all; don't run the pattern over those.
    if (text.none { it in MARKDOWN_SIGNS }) return null
    val matches = MARKDOWN.findAll(text).toList()
    if (matches.isEmpty()) return null
    return inlineMarkdown(text, matches).replace("\n", "<br>")
}

/** The signs any of the Markdown below starts with. */
private const val MARKDOWN_SIGNS = "`[*~#"

// Bold and struck-through text may not contain its own closing pair and is bounded in length: without that, a
// line of unmatched "**a **a …" makes every opener search the rest of the line for a closing pair that never
// comes, which is quadratic in the line's length. Nobody bolds two thousand characters either; a longer span,
// or one with the pair inside it, is left as it was typed (an inner pair still formats on its own).
private val MARKDOWN = Regex(
    """```(?:[A-Za-z0-9+#-]*\n)?([\s\S]+?)```""" + // 1: a block of code
        """|`([^`\n]+)`""" + // 2: code
        """|\[([^\[\]\n]{1,2000})]\((https?://[^\s()]+(?:\([^\s()]*\)[^\s()]*)*)\)""" + // 3, 4: a link
        """|(?<![\w*])\*\*(?=\S)((?:(?!\*\*).){1,2000}?)(?<=\S)\*\*(?![\w*])""" + // 5: bold
        """|(?<![\w~])~~(?=\S)((?:(?!~~).){1,2000}?)(?<=\S)~~(?![\w~])""" + // 6: struck through
        """|(?m:^#{2,6} +(\S.*)$)""", // 7: a heading
)

private fun inlineMarkdown(text: String): String = inlineMarkdown(text, MARKDOWN.findAll(text).toList())

private fun inlineMarkdown(text: String, matches: List<MatchResult>): String = buildString {
    var index = 0
    for (match in matches) {
        append(text.substring(index, match.range.first).escapeMarkup())
        index = match.range.last + 1
        val groups = match.groups
        when {
            // A line break inside is kept from becoming a tag.
            groups[1] != null -> append("<pre>").append(groups[1]!!.value.trimEnd().escapeMarkup().replace("\n", "&#10;")).append("</pre>")
            groups[2] != null -> append("<code>").append(groups[2]!!.value.escapeMarkup()).append("</code>")
            groups[3] != null -> append("<a href=\"").append(groups[4]!!.value.escapeMarkup()).append("\">").append(inlineMarkdown(groups[3]!!.value)).append("</a>")
            groups[5] != null -> append("<b>").append(inlineMarkdown(groups[5]!!.value)).append("</b>")
            groups[6] != null -> append("<s>").append(inlineMarkdown(groups[6]!!.value)).append("</s>")
            else -> append("<b>").append(inlineMarkdown(groups[7]!!.value)).append("</b>")
        }
    }
    append(text.substring(index).escapeMarkup())
}

private fun String.escapeMarkup() = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

/**
 * Reads the HTML that Matrix messages may use. Nothing in it is loaded or run: tags say how the text looks, unknown
 * ones are left out and their text stays.
 */
private class HtmlReader(private val html: String, private val singleLine: Boolean) {
    var hasSpoiler = false
        private set

    private class Open(val tag: String, val start: Int, val look: TextLook?, val href: String?, val spoiler: Boolean)
    private class Items(var next: Int?)

    private val out = StringBuilder()
    private val spans = ArrayList<TextSpan>()
    private val links = ArrayList<TextLink>()
    private val open = ArrayList<Open>()
    private val lists = ArrayList<Items>()
    private var breaks = 0
    private var space = false
    private var afterMarker = false
    private var spoilers = 0

    fun read(): FormattedText {
        var index = 0
        while (index < html.length) {
            val char = html[index]
            index = when {
                char == '<' && html.startsWith("<!--", index) -> html.indexOf("-->", index).let { if (it < 0) html.length else it + 3 }
                char == '<' && html.getOrNull(index + 1).let { it == '/' || it?.isLetter() == true } -> tag(index)
                char == '&' -> entity(index)
                else -> { text(char); index + 1 }
            }
        }
        while (open.isNotEmpty()) close(open.removeAt(open.lastIndex))
        return FormattedText(out.toString(), spans.sortedBy { it.start }, links.sortedBy { it.start })
    }

    /** Reads the tag at [index]; returns where the text goes on. */
    private fun tag(index: Int): Int {
        // A ">" in an attribute's quotes doesn't end the tag.
        var end = index + 1
        var quote: Char? = null
        while (end < html.length && (quote != null || html[end] != '>')) {
            val char = html[end]
            if (quote != null) { if (char == quote) quote = null } else if (char == '"' || char == '\'') quote = char
            end++
        }
        val inside = html.substring(index + 1, end)
        val closing = inside.startsWith("/")
        val name = inside.removePrefix("/").takeWhile { it.isLetterOrDigit() || it == '-' }.lowercase()
        val next = minOf(end + 1, html.length)
        if (closing) {
            endTag(name)
            return next
        }
        if (name in SKIPPED) return html.indexOf("</$name", next, ignoreCase = true).let { if (it < 0) html.length else html.indexOf('>', it).let { stop -> if (stop < 0) html.length else stop + 1 } }
        startTag(name, inside)
        return next
    }

    private fun startTag(name: String, inside: String) {
        when (name) {
            "br" -> { if (!afterMarker) breaks = minOf(breaks + 1, 2); return }
            "hr" -> { block(2); return }
            "img" -> { attribute(inside, "alt")?.forEach(::text); return }
            "p", "blockquote", "pre", "table", "h1", "h2", "h3", "h4", "h5", "h6" -> block(if (lists.isEmpty()) 2 else 1)
            "div", "tr" -> block(1)
            "td", "th" -> space = out.isNotEmpty()
            "ul", "ol" -> {
                block(1)
                lists += Items(if (name == "ol") attribute(inside, "start")?.toIntOrNull() ?: 1 else null)
            }
            "li" -> {
                block(1)
                flush()
                val items = lists.lastOrNull()
                if (!singleLine) repeat(lists.size - 1) { out.append("  ") }
                out.append(items?.next?.let { "$it. " } ?: "• ")
                items?.next = items.next?.plus(1)
                afterMarker = true
            }
        }
        val spoiler = name == "span" && "data-mx-spoiler" in inside
        if (spoiler) {
            hasSpoiler = true
            if (spoilers == 0) str(R.string.spoiler).forEach(::text)
            spoilers++
        }
        val href = if (name == "a") attribute(inside, "href")?.trim()?.takeIf { LINK_START.containsMatchIn(it) && !MENTION_TARGET.containsMatchIn(it) } else null
        val look = when (name) {
            "b", "strong", "h1", "h2", "h3", "h4", "h5", "h6", "th" -> TextLook.Bold
            "i", "em", "blockquote" -> TextLook.Italic
            "u", "ins" -> TextLook.Underline
            "s", "del", "strike" -> TextLook.Strike
            "code", "pre", "tt" -> TextLook.Code
            else -> null
        }
        open += Open(name, out.length, look, href, spoiler)
    }

    private fun endTag(name: String) {
        val at = open.indexOfLast { it.tag == name }
        if (at < 0) return
        while (open.size > at) close(open.removeAt(open.lastIndex))
        when (name) {
            "p", "blockquote", "pre", "table", "h1", "h2", "h3", "h4", "h5", "h6" -> block(if (lists.isEmpty()) 2 else 1)
            "div", "tr", "li" -> { afterMarker = false; block(1) }
            "ul", "ol" -> { lists.removeLastOrNull(); block(if (lists.isEmpty()) 2 else 1) }
        }
    }

    private fun close(tag: Open) {
        if (tag.spoiler) spoilers--
        // The line break before a paragraph isn't part of it.
        var start = tag.start
        while (start < out.length && out[start].isWhitespace()) start++
        if (start >= out.length) return
        tag.look?.let { look -> if (spans.none { it.start == start && it.end == out.length && it.look == look }) spans += TextSpan(start, out.length, look) }
        if (tag.href != null && !singleLine) {
            val shown = out.substring(start)
            val target = hostOf(tag.href)
            val claimed = SHOWN_HOST.matchEntire(shown.trim())?.groupValues?.get(1)?.lowercase()
            links += TextLink(start, out.length, tag.href)
            // A text that looks like another address than the link's says where it really leads.
            if (claimed != null && target != null && claimed.removePrefix("www.") != target.removePrefix("www.")) out.append(" ($target)")
        }
    }

    private fun block(lines: Int) {
        if (!afterMarker) breaks = maxOf(breaks, lines)
    }

    private fun flush() {
        if (out.isEmpty()) {
            breaks = 0
            space = false
        }
        if (breaks > 0) {
            if (singleLine) out.append(' ') else repeat(breaks) { out.append('\n') }
        } else if (space) out.append(' ')
        breaks = 0
        space = false
    }

    private fun text(char: Char) {
        // "Spoiler" stands for what is inside.
        if (spoilers > 0) return
        val keep = !singleLine && open.any { it.tag == "pre" }
        if (keep && char == '\n') {
            if (out.isNotEmpty() && breaks == 0) out.append(char)
            return
        }
        if (char.isWhitespace() && (!keep || breaks > 0) && char != '\u00A0') {
            if (out.isNotEmpty() && !out.last().isWhitespace()) space = true
            return
        }
        if (char == '\u0000') return
        flush()
        afterMarker = false
        out.append(char)
    }

    private fun entity(index: Int): Int {
        val end = html.indexOf(';', index)
        val decoded = if (end < 0 || end - index > 10) null else decodeEntity(html.substring(index + 1, end))
        if (decoded == null) {
            text('&')
            return index + 1
        }
        decoded.forEach(::text)
        return end + 1
    }

    private fun attribute(inside: String, name: String): String? =
        ATTRIBUTE.findAll(inside).firstOrNull { it.groupValues[1].equals(name, ignoreCase = true) }
            ?.let { match -> (match.groups[2] ?: match.groups[3] ?: match.groups[4])?.value }
            ?.replace(ENTITY) { decodeEntity(it.groupValues[1]) ?: it.value }

    private companion object {
        val SKIPPED = setOf("mx-reply", "script", "style", "title")
        val LINK_START = Regex("^(?:https?://|mailto:)", RegexOption.IGNORE_CASE)
        val MENTION_TARGET = Regex("^https://matrix\\.to/#/(?:@|%40)", RegexOption.IGNORE_CASE)
        val SHOWN_HOST = Regex("""(?:https?://)?((?:[A-Za-z0-9-]+\.)+[A-Za-z]{2,})(?:[:/?#]\S*)?""", RegexOption.IGNORE_CASE)
        val ATTRIBUTE = Regex("""([A-Za-z][A-Za-z0-9-]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+))""")
        val ENTITY = Regex("&(#?[A-Za-z0-9]{1,8});")
        val NAMED = mapOf(
            "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to "\u00A0", "hellip" to "…", "mdash" to "—",
            "ndash" to "–", "lsquo" to "‘", "rsquo" to "’", "ldquo" to "“", "rdquo" to "”", "bull" to "•", "middot" to "·", "copy" to "©",
            "rarr" to "→", "larr" to "←", "times" to "×",
        )

        fun decodeEntity(name: String): String? {
            if (!name.startsWith("#")) return NAMED[name]
            val code = if (name.getOrNull(1)?.lowercaseChar() == 'x') name.drop(2).toIntOrNull(16) else name.drop(1).toIntOrNull()
            return code?.takeIf { it > 0 && Character.isValidCodePoint(it) }?.let { String(Character.toChars(it)) }
        }

        fun hostOf(url: String): String? = runCatching { java.net.URI(url).host?.lowercase() }.getOrNull()
    }
}
