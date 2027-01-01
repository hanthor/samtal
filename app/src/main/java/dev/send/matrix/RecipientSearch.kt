package dev.send.matrix

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Where something can go, for what was typed: conversations there are, then people one has none with yet. */
internal data class FoundRecipients(
    val rooms: List<MatrixRoom>,
    /** From the phone's contacts and the rooms shared with them. */
    val people: List<KnownPerson> = emptyList(),
    /** From the homeserver's directory. */
    val directory: List<KnownPerson> = emptyList(),
    /** The Matrix ID that was typed in full, where nothing else has it. */
    val typedId: KnownPerson? = null,
) {
    val isEmpty: Boolean get() = rooms.isEmpty() && people.isEmpty() && directory.isEmpty() && typedId == null
}

/**
 * What a recipient search needs of [rooms], [known] and [hidden] whatever was typed: who already has a
 * conversation (or is hidden), and the known people by ID. Built once and kept across keystrokes, this
 * is two hash structures of every conversation and person that were otherwise rebuilt per keystroke.
 * It is never mutated by a search, so one index serves every query until its inputs change.
 */
internal class RecipientIndex(rooms: List<MatrixRoom>, known: List<KnownPerson>, hidden: Set<String>) {
    val withConversation: Set<String> = rooms.mapNotNullTo(HashSet(hidden)) { it.dmUserId }
    val knownById: Map<String, KnownPerson> = known.associateBy { it.userId }
}

/**
 * One search over conversations and people. [rooms] keep their order; with nothing typed they are all there is.
 * Someone with a conversation in [rooms] is found as that conversation, also by the name that the phone's [contacts] or
 * the [directory] have for them. Nobody in [hidden] is offered, nor anyone behind a bridge, whom Matrix can't start a chat with.
 * [index], where the caller keeps one across keystrokes, must be [RecipientIndex] of these same
 * [rooms], [known] and [hidden]. Without [withPeople] only the conversations are found, and none of
 * the people structures are built at all.
 */
internal fun findRecipients(
    typed: String,
    rooms: List<MatrixRoom>,
    known: List<KnownPerson> = emptyList(),
    contacts: Collection<PhoneContact> = emptyList(),
    directory: List<KnownPerson> = emptyList(),
    hidden: Set<String> = emptySet(),
    index: RecipientIndex? = null,
    withPeople: Boolean = true,
): FoundRecipients {
    val text = typed.trim()
    if (text.isEmpty()) return FoundRecipients(rooms)
    val contactNames = contacts.filter { matchesContact(it, text) }.associate { it.userId to it.name }
    val named = directory.mapTo(HashSet(contactNames.keys)) { it.userId }
    val matching = rooms.filter { room ->
        room.name.contains(text, ignoreCase = true) || room.dmUserId?.let { it.contains(text, ignoreCase = true) || it in named } == true
    }
    if (!withPeople) return FoundRecipients(matching)
    val index = index ?: RecipientIndex(rooms, known, hidden)
    // Only who this query has offered, a handful: the index's set is read, never copied or added to.
    val offeredIds = HashSet<String>()
    fun offered(person: KnownPerson) = !person.bridged && person.userId !in index.withConversation && offeredIds.add(person.userId)
    val people = contactNames.map { (userId, name) -> index.knownById[userId]?.copy(name = name) ?: KnownPerson(userId, name) }.filter(::offered) +
        known.filter { it.matches(text) && offered(it) }
    val more = directory.filter(::offered)
    val typedId = if (isMatrixUserId(text)) KnownPerson(text, localPart(text)).takeIf(::offered) else null
    return FoundRecipients(matching, people, more, typedId)
}

/** What the homeservers' directories have for a text; [searching] until they answered. */
internal class DirectorySearch(val found: List<KnownPerson>, val searching: Boolean)

/** A pause in typing before the homeserver's directory is asked. */
private const val DIRECTORY_PAUSE_MS = 400L

/** Asks the directories of [people] for [typed], once typing pauses. */
@Composable
internal fun rememberDirectorySearch(people: PeopleSource?, typed: String): DirectorySearch {
    val asks = people != null && typed.removePrefix("@").length >= 2
    /** The answer, with the text it is for. */
    var answer by remember { mutableStateOf<Pair<String, List<KnownPerson>>>("" to emptyList()) }
    LaunchedEffect(typed, people) {
        if (people == null || !asks) return@LaunchedEffect
        delay(DIRECTORY_PAUSE_MS)
        answer = typed to people.search(typed)
    }
    val answered = answer.first == typed
    return DirectorySearch(if (answered) answer.second else emptyList(), searching = asks && !answered)
}

/** The search under a picker's title: a pill that narrows the list below it. */
@Composable
internal fun ListSearchField(value: String, onValue: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface, modifier = modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
        TextField(
            value = value,
            onValueChange = onValue,
            placeholder = { Text(placeholder) },
            trailingIcon = if (value.isEmpty()) null else ({ IconButton(onClick = { onValue("") }) { Icon(Icons.Filled.Close, contentDescription = str(R.string.clear)) } }),
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
        )
    }
}
