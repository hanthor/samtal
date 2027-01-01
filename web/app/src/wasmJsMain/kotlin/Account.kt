@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.send.matrix

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlin.js.Promise
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.await
import kotlinx.coroutines.launch

internal fun keep(key: String, value: String): Unit = js("localStorage.setItem(key, value)")
internal fun kept(key: String): String? = js("localStorage.getItem(key)")
private fun forget(key: String): Unit = js("localStorage.removeItem(key)")
private fun here(): String = js("location.origin + location.pathname")
private fun go(address: String): Unit = js("location.assign(address)")
private fun loginToken(): String? = js("new URLSearchParams(location.search).get('loginToken')")
private fun dropQuery(): Unit = js("history.replaceState(null, '', location.pathname)")
private fun deleteStores(start: String): Unit = js(
    "indexedDB.databases && indexedDB.databases().then(all => all.filter(db => db.name && db.name.includes(start)).forEach(db => indexedDB.deleteDatabase(db.name)))",
)

private const val HIDE_READ = "samtal.read.hide"
private const val HIDE_TYPING = "samtal.typing.hide"
private const val SESSION = "samtal.session"
private const val STORE = "samtal.store"
private const val SERVER = "samtal.server"

/** How many decoded previews of the open conversation are kept; the oldest goes first. */
private const val PREVIEWS_KEPT = 96

/** How far back to look for something before giving up. */
internal const val PAGES_TO_SEARCH = 10

/** The same for a message that a search found, which can be from long ago. */
internal const val PAGES_TO_FOUND = 50

/** An error from the SDK comes wrapped in words of Kotlin's own. */
private val WRAPPED = Regex("^Non-Kotlin exception (?:Error: )?(.*) of type '.*'$", RegexOption.DOT_MATCHES_ALL)

/** What went wrong, as the SDK says it. */
internal fun Throwable.words(): String =
    message?.let { WRAPPED.replace(it, "$1") }?.ifBlank { null } ?: str(R.string.something_went_wrong_try_again)

/** The one account of this browser: signing in and out, and what its open conversation and list show. */
internal class Account {
    var starting by mutableStateOf(true)
        private set
    var session by mutableStateOf<CoreSession?>(null)
        private set
    var error by mutableStateOf("")
    /** Null until the first list is there. */
    var rooms by mutableStateOf<List<MatrixRoom>?>(null)
        private set
    /** Invitations not answered yet; null until the first list is there. */
    var requests by mutableStateOf<List<MessageRequest>?>(null)
        private set
    /** Those that were told of. */
    private val announced = mutableSetOf<String>()
    /** Somebody wants to see them. */
    var wantsRequests by mutableStateOf(false)
    var muted by mutableStateOf<Set<String>>(emptySet())
        private set
    var openId by mutableStateOf<String?>(null)
        private set
    var messages by mutableStateOf<List<CoreMessage>>(emptyList())
        private set
    /** Who is writing in the open conversation. */
    var typing by mutableStateOf<List<String>>(emptyList())
        private set
    /** What became of the calls in the open conversation, by message. */
    var callEvents by mutableStateOf<Map<String, CallEvent>>(emptyMap())
        private set
    /** How many are on the calls going on, by conversation. */
    var onCall by mutableStateOf<Map<String, Int>>(emptyMap())
        private set
    val calls = Calls(this)

    /** The call [message] tells of. Whether the latest still goes on is the room's to say: a conversation opened in the middle of one isn't told. */
    fun callEvent(message: CoreMessage, room: String): CallEvent? {
        val call = callEvents[message.key] ?: return null
        val ongoing = room in onCall && callEvents.keys.last() == message.key
        return call.copy(ongoing = ongoing, joined = ongoing && (call.joined || calls.current?.room?.id == room))
    }
    var needsRecoveryKey by mutableStateOf(false)
        private set
    /** The question for the recovery key is open. */
    var unlocking by mutableStateOf(false)
    /** Pictures of the open conversation, small, by message. */
    private val previews = mutableMapOf<String, ImageBitmap>()
    /** The open conversation has nothing older. */
    var reachedStart by mutableStateOf(false)
        private set
    var loadingOlder by mutableStateOf(false)
        private set
    private var askedMeanwhile = false

    /** Signs in with what the server's page sent back, or continues where this browser was. */
    suspend fun start() {
        val token = loginToken()
        val server = kept(SERVER)
        val saved = kept(SESSION)
        try {
            if (token != null && server != null) {
                dropQuery()
                forget(SERVER)
                val store = newStore()
                begin(Core.signInWithToken(server, token, store).await())
            } else if (saved != null) {
                begin(Core.restore(saved).await())
            }
        } catch (failure: Throwable) {
            error = failure.words()
        }
        starting = false
    }

    private fun newStore(): String {
        // Whatever an earlier sign-in that never finished left behind.
        kept(STORE)?.let(::deleteStores)
        return "samtal-${Random.nextLong().toULong().toString(16)}".also { keep(STORE, it) }
    }

    suspend fun ways(typed: String): SignInWays = lenient.decodeFromString(Core.signInWays(typed).await<JsString>().toString())

    suspend fun signIn(ways: SignInWays, user: String, password: String) = begin(Core.signInWithPassword(ways.homeserver, user, password, newStore()).await())

    suspend fun leaveForSso(ways: SignInWays) {
        val address = Core.ssoAddress(ways.homeserver, here()).await<JsString>().toString()
        keep(SERVER, ways.homeserver)
        go(address)
    }

    private fun begin(session: CoreSession) {
        save(session)
        session.onTokens { signedOut -> if (signedOut) ended() else save(session) }
        session.onRooms { json ->
            val (invited, all) = lenient.decodeFromString<List<CoreRoom>>(json).partition { it.invited }
            val first = requests == null
            requests = invited.map { it.toRequest() }
            // Who invites and to what can come a moment after the invitation itself.
            for (request in requests.orEmpty()) if (request.inviterId != null && announced.add(request.roomId) && !first) {
                Alerts.tell(request.inviterName, requestText(request), request.roomId) { wantsRequests = true }
            }
            muted = all.filter { it.muted }.mapTo(mutableSetOf()) { it.id }
            Alerts.unread(all.count { (it.unread > 0 || it.markedUnread) && !it.muted && !it.archived })
            rooms = all.map { it.toRoom() }
            onCall = all.filter { it.call }.associate { it.id to it.onCall }
            needsRecoveryKey = session.recoveryState() == "incomplete"
        }
        this.session = session
        session.showRead(showRead)
        sending.launch { loadProfile() }
        calls.listen(session)
        sending.launch { attempt { it.onNews(::tell).await<JsAny?>() } }
    }

    /** Shows a message outside the page, unless the page is being looked at. */
    private fun tell(json: String) {
        val news = lenient.decodeFromString<CoreNews>(json)
        val room = rooms?.firstOrNull { it.id == news.room } ?: return
        val from = nameOf(news.sender, news.name)
        val words = said(news.kind, news.text, from) ?: return
        Alerts.tell(room.name, if (room.direct || news.kind == "emote") words else "$from: $words", room.id) { sending.launch { open(room.id) } }
    }

    private fun save(session: CoreSession) {
        kept(STORE)?.let { store -> session.saved(store)?.let { keep(SESSION, it) } }
    }

    private fun ended() {
        forget(SESSION)
        kept(STORE)?.let(::deleteStores)
        forget(STORE)
        calls.hangUp()
        close()
        session = null
        rooms = null
        requests = null
        profile = null
        blocked = emptyList()
        muted = emptySet()
        Alerts.unread(0)
    }

    suspend fun signOut() {
        try {
            calls.hangUp()
            session?.signOut()?.await<JsAny?>()
        } catch (failure: Throwable) {
            // The server may be out of reach; the session can still be ended from another device.
            note("Account", "Sign-out failed: ${failure.message}")
        }
        ended()
    }

    /** A message to go to once its conversation shows. */
    var wanted by mutableStateOf<String?>(null)

    suspend fun open(id: String, message: String? = null) {
        wanted = message
        if (openId == id) return
        val session = session ?: return
        openId = id
        messages = emptyList()
        typing = emptyList()
        previews.clear()
        reachedStart = false
        try {
            session.openRoom(
                id,
                changed = { json -> if (openId == id) lenient.decodeFromString<CoreMessages>(json).let { messages = it.messages; callEvents = it.calls(session.userId()) } },
                typing = { json -> if (openId == id) typing = lenient.decodeFromString<List<String>>(json) },
            ).await<JsAny?>()
            // The newest page may hold nothing to show, such as who joined; a conversation can also be empty.
            for (page in 1..PAGES_TO_SEARCH) if (openId == id && messages.isEmpty() && !reachedStart) older()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            error = failure.words()
        }
    }

    fun close() {
        openId = null
        messages = emptyList()
        typing = emptyList()
        session?.closeRoom()
    }

    /** Does something with the open conversation; what goes wrong shows at the bottom of the window. */
    private suspend fun attempt(act: suspend (CoreSession) -> Unit): Boolean {
        try {
            act(session ?: return false)
            return true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            error = failure.words()
            return false
        }
    }

    /** Outlives the conversation on screen: what was sent goes out although one moves on at once. */
    val sending = MainScope()

    suspend fun send(room: String, text: String, replyTo: String?) = attempt { it.send(room, text, replyTo).await<JsAny?>() }
    suspend fun react(room: String, id: String, emoji: String) = attempt { it.react(room, id, emoji).await<JsAny?>() }
    suspend fun edit(room: String, id: String, text: String) = attempt { it.edit(room, id, text).await<JsAny?>() }
    suspend fun delete(room: String, id: String) = attempt { it.delete(room, id).await<JsAny?>() }
    /** What the people of a conversation are called there, by their address; none while that can't be had. */
    suspend fun names(room: String): Map<String, String> = try {
        session?.people(room)?.await<JsString>()?.let { lenient.decodeFromString<Map<String, Person>>(it.toString()) }.orEmpty().mapValues { (id, person) -> nameOf(id, person.name) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
        emptyMap()
    }

    suspend fun vote(room: String, poll: String, answers: List<String>) = attempt { it.vote(room, poll, answers.map { id -> id.toJsString() }.toJsArray()).await<JsAny?>() }
    suspend fun endPoll(room: String, poll: String) = attempt { it.endPoll(room, poll, str(R.string.the_poll_has_ended)).await<JsAny?>() }

    /** Throws when it couldn't be: the form it was written in says so and stays. */
    suspend fun startPoll(room: String, draft: PollDraft) {
        session?.startPoll(room, draft.question, draft.answers.map { it.toJsString() }.toJsArray(), draft.several, draft.disclosed)?.await<JsAny?>()
    }
    suspend fun pin(room: String, on: Boolean) = attempt { it.pin(room, on).await<JsAny?>() }
    suspend fun archive(room: String, on: Boolean) = attempt { it.archive(room, on).await<JsAny?>() }
    suspend fun markUnread(room: String, on: Boolean) = attempt { it.markUnread(room, on).await<JsAny?>() }
    suspend fun mute(room: String, on: Boolean) = attempt { it.mute(room, on).await<JsAny?>() }
    suspend fun forward(room: String, id: String, to: String) = attempt { it.forward(room, id, to).await<JsAny?>() }
    suspend fun accept(room: String) = attempt { it.accept(room).await<JsAny?>() }
    suspend fun block(room: String, person: String, report: Boolean) = attempt { it.block(room, person, report).await<JsAny?>() }

    /** Leaves a conversation, or declines the invitation to it. */
    suspend fun leave(room: String): Boolean {
        if (openId == room) close()
        return attempt { it.leave(room).await<JsAny?>() }
    }

    suspend fun findPeople(words: String): List<CorePerson> = try {
        session?.findPeople(words)?.await<JsString>()?.let { lenient.decodeFromString(it.toString()) } ?: emptyList()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        note("Account", "Directory unavailable: ${failure.message}")
        emptyList()
    }

    /** Opens the conversation with one person, or a new group of several; [group] is its name, empty for one without. */
    suspend fun startChat(people: List<String>, group: String?): Boolean = attempt { session ->
        open(session.startChat(people.map { it.toJsString() }.toJsArray(), group).await<JsString>().toString())
    }

    suspend fun sendVoice(room: String, clip: VoiceClip, levels: List<Float>, replyTo: String?) = attempt {
        it.sendVoice(room, clip.name, clip.mime, clip.bytes, clip.millis, levels.map { level -> level.toDouble().toJsNumber() }.toJsArray(), replyTo).await<JsAny?>()
    }

    // ---- Settings ------------------------------------------------------------------------------------------------

    /** Null until the server has told. */
    var profile by mutableStateOf<CoreProfile?>(null)
        private set
    var blocked by mutableStateOf<List<String>>(emptyList())
        private set
    var showRead by mutableStateOf(kept(HIDE_READ) == null)
        private set

    private suspend fun loadProfile() = attempt { profile = lenient.decodeFromString<CoreProfile>(it.profile().await<JsString>().toString()) }
    suspend fun setName(name: String) = attempt { it.setName(name).await<JsAny?>() } && loadProfile()
    suspend fun setPicture(file: PreparedFile) = attempt { it.setPicture(file.mime, file.bytes).await<JsAny?>() } && loadProfile()
    suspend fun removePicture() = attempt { it.removePicture().await<JsAny?>() } && loadProfile()
    suspend fun loadBlocked() = attempt { blocked = lenient.decodeFromString<List<String>>(it.blocked().await<JsString>().toString()).sorted() }
    suspend fun unblock(person: String) = attempt { it.unblock(person).await<JsAny?>() } && loadBlocked()

    fun showRead(on: Boolean) {
        showRead = on
        if (on) forget(HIDE_READ) else keep(HIDE_READ, "1")
        session?.showRead(on)
    }

    var showTyping by mutableStateOf(kept(HIDE_TYPING) == null)
        private set

    fun showTyping(on: Boolean) {
        showTyping = on
        if (on) forget(HIDE_TYPING) else keep(HIDE_TYPING, "1")
    }

    /** Tells the others that this account is writing, or that it stopped. */
    fun setTyping(room: String, on: Boolean) {
        if (on && !showTyping) return
        sending.launch {
            try {
                session?.setTyping(room, on)?.await<JsAny?>()
            } catch (failure: Throwable) {
                // It lapses by itself.
                note("Account", "Typing notice failed: ${failure.message}")
            }
        }
    }

    /** What the devices page asks for; it shows the words of an [IllegalStateException]. */
    private suspend fun ask(what: (CoreSession) -> Promise<JsString>): String = try {
        what(session ?: error(str(R.string.something_went_wrong_try_again))).await<JsString>().toString()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        throw IllegalStateException(failure.words())
    }

    suspend fun devices(): List<SessionDevice> = lenient.decodeFromString<List<CoreDevice>>(ask { it.devices() })
        .map { SessionDevice(it.id, it.name, it.seen?.toLong(), it.ip, it.current) }
        .sortedWith(compareBy({ !it.current }, { -(it.lastSeenMillis ?: 0L) }))

    suspend fun signOutDevice(id: String, password: String?, session: String?): DeviceSignOut {
        val now = lenient.decodeFromString<CoreSignOut>(ask { it.signOutDevice(id, password, session) })
        return when (now.step) {
            "done" -> DeviceSignOut.Done
            "password" -> DeviceSignOut.Password(now.session.orEmpty(), now.wrong)
            else -> DeviceSignOut.Browser(now.page.orEmpty(), now.session)
        }
    }

    suspend fun retry(room: String, id: String) = attempt { it.retry(room, id).await<JsAny?>() }

    /**
     * Sends files one after another; [caption] goes under the only one, as on the phone, and else follows them.
     * Returns what couldn't be sent.
     */
    suspend fun sendFiles(room: String, files: List<Picked>, caption: String, replyTo: String?): List<Picked> {
        val left = mutableListOf<Picked>()
        val under = caption.takeIf { it.isNotBlank() && files.size == 1 }
        for ((at, file) in files.withIndex()) {
            val ready = try {
                Files.prepare(file.file).await<PreparedFile>()
            } catch (failure: Throwable) {
                error = failure.words()
                left += file
                continue
            }
            val sent = attempt { it.sendFile(room, ready.name, ready.mime, ready.bytes, ready.width, ready.height, under, replyTo.takeIf { at == 0 }).await<JsAny?>() }
            if (!sent) left += file
        }
        if (under == null && caption.isNotBlank() && left.isEmpty()) send(room, caption, null)
        return left
    }

    /** The small picture of a message, or null when there is none to be had. */
    suspend fun preview(message: CoreMessage): ImageBitmap? {
        previews[message.key]?.let { return it }
        val session = session ?: return null
        val room = openId ?: return null
        return try {
            decoded(Files.small(session.media(room, message.id, small = true).await<JsAny>(), 720).await<JsAny>()).also {
                if (openId == room) {
                    // Kept without limit, a long scroll through pictures holds every one of them decoded.
                    while (previews.size >= PREVIEWS_KEPT) previews.remove(previews.keys.first())
                    previews[message.key] = it
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            note("Account", "No preview: ${failure.message}")
            null
        }
    }

    suspend fun recording(room: String, message: CoreMessage): JsAny? {
        var bytes: JsAny? = null
        attempt { bytes = it.media(room, message.id, small = false).await<JsAny>() }
        return bytes
    }

    /** Opens a picture, video or recording over the page; saves anything else. */
    suspend fun openAttachment(room: String, message: CoreMessage) = attempt { session ->
        val attachment = message.attachment ?: return@attempt
        val bytes = session.media(room, message.id, small = false).await<JsAny>()
        if (message.kind in setOf("image", "sticker", "video", "audio")) Files.show(message.kind, bytes, attachment.name, attachment.mime, str(R.string.save), str(R.string.close))
        else Files.save(bytes, attachment.name, attachment.mime)
    }

    private fun decoded(bytes: JsAny): ImageBitmap =
        org.jetbrains.skia.Image.makeFromEncoded(bulkBytes(bytes)).toComposeImageBitmap()

    /**
     * Loads older messages. The beginning may be reached and yet something be missing: a sync that skipped messages
     * leaves a gap, so this asks again each time; the core answers at once when there is nothing.
     */
    suspend fun older() {
        val session = session ?: return
        if (loadingOlder) {
            askedMeanwhile = true
            return
        }
        loadingOlder = true
        try {
            do {
                askedMeanwhile = false
                val id = openId ?: return
                val start = session.older(id).await<JsBoolean>().toBoolean()
                if (openId == id) reachedStart = start
            } while (askedMeanwhile)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            note("Account", "Older messages unavailable: ${failure.message}")
        } finally {
            loadingOlder = false
        }
    }

    suspend fun markRead() {
        val room = openId ?: return
        try {
            session?.markRead(room)?.await<JsAny?>()
        } catch (failure: Throwable) {
            note("Account", "Read receipt failed: ${failure.message}")
        }
    }

    suspend fun recover(key: String) {
        session?.recover(key)?.await<JsAny?>()
        needsRecoveryKey = false
    }

    suspend fun picture(url: String, size: Int): ImageBitmap? {
        val bytes = session?.picture(url, size)?.await<JsAny>() ?: return null
        return decoded(bytes)
    }
}
