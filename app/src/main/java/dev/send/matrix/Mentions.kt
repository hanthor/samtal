package dev.send.matrix

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** An "@…" being typed: where its @ is in the text, and what follows it so far. */
internal data class MentionQuery(val start: Int, val typed: String)

/**
 * The mention being typed at [cursor]: an @ at the start of a word with no space after it yet. Asked on every
 * keystroke, so it looks backwards from the cursor: the first space or @ met decides, and a long draft before
 * either is neither scanned nor copied.
 */
internal fun mentionQuery(text: String, cursor: Int): MentionQuery? {
    if (cursor !in 0..text.length) return null
    var at = cursor - 1
    while (at >= 0 && text[at] != '@') {
        if (text[at].isWhitespace()) return null
        at -= 1
    }
    if (at < 0) return null
    if (at > 0 && !text[at - 1].isWhitespace()) return null
    return MentionQuery(at, text.substring(at + 1, cursor))
}

/** Who [typed] may mean: a word of their name, or their Matrix ID, starts with it. */
internal fun mentionMatches(people: List<RoomPerson>, typed: String): List<RoomPerson> {
    // A handful is shown, so the search stops there instead of splitting every name in a large room per keystroke.
    val matches = ArrayList<RoomPerson>(MAX_MENTION_CHOICES)
    for (person in people) {
        if (person.isMe || person.invited) continue
        if (wordStartsWith(person.name, typed) || userIdStartsWith(person.userId, typed)) {
            matches += person
            if (matches.size == MAX_MENTION_CHOICES) break
        }
    }
    return matches
}

/**
 * Whether [userId] without its @ starts with [typed], as `userId.drop(1).startsWith(typed, ignoreCase = true)`
 * without the copy: that copied every member's ID, per keystroke, until four matches were found.
 */
internal fun userIdStartsWith(userId: String, typed: String): Boolean =
    typed.isEmpty() || userId.length > typed.length && userId.regionMatches(1, typed, 0, typed.length, ignoreCase = true)

/**
 * Whether a word of [name] starts with [typed], as `name.split(' ').any { it.startsWith(typed, ignoreCase = true) }`
 * without the pieces. A word ends at its space, so a [typed] with a space in it — which the composer never
 * hands over, but this must not quietly differ on — matches no word, rather than matching across two.
 */
internal fun wordStartsWith(name: String, typed: String): Boolean {
    var word = 0
    while (word <= name.length) {
        val space = name.indexOf(' ', word)
        val end = if (space < 0) name.length else space
        if (typed.length <= end - word && name.startsWith(typed, word, ignoreCase = true)) return true
        if (space < 0) return false
        word = space + 1
    }
    return false
}

/** A person's name as a mention in the text, which is sent: never the one from the phone's contacts. */
internal fun mentionLabel(person: RoomPerson): String = "@" + person.sentName.removePrefix("@")

/** Those of the people [picked] while writing whose mention is still in [text]. */
internal fun mentionsIn(text: String, picked: List<RoomPerson>): List<RoomPerson> =
    picked.distinctBy { it.userId }.filter { mentionLabel(it) in text }

/** [text] as Matrix HTML, with each mention a link to its person as other clients expect. */
internal fun mentionHtml(text: String, mentions: List<RoomPerson>): String {
    // The longest name first: "@Sam Lee" isn't "@Sam" followed by "Lee".
    val byLength = mentions.sortedByDescending { it.sentName.length }
    return buildString {
        var index = 0
        while (index < text.length) {
            val person = if (text[index] == '@') byLength.firstOrNull { text.startsWith(mentionLabel(it), index) } else null
            if (person != null) {
                append("<a href=\"https://matrix.to/#/").append(escapeHtml(person.userId)).append("\">")
                append(escapeHtml(mentionLabel(person))).append("</a>")
                index += mentionLabel(person).length
            } else {
                append(if (text[index] == '\n') "<br>" else escapeHtml(text[index].toString()))
                index += 1
            }
        }
    }
}

private val MENTION_LINK = Regex("""<a\s+href=["']https://matrix\.to/#/(?:@|%40)[^"']*["'][^>]*>([^<]*)</a>""", RegexOption.IGNORE_CASE)

/** The names a received message mentions, as they are written in it. */
internal fun mentionedNames(html: String?): List<String> =
    // Most messages mention nobody: no matrix.to link, no regex scan of the whole HTML, per message converted.
    if (html == null || !html.contains("matrix.to", ignoreCase = true)) emptyList()
    else MENTION_LINK.findAll(html).map { unescapeHtml(it.groupValues[1]).trim() }.filter { it.isNotEmpty() }.distinct().toList()

private val MENTION_TARGET = Regex("""href=["']https://matrix\.to/#/((?:@|%40)[^"'?/]*)""", RegexOption.IGNORE_CASE)

/** Whether a received message is addressed to [userId], by a mention or with the whole Matrix ID in its [text]. */
internal fun mentionsPerson(html: String?, text: String, userId: String): Boolean {
    if (html != null && html.contains("matrix.to", ignoreCase = true) &&
        MENTION_TARGET.findAll(html).any { it.groupValues[1].replace("%40", "@").replace("%3A", ":", ignoreCase = true) == userId }
    ) return true
    // The whole ID in the text, not the start of a longer one: what follows it may be dots and dashes, but
    // no word character among them. Written out rather than as a regex, which was compiled afresh (the ID
    // escaped into it) for every text message converted.
    var at = text.indexOf(userId)
    while (at >= 0) {
        var after = at + userId.length
        var longer = false
        while (after < text.length) {
            val char = text[after]
            if (char.isLetterOrDigit() && char.code < 128 || char == '_') { longer = true; break }
            if (char != '.' && char != '-') break
            after++
        }
        if (!longer) return true
        at = text.indexOf(userId, at + 1)
    }
    return false
}

private fun escapeHtml(text: String): String =
    text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

private fun unescapeHtml(text: String): String =
    text.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")

private const val MAX_MENTION_CHOICES = 4
internal const val MENTION_CHOICES_TAG = "mentionChoices"

/** The people an "@…" may mean, over the composer; empty closes it. */
@Composable
internal fun MentionChoices(people: List<RoomPerson>, onPick: (RoomPerson) -> Unit) {
    // What was offered last stays while the card closes.
    var shown by remember { mutableStateOf(people) }
    if (people.isNotEmpty()) shown = people
    AnimatedVisibility(
        visible = people.isNotEmpty(),
        enter = fadeIn(SendMotion.effectsDefault()) + expandVertically(SendMotion.sizeChange(), expandFrom = Alignment.Bottom),
        exit = fadeOut(SendMotion.effectsFast()) + shrinkVertically(SendMotion.sizeChange(), shrinkTowards = Alignment.Bottom),
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag(MENTION_CHOICES_TAG),
        ) {
            Column(Modifier.padding(vertical = 8.dp)) {
                shown.forEach { person ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button, onClickLabel = str(R.string.mention)) { onPick(person) }.padding(horizontal = 16.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(name = person.name, size = 36.dp, url = person.avatarUrl)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(person.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (person.displayName != null) Text(
                                person.userId,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
