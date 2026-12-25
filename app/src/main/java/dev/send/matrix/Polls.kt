package dev.send.matrix

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.matrix.rustcomponents.sdk.MsgLikeKind
import org.matrix.rustcomponents.sdk.PollKind
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.Timeline

data class PollOption(val id: String, val text: String)

/** A poll in the timeline (`m.poll.start`, MSC3381) with everybody's current vote. */
data class Poll(
    val question: String,
    val options: List<PollOption>,
    /** Who chose each option: option ID to Matrix IDs. */
    val votes: Map<String, List<String>> = emptyMap(),
    val maxSelections: Int = 1,
    /** Whoever made the poll lets everyone see the votes as they come in; otherwise the totals wait for the end. */
    val disclosed: Boolean = true,
    val ended: Boolean = false,
) {
    val several: Boolean get() = maxSelections > 1
    val resultsShown: Boolean get() = disclosed || ended
    val voters: Set<String> get() = options.flatMapTo(LinkedHashSet()) { votes[it.id].orEmpty() }

    fun count(option: PollOption): Int = votes[option.id].orEmpty().size

    /** The part of the people who voted that chose [option], 0..1. With several answers these add up to more than 1. */
    fun share(option: PollOption): Float = voters.size.let { if (it == 0) 0f else count(option).toFloat() / it }

    /** Once ended: the option, or options, with the most votes. */
    fun won(option: PollOption): Boolean = ended && count(option) > 0 && count(option) == options.maxOf(::count)

    fun chosenBy(userId: String?): Set<String> =
        if (userId == null) emptySet() else options.filter { userId in votes[it.id].orEmpty() }.mapTo(LinkedHashSet()) { it.id }

    /** [userId]'s whole vote after tapping [optionId], or null when the tap changes nothing. */
    fun voteAfterTap(optionId: String, userId: String?): List<String>? {
        val chosen = chosenBy(userId)
        val next = when {
            ended || options.none { it.id == optionId } -> return null
            !several -> if (optionId in chosen) return null else setOf(optionId)
            optionId in chosen -> chosen - optionId
            chosen.size >= maxSelections -> return null
            else -> chosen + optionId
        }
        return options.map { it.id }.filter { it in next }
    }
}

/** A poll being written. */
data class PollDraft(val question: String, val answers: List<String>, val several: Boolean, val disclosed: Boolean)

/** MSC3381 allows no more. */
internal const val MAX_POLL_ANSWERS = 20

/** What can be sent of the form, or null while a question or a second, different answer is missing. */
internal fun pollDraft(question: String, answers: List<String>, several: Boolean, disclosed: Boolean): PollDraft? {
    val given = answers.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(MAX_POLL_ANSWERS)
    return if (question.isBlank() || given.size < 2) null else PollDraft(question.trim(), given, several, disclosed)
}

/** A poll in the conversation list, notifications and quotes. */
internal fun pollSummary(question: String): String = str(R.string.poll_2, question)

internal fun MsgLikeKind.Poll.toPoll(): Poll = Poll(
    question = question,
    options = answers.map { PollOption(it.id, it.text) },
    votes = votes,
    maxSelections = maxSelections.coerceIn(1uL, Int.MAX_VALUE.toULong()).toInt(),
    disclosed = kind == PollKind.DISCLOSED,
    ended = endTime != null,
)

internal suspend fun Timeline.startPoll(room: Room, draft: PollDraft) = withContext(Dispatchers.IO) {
    createPoll(
        draft.question,
        draft.answers,
        (if (draft.several) draft.answers.size else 1).toUByte(),
        if (draft.disclosed) PollKind.DISCLOSED else PollKind.UNDISCLOSED,
    )
}

/** Replaces this account's vote; an empty list takes it back. */
internal suspend fun Timeline.vote(room: Room, pollId: String, optionIds: List<String>) = withContext(Dispatchers.IO) {
    sendPollResponse(pollId, optionIds)
}

/**
 * Sent past the timeline, so that the poll ends at the homeserver's time. `endPoll` ends it at this phone's at once and
 * keeps that; where the phone's clock is behind, the latest votes would then count as too late, on this phone alone.
 */
internal suspend fun Room.finishPoll(pollId: String) = withContext(Dispatchers.IO) {
    sendRaw(POLL_END_EVENT_TYPE, pollEndContent(pollId, str(R.string.the_poll_has_ended)).toString())
    Unit
}

private const val POLL_END_EVENT_TYPE = "org.matrix.msc3381.poll.end"

/** [text] is for apps that don't know polls. */
internal fun pollEndContent(pollId: String, text: String): JSONObject = JSONObject()
    .put("org.matrix.msc1767.text", text)
    .put(POLL_END_EVENT_TYPE, JSONObject())
    .put("m.relates_to", JSONObject().put("rel_type", "m.reference").put("event_id", pollId))

/** What a conversation does with polls. */
internal class PollActions(
    /** Sends a new poll; throws when it couldn't be. Null where none can be made, as in a thread. */
    val create: (suspend (PollDraft) -> Unit)?,
    val vote: (pollId: String, optionIds: List<String>) -> Unit,
    val end: (pollId: String) -> Unit,
)

/** A tap inside a poll's bubble. */
internal sealed interface PollTap {
    data class Vote(val optionIds: List<String>) : PollTap
    data object ShowVotes : PollTap
    data object End : PollTap
}

internal fun peopleVoted(count: Int): String = when (count) {
    0 -> str(R.string.no_votes_yet)
    else -> plural(R.plurals.people_voted, count)
}

/** The question, its answers to choose from, and how the vote stands as far as the poll shows that. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PollBubble(
    poll: Poll,
    ownUserId: String?,
    isFromMe: Boolean,
    shape: Shape,
    /** Null while the poll can't be answered, such as before it is sent. */
    onPoll: ((PollTap) -> Unit)?,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val content = if (isFromMe) colors.onPrimaryContainer else colors.onSurface
    val chosen = poll.chosenBy(ownUserId)
    val voters = poll.voters.size
    Surface(
        shape = shape,
        color = if (isFromMe) colors.primaryContainer else colors.surfaceContainer,
        contentColor = content,
        modifier = modifier.widthIn(max = 300.dp).clip(shape)
            .combinedClickable(onClickLabel = str(R.string.show_time), onClick = onTap, onLongClickLabel = str(R.string.select_message), onLongClick = onLongPress),
    ) {
        Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
            Text(poll.question, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp))
            Text(
                when {
                    poll.ended -> str(R.string.poll_ended)
                    !poll.several -> str(R.string.poll_choose_one)
                    poll.maxSelections >= poll.options.size -> str(R.string.poll_choose_one_or_more)
                    else -> str(R.string.poll_choose_up_to, poll.maxSelections)
                },
                style = MaterialTheme.typography.bodySmall,
                color = content.copy(alpha = 0.75f),
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 4.dp),
            )
            poll.options.forEach { option ->
                val vote = if (onPoll == null || ownUserId == null) null else poll.voteAfterTap(option.id, ownUserId)
                PollOptionRow(
                    poll, option, mine = option.id in chosen,
                    onVote = if (vote == null || onPoll == null) null else ({ onPoll(PollTap.Vote(vote)) }),
                    onLongPress = onLongPress,
                )
            }
            val summary = peopleVoted(voters)
            // Who chose what is only told where whoever made the poll said votes are open.
            if (poll.disclosed && voters > 0 && onPoll != null) {
                TextButton(onClick = { onPoll(PollTap.ShowVotes) }, modifier = Modifier.padding(horizontal = 4.dp).heightIn(min = 48.dp)) { Text(summary) }
            } else {
                Text(
                    if (poll.resultsShown) summary else str(R.string.results_show_when_the_poll_ends, summary),
                    style = MaterialTheme.typography.bodySmall,
                    color = content.copy(alpha = 0.75f),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            if (isFromMe && !poll.ended && onPoll != null) {
                TextButton(onClick = { onPoll(PollTap.End) }, modifier = Modifier.padding(horizontal = 4.dp).heightIn(min = 48.dp)) { Text(str(R.string.end_poll)) }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PollOptionRow(poll: Poll, option: PollOption, mine: Boolean, onVote: (() -> Unit)?, onLongPress: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val won = poll.won(option)
    // One TalkBack stop per answer: its text, whether it is yours, and its result.
    val state = Modifier.semantics(mergeDescendants = true) {
        if (poll.several) toggleableState = ToggleableState(mine) else selected = mine
    }
    val tap = if (onVote == null) Modifier else Modifier.combinedClickable(
        role = if (poll.several) Role.Checkbox else Role.RadioButton,
        onClickLabel = if (mine) str(R.string.take_back_vote) else str(R.string.vote),
        onClick = onVote,
        onLongClickLabel = str(R.string.select_message),
        onLongClick = onLongPress,
    )
    Row(
        Modifier.fillMaxWidth().then(state).then(tap).heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val icon = when {
            poll.several -> if (mine) Icons.Filled.CheckBox else Icons.Outlined.CheckBoxOutlineBlank
            else -> if (mine) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked
        }
        // An ended poll has nothing left to choose; only the own answer keeps its mark.
        if (!poll.ended || mine) Icon(icon, contentDescription = null, tint = colors.primary, modifier = Modifier.size(24.dp)) else Box(Modifier.size(24.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(option.text, style = MaterialTheme.typography.bodyLarge, fontWeight = if (won) FontWeight.Bold else null, modifier = Modifier.weight(1f))
                if (won) Icon(Icons.Filled.EmojiEvents, contentDescription = str(R.string.most_votes), modifier = Modifier.size(18.dp))
                if (poll.resultsShown) {
                    val percent = (poll.share(option) * 100).roundToInt()
                    val count = poll.count(option)
                    Text(
                        "$percent%",
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.semantics { contentDescription = "${plural(R.plurals.votes, count)}, $percent%" },
                    )
                }
            }
            if (poll.resultsShown) {
                val share by animateFloatAsState(poll.share(option), SendMotion.spatialDefault(), label = "poll share")
                Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(6.dp).background(colors.onSurface.copy(alpha = 0.12f), CircleShape)) {
                    if (share > 0f) Box(Modifier.fillMaxWidth(share.coerceIn(0f, 1f)).height(6.dp).background(colors.primary, CircleShape))
                }
            }
        }
    }
}

/** What [tap] on the poll in [message] opens: who voted for what, or the question whether to end it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PollDialogs(message: MatrixMessage, tap: PollTap, ownUserId: String?, nameOf: (userId: String) -> String, onEnd: () -> Unit, onDismiss: () -> Unit) {
    val poll = message.poll ?: return
    when (tap) {
        PollTap.End -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(str(R.string.end_poll_2)) },
            text = { Text(str(R.string.nobody_can_vote_after_that_and_everyone)) },
            confirmButton = { TextButton(onClick = onEnd) { Text(str(R.string.end_poll)) } },
            dismissButton = { TextButton(onClick = onDismiss) { Text(str(R.string.cancel)) } },
        )
        PollTap.ShowVotes -> ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
            PollVotes(poll, ownUserId, nameOf)
        }
        is PollTap.Vote -> Unit
    }
}

@Composable
internal fun PollVotes(poll: Poll, ownUserId: String?, nameOf: (userId: String) -> String) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp)) {
        Text(poll.question, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp).semantics { heading() })
        poll.options.filter { poll.count(it) > 0 }.forEach { option ->
            Text(
                "${option.text} · ${poll.count(option)}",
                style = MaterialTheme.typography.titleSmall,
                color = colors.primary,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
            )
            poll.votes[option.id].orEmpty().forEach { userId ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(name = nameOf(userId), size = 40.dp)
                    Text(if (userId == ownUserId) str(R.string.you) else nameOf(userId), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 16.dp))
                }
            }
        }
    }
}

internal const val POLL_SEND_TAG = "send-poll"

/** Writes a poll. It stays open, with what was written, until the poll is on its way. */
@Composable
internal fun CreatePollScreen(create: suspend (PollDraft) -> Unit, onClose: () -> Unit) {
    var question by rememberSaveable { mutableStateOf("") }
    var answers by rememberSaveable { mutableStateOf(listOf("", "")) }
    var several by rememberSaveable { mutableStateOf(false) }
    var disclosed by rememberSaveable { mutableStateOf(true) }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var discarding by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val written = question.isNotBlank() || answers.any { it.isNotBlank() }
    fun leave() = if (written) discarding = true else onClose()
    val leaving = rememberPredictiveBack(onBack = ::leave)
    val draft = pollDraft(question, answers, several, disclosed)
    Scaffold(
        modifier = Modifier.predictiveBack(leaving),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = { ListScreenTopBar(str(R.string.new_poll), ::leave) },
    ) { padding ->
        ContentSheet(padding) {
            Column(
                Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 24.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val typing = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next)
                OutlinedTextField(question, { question = it }, Modifier.fillMaxWidth(), label = { Text(str(R.string.question)) }, keyboardOptions = typing)
                answers.forEachIndexed { index, answer ->
                    OutlinedTextField(
                        answer,
                        { text -> answers = answers.toMutableList().also { it[index] = text } },
                        Modifier.fillMaxWidth(),
                        label = { Text(str(R.string.answer_2, index + 1)) },
                        keyboardOptions = typing,
                        singleLine = true,
                        trailingIcon = if (answers.size <= 2) null else ({
                            IconButton(onClick = { answers = answers.filterIndexed { at, _ -> at != index } }) {
                                Icon(Icons.Outlined.Close, contentDescription = str(R.string.remove_answer, index + 1))
                            }
                        }),
                    )
                }
                if (answers.size < MAX_POLL_ANSWERS) TextButton(onClick = { answers = answers + "" }) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.padding(end = 8.dp).size(18.dp))
                    Text(str(R.string.add_answer))
                }
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column {
                        SettingsSwitchRow(str(R.string.allow_several_answers), several, { several = it })
                        SettingsSwitchRow(
                            str(R.string.show_votes_as_they_come_in), disclosed, { disclosed = it },
                            summary = if (disclosed) str(R.string.everyone_here_sees_who_voted_for_what) else str(R.string.the_totals_show_when_you_end_the),
                        )
                    }
                }
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                Button(
                    onClick = {
                        val ready = draft ?: return@Button
                        sending = true
                        error = ""
                        scope.launch {
                            try {
                                create(ready)
                                onClose()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                error = failure.message ?: str(R.string.the_poll_could_not_be_sent)
                            } finally {
                                sending = false
                            }
                        }
                    },
                    enabled = draft != null && !sending,
                    modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp).testTag(POLL_SEND_TAG),
                ) { Text(str(R.string.send_poll)) }
            }
        }
    }
    if (discarding) AlertDialog(
        onDismissRequest = { discarding = false },
        title = { Text(str(R.string.discard_poll)) },
        text = { Text(str(R.string.what_you_wrote_wont_be_kept)) },
        confirmButton = { TextButton(onClick = { discarding = false; onClose() }) { Text(str(R.string.discard)) } },
        dismissButton = { TextButton(onClick = { discarding = false }) { Text(str(R.string.keep_writing)) } },
    )
}
