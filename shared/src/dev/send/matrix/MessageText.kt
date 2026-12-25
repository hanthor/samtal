package dev.send.matrix

import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration

enum class TextLook { Bold, Italic, Underline, Strike, Code }

/** [look] from [start] until before [end] of a text. */
data class TextSpan(val start: Int, val end: Int, val look: TextLook)

internal fun TextLook.toSpanStyle(): SpanStyle = when (this) {
    TextLook.Bold -> SpanStyle(fontWeight = FontWeight.Bold)
    TextLook.Italic -> SpanStyle(fontStyle = FontStyle.Italic)
    TextLook.Underline -> SpanStyle(textDecoration = TextDecoration.Underline)
    TextLook.Strike -> SpanStyle(textDecoration = TextDecoration.LineThrough)
    TextLook.Code -> SpanStyle(fontFamily = FontFamily.Monospace)
}

internal fun AnnotatedString.Builder.addSpans(spans: List<TextSpan>) {
    for (span in spans) if (span.start < span.end && span.end <= length) addStyle(span.look.toSpanStyle(), span.start, span.end)
}

/** A web link found in message text: [start]/[end] index the text, [url] is normalised (scheme added). */
data class TextLink(val start: Int, val end: Int, val url: String)

/** The links to show in a message: those it was sent with, and the addresses [found] elsewhere in it. */
internal fun mergeLinks(sent: List<TextLink>, found: List<TextLink>): List<TextLink> =
    (sent + found.filter { link -> sent.none { link.start < it.end && it.start < link.end } }).sortedBy { it.start }

/** Ranges of [query] in [text], case-insensitive (in-conversation search). */
internal fun matchRanges(text: String, query: String): List<IntRange> {
    if (query.isBlank()) return emptyList()
    val ranges = ArrayList<IntRange>()
    var from = 0
    while (true) {
        val index = text.indexOf(query, from, ignoreCase = true)
        if (index < 0) break
        ranges += index until index + query.length
        from = index + query.length
    }
    return ranges
}

/** Message text with tappable links and highlighted search matches. */
internal fun messageText(text: String, links: List<TextLink>, query: String, linkColor: Color, highlight: Color, mentions: List<String> = emptyList(), spans: List<TextSpan> = emptyList()): AnnotatedString =
    buildAnnotatedString {
        append(text)
        addSpans(spans)
        val linkStyle = TextLinkStyles(style = SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))
        for (link in links) addLink(LinkAnnotation.Url(link.url, linkStyle), link.start, link.end)
        for (name in mentions) for (range in matchRanges(text, name)) {
            addStyle(SpanStyle(fontWeight = FontWeight.SemiBold), range.first, range.last + 1)
        }
        for (range in matchRanges(text, query)) {
            addStyle(SpanStyle(background = highlight), range.first, range.last + 1)
        }
    }
