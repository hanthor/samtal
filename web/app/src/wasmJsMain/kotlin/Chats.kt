@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.send.matrix

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.GroupAdd
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.await
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the place of the list shows. */
private enum class ChatsPage { List, Archived, Requests, NewChat, Settings }

/** The list of chats and the pages that take its place. */
@Composable
internal fun ChatsPane(account: Account) {
    var page by remember { mutableStateOf(ChatsPage.List) }
    val toList = { page = ChatsPage.List }
    LaunchedEffect(account.wantsRequests) {
        if (account.wantsRequests) page = ChatsPage.Requests
        account.wantsRequests = false
    }
    // Not of this place's own: in a narrow window it goes away as the conversation comes.
    val open: (String) -> Unit = { account.sending.launch { account.open(it) } }
    when (page) {
        ChatsPage.List -> ChatList(account, open, onOpenMessage = { room, id -> account.sending.launch { account.open(room, id) } }, onPage = { page = it })
        ChatsPage.Archived -> ArchivedChats(account, open, onBack = toList)
        ChatsPage.Requests -> MessageRequestsScreen(
            account.requests.orEmpty(), knownUserIds = account.rooms.orEmpty().mapNotNull { it.dmUserId }.toSet(),
            actions = MessageRequestActions(
                accept = { request ->
                    account.sending.launch {
                        if (account.accept(request.roomId)) {
                            toList()
                            account.open(request.roomId)
                        }
                    }
                },
                decline = { request -> account.sending.launch { account.leave(request.roomId) } },
                block = { request, report -> request.inviterId?.let { account.sending.launch { account.block(request.roomId, it, report) } } },
            ),
            onBack = toList, error = account.error,
        )
        ChatsPage.NewChat -> NewChat(account, onDone = toList)
        ChatsPage.Settings -> Settings(account, onArchived = { page = ChatsPage.Archived }, onBack = toList)
    }
}

@Composable
private fun ChatList(account: Account, onOpen: (String) -> Unit, onOpenMessage: (room: String, message: String) -> Unit, onPage: (ChatsPage) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    /** Null while nothing is searched for. */
    var query by remember { mutableStateOf<String?>(null) }
    var askNotify by remember { mutableStateOf(Alerts.undecided() && kept(NOTIFY_LATER) == null) }
    val rooms = account.rooms
    val requests = account.requests.orEmpty()
    val words = query?.trim().orEmpty()
    // The SDK can hand out a new message before it moves its conversation up.
    val shown = remember(rooms, words) { inOrder(rooms.orEmpty().filter { if (words.isEmpty()) !it.archived else it.isCalled(words) }) }
    if (query != null) OnBack { query = null }
    val search = if (query == null) null else account.session?.let { session -> remember(session) { CoreMessageSearch(session) } }
    if (search != null) DisposableEffect(search) { onDispose { search.close() } }
    val messageQuery = words.takeIf { it.length >= MIN_MESSAGE_QUERY }.orEmpty()
    LaunchedEffect(search, messageQuery) {
        delay(200)
        search?.query(messageQuery)
    }
    val found = search?.state?.collectAsState()?.value?.takeIf { messageQuery.isNotEmpty() } ?: MessageSearchState()
    val byId = remember(rooms) { rooms.orEmpty().associateBy { it.id } }
    val messagesFound = found.hits.any { it.roomId in byId }
    Scaffold(
        containerColor = colors.surfaceContainer,
        snackbarHost = { if (account.openId == null) Hints(account) },
        floatingActionButton = {
            if (rooms != null && query == null) ExtendedFloatingActionButton(
                onClick = { onPage(ChatsPage.NewChat) }, containerColor = colors.primaryContainer, contentColor = colors.onPrimaryContainer,
                icon = { Icon(StartChatGlyph, contentDescription = null) }, text = { Text(str(R.string.start_chat)) },
            )
        },
        topBar = {
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 16.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                val searched = query
                if (searched != null) {
                    PillField(searched, { query = it }, str(R.string.search), Modifier.weight(1f), Icons.Outlined.Search, onEnter = { shown.firstOrNull()?.let { onOpen(it.id) } })
                    IconButton(onClick = { query = null }) { Icon(Icons.Outlined.Close, contentDescription = str(R.string.clear_search), tint = colors.onSurfaceVariant) }
                    return@Row
                }
                Text(str(R.string.chats), style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp), color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
                IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Search, contentDescription = str(R.string.search), tint = colors.onSurfaceVariant) }
                Box {
                    val user = account.session?.userId().orEmpty()
                    IconButton(onClick = { menu = true }) { Avatar(account.profile?.name ?: user.removePrefix("@"), 32.dp, account.profile?.avatar) }
                    SendDropdownMenu(menu, onDismissRequest = { menu = false }) {
                        Text(user, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                        SendMenuItem(str(R.string.archived)) { menu = false; onPage(ChatsPage.Archived) }
                        SendMenuItem(str(R.string.settings)) { menu = false; onPage(ChatsPage.Settings) }
                        SendMenuItem(str(R.string.sign_out)) { menu = false; account.sending.launch { account.signOut() } }
                    }
                }
            }
        },
    ) { padding ->
        ContentSheet(padding) {
            if (rooms == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingShapes() }
            else LazyColumn(
                Modifier.fillMaxSize(), state = rememberTopAnchoredListState(listOf(shown.firstOrNull()?.id, account.needsRecoveryKey, requests.size, askNotify)),
                contentPadding = sheetContentPadding(padding, bottom = 96.dp),
            ) {
                if (words.isEmpty()) {
                    if (account.needsRecoveryKey) item(key = "recovery") {
                        Suggestion(Icons.Outlined.Key, str(R.string.verify_this_device), str(R.string.unlocks_your_earlier_encrypted_messages_you_can), onClick = { account.unlocking = true })
                    }
                    if (askNotify) item(key = "notify") {
                        Suggestion(
                            Icons.Outlined.Notifications, str(R.string.turn_on_notifications), str(R.string.get_notified_about_new_messages),
                            onClick = { scope.launch { Alerts.ask().await<JsBoolean>(); askNotify = false } },
                            onDismiss = { keep(NOTIFY_LATER, "1"); askNotify = false },
                        )
                    }
                    if (requests.isNotEmpty()) item(key = "requests") { MessageRequestsRow(requests, onClick = { onPage(ChatsPage.Requests) }) }
                }
                if (shown.isEmpty() && !messagesFound && !found.loading) item(key = "empty") { EmptyListText(if (words.isEmpty()) str(R.string.no_conversations_yet) else str(R.string.no_results_for, words)) }
                if (shown.isNotEmpty() && messagesFound) item(key = "rooms-title") { SearchSectionTitle(str(R.string.conversations)) }
                items(shown, key = { it.id }) { room -> ChatRow(account, room, onOpen) }
                if (messageQuery.isNotEmpty()) messageHitRows(found, byId, messageQuery, onMore = {}, onOpen = { room, hit -> onOpenMessage(room.id, hit.eventId) })
            }
        }
    }
}

private const val NOTIFY_LATER = "samtal.notify.later"

/** Found by a part of its name or of the other person's Matrix ID. */
private fun MatrixRoom.isCalled(words: String) = name.contains(words, ignoreCase = true) || dmUserId.orEmpty().contains(words, ignoreCase = true)

@Composable
private fun ArchivedChats(account: Account, onOpen: (String) -> Unit, onBack: () -> Unit) {
    OnBack(onBack = onBack)
    val rooms = account.rooms
    val shown = remember(rooms) { inOrder(rooms.orEmpty().filter { it.archived }) }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surfaceContainer, topBar = { ListScreenTopBar(str(R.string.archived), onBack) },
        snackbarHost = { if (account.openId == null) Hints(account) },
    ) { padding ->
        ContentSheet(padding) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = sheetContentPadding(padding)) {
                if (shown.isEmpty()) item { EmptyListText(str(R.string.archived_conversations_appear_here)) }
                items(shown, key = { it.id }) { room -> ChatRow(account, room, onOpen) }
            }
        }
    }
}

/** A chat, with its menu on a right click or a long press. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun LazyItemScope.ChatRow(account: Account, room: MatrixRoom, onOpen: (String) -> Unit) {
    var menuAt by remember { mutableStateOf<Offset?>(null) }
    var pointer by remember { mutableStateOf(Offset.Zero) }
    var leaving by remember { mutableStateOf(false) }
    val muted = room.id in account.muted
    Box(
        sendItemPlacement()
            .onPointerEvent(PointerEventType.Press) { pointer = it.changes.first().position }
            .onPointerEvent(PointerEventType.Release) { if (it.button == PointerButton.Secondary) menuAt = it.changes.first().position },
    ) {
        ConversationRow(room, muted = muted, open = room.id == account.openId, onClick = { onOpen(room.id) }, onLongClick = { menuAt = pointer })
        Box(Modifier.offset { (menuAt ?: pointer).round() }) {
            SendDropdownMenu(menuAt != null, onDismissRequest = { menuAt = null }) {
                @Composable
                fun choice(label: String, act: suspend () -> Unit) = SendMenuItem(label) { menuAt = null; account.sending.launch { act() } }
                val unread = room.isUnread
                choice(if (room.pinned) str(R.string.unpin) else str(R.string.pin)) { account.pin(room.id, !room.pinned) }
                choice(if (unread) str(R.string.mark_as_read) else str(R.string.mark_as_unread)) { account.markUnread(room.id, !unread) }
                choice(if (muted) str(R.string.unmute) else str(R.string.mute)) { account.mute(room.id, !muted) }
                choice(if (room.archived) str(R.string.unarchive) else str(R.string.archive)) { account.archive(room.id, !room.archived) }
                choice(str(R.string.leave)) { leaving = true }
            }
        }
    }
    if (leaving) {
        val leave = { leaving = false; account.sending.launch { account.leave(room.id) }; Unit }
        if (!room.direct) LeaveGroupDialog(onConfirm = leave, onDismiss = { leaving = false })
        else AlertDialog(
            onDismissRequest = { leaving = false }, title = { Text(room.name) }, text = { Text(str(R.string.youll_leave_this_conversation_for_good_and)) },
            confirmButton = { TextButton(onClick = leave) { Text(str(R.string.leave)) } }, dismissButton = { TextButton(onClick = { leaving = false }) { Text(str(R.string.cancel)) } },
        )
    }
}

/** Something to do once, above the chats. */
@Composable
private fun Suggestion(icon: ImageVector, title: String, text: String, onClick: () -> Unit, onDismiss: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clip(RoundedCornerShape(20.dp)).clickable(onClick = onClick).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = colors.primary)
        Column(Modifier.padding(start = 16.dp).weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(text, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        if (onDismiss != null) IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, contentDescription = str(R.string.not_now), tint = colors.onSurfaceVariant) }
    }
}

/** Says what went wrong ([Account.error]), once. */
@Composable
internal fun Hints(account: Account, modifier: Modifier = Modifier) {
    val hints = remember { SnackbarHostState() }
    LaunchedEffect(account.error) {
        if (account.error.isBlank()) return@LaunchedEffect
        hints.showSnackbar(account.error, withDismissAction = true)
        account.error = ""
    }
    SnackbarHost(hints, modifier)
}

/** A round field that has the cursor from the start. */
@Composable
internal fun PillField(
    value: String, onValue: (String) -> Unit, hint: String, modifier: Modifier = Modifier, icon: ImageVector? = null, focused: Boolean = true, onEnter: () -> Unit = {},
    before: @Composable () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val focus = remember { FocusRequester() }
    if (focused) LaunchedEffect(Unit) { focus.requestFocus() }
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = colors.surface) {
        FlowRow(
            Modifier.heightIn(min = 48.dp).padding(horizontal = 16.dp), itemVerticalAlignment = Alignment.CenterVertically, verticalArrangement = Arrangement.Center,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (icon != null) Icon(icon, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
            before()
            Box(Modifier.weight(1f).widthIn(min = 120.dp).padding(vertical = 12.dp), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Text(hint, style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                BasicTextField(
                    value, onValue, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                    cursorBrush = SolidColor(colors.primary), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { onEnter() }),
                )
            }
        }
    }
}

/** A pause in typing before the server's directory is asked. */
private const val DIRECTORY_PAUSE = 400L

private val MATRIX_ID = Regex("@[^:\\s]+:\\S+")

/** Whom to write to: people one has a chat with, those the server knows, or a full Matrix ID. An existing chat with one person is opened. */
@Composable
private fun NewChat(account: Account, onDone: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var typed by remember { mutableStateOf("") }
    var group by remember { mutableStateOf(false) }
    var groupName by remember { mutableStateOf("") }
    val members = remember { mutableStateListOf<CorePerson>() }
    var busy by remember { mutableStateOf(false) }
    val me = account.session?.userId()
    val words = typed.trim()
    val known = remember(account.rooms) {
        account.rooms.orEmpty().filter { it.direct }.mapNotNull { room -> room.dmUserId?.let { CorePerson(it, room.name, room.avatarUrl) } }.distinctBy { it.id }.sortedBy { it.name.orEmpty().lowercase() }
    }
    /** What the directory has for the words it is paired with. */
    var found by remember { mutableStateOf("" to emptyList<CorePerson>()) }
    LaunchedEffect(words) {
        if (words.removePrefix("@").length < 2) return@LaunchedEffect
        delay(DIRECTORY_PAUSE)
        found = words to account.findPeople(words)
    }
    val back = { if (group) { group = false; members.clear(); groupName = "" } else onDone() }
    OnBack(onBack = back)
    fun start(people: List<String>, name: String?) {
        if (busy) return
        busy = true
        account.sending.launch {
            val started = account.startChat(people, name)
            busy = false
            if (started) onDone()
        }
    }
    fun pick(person: CorePerson) {
        if (!group) return start(listOf(person.id), null)
        members += person
        typed = ""
    }
    val typedPerson = words.takeIf { MATRIX_ID.matches(it) && it != me }?.let { id -> known.firstOrNull { it.id == id } ?: CorePerson(id) }
    val taken = members.map { it.id } + listOfNotNull(me, typedPerson?.id)
    val left = known.filter { it.id !in taken && (it.name.orEmpty().contains(words, ignoreCase = true) || it.id.contains(words, ignoreCase = true)) }
    val more = if (found.first != words) emptyList() else found.second.filter { person -> person.id !in taken && known.none { it.id == person.id } }
    Scaffold(
        containerColor = colors.surfaceContainer, snackbarHost = { if (account.openId == null) Hints(account) },
        topBar = {
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 4.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = str(R.string.back)) }
                Text(if (group) str(R.string.new_group_chat) else str(R.string.new_chat), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 8.dp).weight(1f))
                if (group) TextButton(onClick = { start(members.map { it.id }, groupName) }, enabled = members.isNotEmpty() && !busy) { Text(if (busy) str(R.string.creating) else str(R.string.create)) }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PillField(typed, { typed = it }, str(R.string.name_or_matrix_id), onEnter = { (typedPerson ?: (left + more).firstOrNull().takeIf { words.isNotEmpty() })?.let(::pick) }) {
                    Text(str(R.string.to_2), style = MaterialTheme.typography.bodyLarge)
                    for (member in members) InputChip(
                        selected = false, onClick = { members -= member }, shape = CircleShape, label = { Text(nameOf(member.id, member.name)) },
                        trailingIcon = { Icon(Icons.Outlined.Close, contentDescription = str(R.string.remove, nameOf(member.id, member.name)), modifier = Modifier.size(18.dp)) },
                    )
                }
                if (group) PillField(groupName, { groupName = it }, str(R.string.group_name_optional), focused = false)
                else FilledTonalButton(onClick = { group = true }) {
                    Icon(Icons.Outlined.GroupAdd, contentDescription = null, modifier = Modifier.size(20.dp))
                    Text(str(R.string.create_group), Modifier.padding(start = 8.dp))
                }
            }
            LazyColumn(Modifier.fillMaxSize()) {
                if (busy && !group) item { EmptyListText(str(R.string.creating_encrypted_conversation)) }
                if (typedPerson != null) item(key = "typed") {
                    val text = if (group) str(R.string.add, typedPerson.id) else if (typedPerson.name != null) str(R.string.open_chat_with, typedPerson.id) else str(R.string.create_chat_with, typedPerson.id)
                    PersonRow(typedPerson, text, str(R.string.end_to_end_encrypted)) { pick(typedPerson) }
                }
                for ((title, people) in listOf(R.string.people_you_know to left, R.string.from_the_directory to more)) {
                    if (people.isEmpty()) continue
                    item(key = title) { Text(str(title), style = MaterialTheme.typography.titleSmall, color = colors.onSurfaceVariant, modifier = Modifier.padding(start = 24.dp, top = 12.dp, bottom = 4.dp)) }
                    items(people, key = { it.id }) { person -> PersonRow(person, nameOf(person.id, person.name), person.id) { pick(person) } }
                }
                if (typedPerson == null && left.isEmpty() && more.isEmpty()) item(key = "nobody") {
                    EmptyListText(
                        when {
                            words.isEmpty() -> if (group) str(R.string.add_everyone_who_should_be_in_it) else str(R.string.enter_a_full_matrix_id_like_bob)
                            found.first != words && words.removePrefix("@").length >= 2 -> str(R.string.searching)
                            else -> str(R.string.nobody_found_by_that_name_a_full)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun PersonRow(person: CorePerson, title: String, text: String, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Avatar(nameOf(person.id, person.name), 44.dp, person.avatar)
    Column(Modifier.padding(start = 16.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Where a message goes: any chat but the one it is from. */
@Composable
internal fun ForwardDialog(account: Account, from: String, preview: String, onPick: (MatrixRoom) -> Unit, onDismiss: () -> Unit) {
    var words by remember { mutableStateOf("") }
    val rooms = remember(account.rooms, words) { inOrder(account.rooms.orEmpty().filter { it.id != from && it.isCalled(words.trim()) }) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(str(R.string.forward_to)) }, confirmButton = {}, dismissButton = { TextButton(onClick = onDismiss) { Text(str(R.string.cancel)) } },
        text = {
            Column {
                if (preview.isNotBlank()) Text(preview, maxLines = 1, overflow = TextOverflow.Ellipsis)
                PillField(words, { words = it }, str(R.string.search), Modifier.padding(vertical = 12.dp), Icons.Outlined.Search, onEnter = { if (words.isNotBlank()) rooms.firstOrNull()?.let(onPick) })
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    if (rooms.isEmpty()) item { EmptyListText(str(R.string.no_other_conversations)) }
                    items(rooms, key = { it.id }) { room ->
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { onPick(room) }.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Avatar(room.name, 40.dp, room.avatarUrl)
                            Text(room.name, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 16.dp))
                        }
                    }
                }
            }
        },
    )
}

/**
 * Pinned conversations first, then the newest. One whose time isn't known yet, as while signing in, stays above the
 * one the SDK put it above.
 */
internal fun inOrder(rooms: List<MatrixRoom>): List<MatrixRoom> {
    var below = 0L
    val times = rooms.asReversed().associate { room -> room.id to (room.lastTimestampMillis ?: below).also { below = it } }
    return rooms.sortedWith(compareByDescending(MatrixRoom::pinned).thenByDescending { times.getValue(it.id) })
}
