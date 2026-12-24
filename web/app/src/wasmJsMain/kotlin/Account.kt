@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.send.matrix

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlin.random.Random
import kotlinx.coroutines.await

private fun keep(key: String, value: String): Unit = js("localStorage.setItem(key, value)")
private fun kept(key: String): String? = js("localStorage.getItem(key)")
private fun forget(key: String): Unit = js("localStorage.removeItem(key)")
private fun here(): String = js("location.origin + location.pathname")
private fun go(address: String): Unit = js("location.assign(address)")
private fun loginToken(): String? = js("new URLSearchParams(location.search).get('loginToken')")
private fun dropQuery(): Unit = js("history.replaceState(null, '', location.pathname)")
private fun deleteStores(start: String): Unit = js(
    "indexedDB.databases && indexedDB.databases().then(all => all.filter(db => db.name && db.name.includes(start)).forEach(db => indexedDB.deleteDatabase(db.name)))",
)
private fun byteCount(bytes: JsAny): Int = js("bytes.length")
private fun byteAt(bytes: JsAny, at: Int): Byte = js("bytes[at]")

private const val SESSION = "samtal.session"
private const val STORE = "samtal.store"
private const val SERVER = "samtal.server"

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
    var openId by mutableStateOf<String?>(null)
        private set
    var messages by mutableStateOf<List<CoreMessage>>(emptyList())
        private set
    var needsRecoveryKey by mutableStateOf(false)
        private set
    private var reachedStart = false
    private var loadingOlder = false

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
            rooms = lenient.decodeFromString<List<CoreRoom>>(json).filter { !it.invited }.map { it.toRoom() }
            needsRecoveryKey = session.recoveryState() == "incomplete"
        }
        this.session = session
    }

    private fun save(session: CoreSession) {
        kept(STORE)?.let { store -> session.saved(store)?.let { keep(SESSION, it) } }
    }

    private fun ended() {
        forget(SESSION)
        kept(STORE)?.let(::deleteStores)
        forget(STORE)
        close()
        session = null
        rooms = null
    }

    suspend fun signOut() {
        try {
            session?.signOut()?.await<JsAny?>()
        } catch (failure: Throwable) {
            // The server may be out of reach; the session can still be ended from another device.
            note("Account", "Sign-out failed: ${failure.message}")
        }
        ended()
    }

    suspend fun open(id: String) {
        if (openId == id) return
        val session = session ?: return
        openId = id
        messages = emptyList()
        reachedStart = false
        try {
            session.openRoom(id) { json -> if (openId == id) messages = lenient.decodeFromString<List<CoreMessage>>(json) }.await<JsAny?>()
        } catch (failure: Throwable) {
            error = failure.words()
        }
    }

    fun close() {
        openId = null
        messages = emptyList()
        session?.closeRoom()
    }

    suspend fun send(text: String) {
        try {
            session?.send(text)?.await<JsAny?>()
        } catch (failure: Throwable) {
            error = failure.words()
        }
    }

    suspend fun older() {
        val session = session ?: return
        val id = openId
        if (reachedStart || loadingOlder) return
        loadingOlder = true
        try {
            val start = session.older().await<JsBoolean>().toBoolean()
            if (openId == id) reachedStart = start
        } catch (failure: Throwable) {
            note("Account", "Older messages unavailable: ${failure.message}")
        } finally {
            loadingOlder = false
        }
    }

    suspend fun markRead() {
        try {
            session?.markRead()?.await<JsAny?>()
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
        val copy = ByteArray(byteCount(bytes)) { byteAt(bytes, it) }
        return org.jetbrains.skia.Image.makeFromEncoded(copy).toComposeImageBitmap()
    }
}
