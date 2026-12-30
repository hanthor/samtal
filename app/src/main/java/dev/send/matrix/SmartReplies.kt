package dev.send.matrix

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** A message older than this isn't answered with a quick word any more. */
private const val REPLY_WITHIN_MS = 24 * 3_600_000L
private const val LONGEST_ANSWERED = 160
/** With more people than this, most messages aren't meant for this account. */
private const val LARGE_ROOM = 10

internal fun isLargeRoom(people: Int): Boolean = people > LARGE_ROOM

private class ReplyRule(pattern: String, vararg val replies: String) {
    val pattern = Regex(pattern)
}

/**
 * What people answer to common English messages, most telling first. Plain phrases looked up on the device: no model, no
 * service, and nothing about the message leaves the app. What matches nothing gets no suggestions.
 */
private val REPLY_RULES = listOf(
    ReplyRule("""\bhappy (birthday|anniversary)\b""", "Thank you! 🎉", "Thanks so much!", "❤️"),
    ReplyRule("""\b(merry christmas|happy (new year|holidays|easter|thanksgiving|diwali|eid|hanukkah))\b""", "You too! 🎉", "Thank you!", "Same to you!"),
    ReplyRule("""\b(passed away|bad news|in (the )?hospital|didn't get the|broke up)\b""", "I'm so sorry", "How are you doing?", "I'm here for you"),
    ReplyRule("""\b(i got (the|a new) job|i passed|we won|got engaged|got married|good news)\b""", "Congratulations! 🎉", "That's great!", "So happy for you!"),
    ReplyRule("""\b(thank you|thanks|thx|appreciate it)\b""", "You're welcome!", "No problem", "Anytime 😊"),
    ReplyRule("""\b(i'm|im|i am|so|really) sorry\b|^sorry\b|\bmy apologies\b""", "No worries", "It's okay", "No problem"),
    ReplyRule("""\b(running|be|i'm|im) (a (bit|little|few minutes) )?late\b""", "No worries", "Take your time", "See you soon"),
    ReplyRule("""\b(on my way|omw|almost there|be there (soon|in))\b""", "See you soon!", "Great", "👍"),
    ReplyRule("""\bwhere (are|r) (you|u)\b""", "On my way", "At home", "Almost there"),
    ReplyRule("""\b(when|what time)\b.*\?""", "Let me check", "I'll let you know", "Not sure yet"),
    ReplyRule("""\b(how are you|how's it going|how are things|how have you been)\b""", "Good, you?", "I'm good, thanks!", "Doing well!"),
    ReplyRule("""\b(what's up|whats up|wyd|what are you (doing|up to))\b""", "Not much, you?", "Just working", "Relaxing"),
    ReplyRule("""\b(are you (free|around|available|busy)|do you have (time|a minute)|can (you|we|i) (talk|call))\b""", "Yes", "Not right now", "Can I call you later?"),
    ReplyRule("""\b(do you want|want to|wanna|would you like|shall we|should we|how about|fancy)\b.*\?""", "Sounds good!", "Sure", "Sorry, I can't"),
    ReplyRule("""\b(can|could|would|will) you\b.*\?""", "Sure", "Yes", "Sorry, I can't"),
    ReplyRule("""^(is|are|was|were|do|does|did|have|has|am|can|could|will|would|should) .*\?""", "Yes", "No", "Not sure"),
    ReplyRule("""\b(good night|goodnight|sleep well|gn)\b""", "Good night!", "Sleep well 😴", "Night!"),
    ReplyRule("""\bgood morning\b""", "Good morning!", "Morning! ☀️"),
    ReplyRule("""\b(see you|see ya|talk (to you )?(soon|later)|bye|take care)\b""", "See you!", "Bye!", "👋"),
    ReplyRule("""\b(love you|miss you)\b""", "❤️", "Love you too", "Miss you too"),
    ReplyRule("""\b(haha+|lol|lmao)\b|😂|🤣""", "😂", "Haha", "So funny"),
    ReplyRule("""\b(made it home|got home|just arrived|arrived safely)\b""", "Great!", "Glad to hear", "👍"),
    ReplyRule("""^(hi|hey|hello|hiya)( there| \w+)?[!. ]*$""", "Hey!", "Hi, how are you?", "What's up?"),
)

/**
 * Up to three short answers to [message], or none when it isn't one to answer that way. In a [largeRoom] only what
 * mentions this account or replies to it gets any.
 */
internal fun smartReplies(message: MatrixMessage?, nowMillis: Long, largeRoom: Boolean = false): List<String> {
    if (message == null || message.own || message.deleted || message.call != null || message.decryptionFailure != null) return emptyList()
    if (largeRoom && !message.mentionsMe && message.replyTo?.own != true) return emptyList()
    if (message.attachment != null || message.location != null || message.live != null || message.poll != null || message.unshown != null) return emptyList()
    if (nowMillis - message.timestampMillis > REPLY_WITHIN_MS || message.text.length > LONGEST_ANSWERED) return emptyList()
    val text = message.text.trim().lowercase().replace('’', '\'')
    return REPLY_RULES.firstOrNull { it.pattern.containsMatchIn(text) }?.replies?.toList().orEmpty()
}

/**
 * Sends a suggested [reply] as the Send button would a typed one: held first while Undo send is on. One that can't
 * be held stays in the composer.
 */
internal fun sendSuggestedReply(
    reply: String,
    hold: ((HeldDraft) -> Unit)?,
    onDraft: (String) -> Unit,
    onSendMentioning: ((MatrixMessage?, List<RoomPerson>) -> Unit)?,
    onSend: (MatrixMessage?) -> Unit,
    onProblem: (String) -> Unit,
) {
    if (hold != null) {
        try {
            hold(HeldDraft(reply, emptyList(), null, emptyList()))
        } catch (failure: Exception) {
            onDraft(reply)
            onProblem(failure.message ?: str(R.string.message_could_not_be_sent))
        }
    } else {
        // What is sent is read from the draft.
        onDraft(reply)
        if (onSendMentioning != null) onSendMentioning(null, emptyList()) else onSend(null)
    }
}

/**
 * Messages' suggested replies over the composer. Picking one puts it there, ready to change or send; with Settings →
 * Smart replies → Send immediately, it goes to [onSendNow].
 */
@Composable
internal fun SmartReplyRow(replies: List<String>, onPick: (String) -> Unit, onSendNow: (String) -> Unit = onPick) {
    val context = LocalContext.current
    val sendsAtOnce by remember { SendSettings.get(context) }.smartReplySends.collectAsState()
    // What was offered stays in place while the row folds away.
    var shown by remember { mutableStateOf(replies) }
    LaunchedEffect(replies) { if (replies.isNotEmpty()) shown = replies }
    AnimatedVisibility(
        visible = replies.isNotEmpty(),
        enter = expandVertically(SendMotion.snappy()) + fadeIn(SendMotion.effectsDefault()),
        exit = shrinkVertically(SendMotion.snappy()) + fadeOut(SendMotion.effectsFast()),
    ) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp).padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End),
        ) {
            replies.ifEmpty { shown }.forEach { reply ->
                SuggestionChip(
                    // Not from a row that is folding away: a second tap would send twice.
                    onClick = { if (replies.isNotEmpty()) (if (sendsAtOnce) onSendNow else onPick)(reply) }, label = { Text(reply, style = MaterialTheme.typography.bodyLarge) }, shape = CircleShape)
            }
        }
    }
}
