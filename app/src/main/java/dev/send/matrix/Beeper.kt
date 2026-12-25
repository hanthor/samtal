package dev.send.matrix

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/*
 * Everything Samtal asks of Beeper itself, beside its Matrix server. None of it is a published interface: Beeper's own
 * apps and command line tool use it, and it can change or go away at any time. It is all in this file for that reason.
 */

/** Where the Matrix side of every Beeper account is. */
internal const val BEEPER_HOMESERVER = "https://matrix.beeper.com"
private const val BEEPER_API = "https://api.beeper.com"

/** Not a secret: it is what every client of the sign-in service sends, and says what Beeper thinks of that. */
private const val LOGIN_AUTHORIZATION = "BEEPER-PRIVATE-API-PLEASE-DONT-USE"

/** Which app signs in, as the service wants to know. */
private const val APP_TYPE = "samtal"
private const val TIMEOUT_MILLIS = 20_000

/** Whether [server], as typed on the sign-in page (a name, an address or a Matrix ID), is Beeper. */
internal fun isBeeper(server: String): Boolean {
    val typed = server.trim()
    val name = serverNameFromMxid(typed) ?: typed
    return needsClassicSync(if ("://" in name) name else "https://$name")
}

/** What came of sending the code from the email. */
internal sealed interface BeeperAnswer {
    /** A token that signs in to the Matrix server once. Never logged. */
    class SignedIn(val token: String) : BeeperAnswer
    /** The code was wrong, and another may be tried this often. */
    data class WrongCode(val triesLeft: Int) : BeeperAnswer
    /** Nothing more can be done with this code or another for it: a new one has to be sent. */
    data object Spent : BeeperAnswer
}

/**
 * Signing in with a code that Beeper sends to the account's email address, for accounts that exist already. Failures
 * are for the user to read. Neither the codes nor what the service answers go into the log.
 */
internal class BeeperSignIn(
    /** A POST to the service: path and body to status code and answer. */
    private val post: (path: String, body: JSONObject) -> Pair<Int, String> = ::askLoginService,
) {
    /** Has a code sent to [email]; returns what [answer] needs to know which one it was. */
    suspend fun sendCode(email: String): String {
        val (code, text) = request("/user/login", JSONObject())
        val login = if (code in 200..299) json(text) else null
        val id = (login?.opt("request") as? String)?.ifBlank { null } ?: error(str(R.string.beeper_couldnt_start_the_sign_in))
        // Without a list the service is taken at its word that a code can be sent.
        login.optJSONArray("type")?.let { ways -> check((0 until ways.length()).any { ways.opt(it) == "email" }) { str(R.string.beeper_couldnt_start_the_sign_in) } }
        val (sent, _) = request("/user/login/email", JSONObject().put("request", id).put("email", email.trim()).forThisApp())
        when {
            sent in 200..299 -> return id
            sent == HttpURLConnection.HTTP_NOT_FOUND -> error(str(R.string.no_beeper_account_with_this_email))
            else -> error(str(R.string.beeper_couldnt_start_the_sign_in))
        }
    }

    suspend fun answer(request: String, code: String): BeeperAnswer {
        val (status, text) = request("/user/login/response", JSONObject().put("request", request).put("response", code.trim()).forThisApp())
        val answer = json(text)
        if (status in 200..299) return (answer?.opt("token") as? String)?.ifBlank { null }?.let { BeeperAnswer.SignedIn(it) } ?: BeeperAnswer.Spent
        // Beeper itself is in trouble: the code may still be good.
        if (status >= 500) error(str(R.string.beeper_couldnt_start_the_sign_in))
        val left = answer?.optInt("retries") ?: 0
        return if (status == HttpURLConnection.HTTP_FORBIDDEN && left > 0) BeeperAnswer.WrongCode(left) else BeeperAnswer.Spent
    }

    private fun JSONObject.forThisApp() = put("appType", APP_TYPE).put("onlyExistingAccounts", true)

    private fun json(text: String): JSONObject? = runCatching { JSONObject(text) }.getOrNull()

    private suspend fun request(path: String, body: JSONObject): Pair<Int, String> = withContext(Dispatchers.IO) {
        try {
            post(path, body)
        } catch (_: IOException) {
            throw IllegalStateException(str(R.string.couldnt_be_reached, "Beeper"))
        }
    }
}

private fun askLoginService(path: String, body: JSONObject): Pair<Int, String> = askBeeper("POST", path, LOGIN_AUTHORIZATION, body)

private fun askBeeper(method: String, path: String, token: String, body: JSONObject?): Pair<Int, String> {
    val connection = URL(BEEPER_API + path).openConnection() as HttpURLConnection
    try {
        connection.requestMethod = method
        // The token is for this address and no other.
        connection.instanceFollowRedirects = false
        connection.connectTimeout = TIMEOUT_MILLIS
        connection.readTimeout = TIMEOUT_MILLIS
        connection.setRequestProperty("Authorization", "Bearer $token")
        connection.setRequestProperty("Accept", "application/json")
        if (body != null) {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        return code to stream?.bufferedReader()?.use { it.readText() }.orEmpty()
    } finally {
        connection.disconnect()
    }
}

/** The account's bridges by name, such as `whatsapp`; [token] is the one of its session on Beeper's Matrix server. */
internal fun askBeeperForBridges(token: String): List<String> {
    val (code, text) = askBeeper("GET", "/whoami", token, null)
    if (code !in 200..299) throw IOException("whoami answered $code")
    return parseBeeperBridges(text)
}

internal fun parseBeeperBridges(whoami: String): List<String> =
    JSONObject(whoami).optJSONObject("user")?.optJSONObject("bridges")?.keys()?.asSequence()?.toList().orEmpty()

/**
 * What only a bridge can do with a message: open media that may be seen once, and fetch what it left on its network.
 * Beeper passes such requests on to an account's own bridges at the address of its Matrix server.
 */
internal class BeeperBridgeRequests(
    /** A call to the account's Matrix server: method, path and body to status code and answer. */
    private val api: (method: String, path: String, body: String?) -> Pair<Int, String>,
    /** The names of the account's bridges. */
    private val names: () -> List<String>,
) {
    /** The names of bridges by their bots; they don't change while the account is signed in. */
    private val byBot = HashMap<String, String>()

    /** Uses up one view of [eventId]; [limit] is what the message said about them, word for word. */
    suspend fun view(botId: String, userId: String, login: String?, eventId: String, limit: String) =
        ask(botId, userId, login, "view_limited_media", eventId, VIEW_LIMITED, limit)

    /** Has the bridge fetch the media of [eventId], which then arrives as an edit; [marker] is word for word as well. */
    suspend fun resolve(botId: String, userId: String, login: String?, eventId: String, marker: String) =
        ask(botId, userId, login, "resolve_media", eventId, UNRESOLVED_MEDIA, marker)

    private suspend fun ask(botId: String, userId: String, login: String?, action: String, eventId: String, key: String, value: String) = withContext(Dispatchers.IO) {
        val answered = try {
            val name = nameOf(botId, userId) ?: throw IOException("no bridge with that bot")
            val receiver = login?.let { "&login_id=" + encode(it) }.orEmpty()
            api("POST", "${path(name)}/v3/$action/${encode(eventId)}?user_id=${encode(userId)}$receiver", JSONObject().put(key, JSONObject(value)).toString()).first
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: IOException) {
            android.util.Log.w("Send", "The bridge can't be asked: ${failure.message}")
            throw IllegalStateException(str(R.string.the_chats_bridge_isnt_available), failure)
        }
        check(answered in 200..299) { str(R.string.the_chats_bridge_couldnt_do_that) }
    }

    /**
     * Has [bridge] open the chat with [number] on its network (`create_dm` of mautrix's bridgev2 provisioning API),
     * with whichever of the account's logins the bridge picks. Failures are for the user to read.
     */
    suspend fun startChat(bridge: PhoneBridge, userId: String, number: String): PhoneChat = withContext(Dispatchers.IO) {
        fun failed() = str(R.string.the_chat_on_couldnt_be_started, bridge.label)
        val (code, text) = try {
            api("POST", "${path(bridge.name)}/v3/create_dm/${encode(number)}?user_id=${encode(userId)}", null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            android.util.Log.w("Send", "The bridge can't be asked: ${failure.message}")
            throw IllegalStateException(failed(), failure)
        }
        // A 404 alone doesn't say what is unknown: the number, the endpoint or the bridge itself.
        val errcode = if (code in 200..299) null else runCatching { JSONObject(text).optString("errcode") }.getOrNull()
        when {
            code == HttpURLConnection.HTTP_NOT_IMPLEMENTED || errcode == "M_UNRECOGNIZED" -> error(str(R.string.cant_start_a_chat_by_phone_number, bridge.label))
            code == HttpURLConnection.HTTP_NOT_FOUND && errcode == "M_NOT_FOUND" -> error(str(R.string.wasnt_found_on, number, bridge.label))
        }
        val chat = if (code in 200..299) runCatching { JSONObject(text) }.getOrNull() else null
        val roomId = (chat?.opt("dm_room_mxid") as? String)?.ifBlank { null } ?: error(failed())
        PhoneChat(roomId, (chat.opt("name") as? String)?.ifBlank { null })
    }

    /**
     * How each of the account's bridges is connected to its network (`whoami` of mautrix's bridgev2 provisioning API),
     * a few asked at a time. One that doesn't answer is listed without logins; only the list of bridges can fail.
     */
    suspend fun statuses(userId: String): List<BridgeStatus> = withContext(Dispatchers.IO) {
        val few = Semaphore(STATUS_REQUESTS_AT_ONCE)
        val found = names().map { name -> async { few.withPermit { statusOf(name, userId) } } }.awaitAll()
        val twice = found.groupingBy { it.label }.eachCount().filterValues { it > 1 }.keys
        found.map { if (it.label in twice) it.copy(label = "${it.label} (${it.name})") else it }.sortedBy { it.label.lowercase() }
    }

    private fun statusOf(name: String, userId: String): BridgeStatus {
        val status = try {
            val (code, text) = api("GET", "${path(name)}/v3/whoami?user_id=${encode(userId)}", null)
            if (code in 200..299) parseBridgeStatus(name, text) else null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            android.util.Log.w("Send", "A bridge can't be asked for its status: ${failure.javaClass.simpleName}")
            null
        }
        return status ?: BridgeStatus(name, name, null)
    }

    private fun nameOf(botId: String, userId: String): String? {
        synchronized(byBot) { byBot[botId]?.let { return it } }
        for (name in likeliestFirst(names(), botId)) {
            val bot = try {
                val (code, text) = api("GET", "${path(name)}/v3/whoami?user_id=${encode(userId)}", null)
                if (code in 200..299) JSONObject(text).optString("bridge_bot") else ""
            } catch (_: IOException) {
                // One that is off, perhaps on a computer of the user's own.
                ""
            } catch (_: org.json.JSONException) {
                ""
            }
            if (bot.isNotEmpty()) synchronized(byBot) { byBot[bot] = name }
            if (bot == botId) return name
        }
        return null
    }

    private fun path(bridge: String) = "/_matrix/client/unstable/com.beeper.bridge/${encode(bridge)}/_matrix/provision"

    private fun encode(value: String) = java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}

private const val STATUS_REQUESTS_AT_ONCE = 3

/** How one login of a bridge is connected to its network. */
internal enum class BridgeState { CONNECTED, CONNECTING, RETRYING, SIGNED_OUT, NOT_WORKING, UNKNOWN }

internal data class BridgeLogin(val name: String, val state: BridgeState)

/** A bridge by its [name] on the account and what to call it; [logins] is null when it didn't answer. */
internal data class BridgeStatus(val name: String, val label: String, val logins: List<BridgeLogin>?)

/**
 * What [bridge] answered to `whoami`, or null when that can't be read. The bridge's own words about a login
 * (`message`, `error`, `info`) are left unread.
 */
internal fun parseBridgeStatus(bridge: String, whoami: String): BridgeStatus? = try {
    val answer = JSONObject(whoami)
    // A bridge with no logins may send null; an answer without the field is not this API's.
    val logins = if (answer.has("logins") && answer.isNull("logins")) org.json.JSONArray() else answer.getJSONArray("logins")
    val network = (answer.optJSONObject("network")?.opt("displayname") as? String)?.ifBlank { null }
    BridgeStatus(
        bridge,
        network ?: bridge,
        (0 until logins.length()).map { index ->
            val login = logins.getJSONObject(index)
            val name = (login.opt("name") as? String)?.ifBlank { null } ?: login.optString("id")
            // Older bridges may put the state on the login itself.
            BridgeLogin(name, bridgeState(login.optJSONObject("state")?.opt("state_event") ?: login.opt("state_event")))
        },
    )
} catch (_: org.json.JSONException) {
    null
}

private fun bridgeState(event: Any?): BridgeState = when (event) {
    "CONNECTED", "BACKFILLING" -> BridgeState.CONNECTED
    "CONNECTING", "STARTING", "RUNNING" -> BridgeState.CONNECTING
    "TRANSIENT_DISCONNECT" -> BridgeState.RETRYING
    "BAD_CREDENTIALS", "LOGGED_OUT" -> BridgeState.SIGNED_OUT
    "UNKNOWN_ERROR", "BRIDGE_UNREACHABLE", "UNCONFIGURED" -> BridgeState.NOT_WORKING
    else -> BridgeState.UNKNOWN
}

/** Bridges are mostly called like their bots ("whatsapp", `@whatsappbot:beeper.local`): asking that one first is enough. */
internal fun likeliestFirst(names: List<String>, botId: String): List<String> {
    val bot = botId.removePrefix("@").substringBefore(':')
    return names.sortedByDescending { if (bot.startsWith(it)) it.length else 0 }
}

/** A bridge of the account that can be asked for a chat with a phone number: its [name] there, and what to call it. */
internal data class PhoneBridge(val name: String, val label: String)

/** The chat a bridge opened; it may not have reached this phone yet. */
internal data class PhoneChat(val roomId: String, val name: String?)

/** Networks whose people are known by their phone numbers. */
private val PHONE_NETWORKS = listOf("whatsapp" to "WhatsApp", "signal" to "Signal", "telegram" to "Telegram")

/** Which of the account's bridges, by their [names], a phone number can be written to. */
internal fun phoneBridges(names: List<String>): List<PhoneBridge> {
    val found = names.mapNotNull { name -> PHONE_NETWORKS.firstOrNull { it.first in name }?.let { PhoneBridge(name, it.second) } }
    val twice = found.groupingBy { it.label }.eachCount().filterValues { it > 1 }.keys
    return found.map { if (it.label in twice) it.copy(label = "${it.label} (${it.name})") else it }.sortedBy { it.label }
}

/** The bridges a number can be written to, by the accounts that have any; [failed] when not every account could say. */
internal data class PhoneLookup(val byAccount: Map<String, List<PhoneBridge>>, val failed: Boolean)

/** Asks each of [accounts] for its bridges. */
internal suspend fun lookUpPhoneBridges(accounts: List<String>, bridgesOf: suspend (String) -> List<PhoneBridge>): PhoneLookup {
    var failed = false
    val found = accounts.associateWith { account ->
        try {
            bridgesOf(account)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            android.util.Log.w("Send", "The bridges can't be listed: ${failure.message}")
            failed = true
            emptyList()
        }
    }
    return PhoneLookup(found.filterValues { it.isNotEmpty() }, failed)
}

/** Each bridge once, by its name, with the accounts that have it. Bridges of one network are told apart across all accounts. */
internal fun phoneChoices(byAccount: Map<String, List<PhoneBridge>>): List<Pair<PhoneBridge, List<String>>> =
    phoneBridges(byAccount.values.flatten().map { it.name }.distinct()).map { bridge ->
        bridge to byAccount.filterValues { own -> own.any { it.name == bridge.name } }.keys.toList()
    }

/** [typed] as a phone number in international form, such as `+31612345678`; no country is guessed for any other. */
internal fun phoneNumber(typed: String): String? {
    // "(0)" after the country code is the prefix for calls within the country, and is not dialled from abroad.
    val spaced = typed.filterNot { it.isWhitespace() || it in "-." }.replace(TRUNK_PREFIX, "$1")
    // Any other zero that opens a bracket may or may not belong to the number.
    if ("(0" in spaced) return null
    val number = spaced.filterNot { it in "()" }
    return number.takeIf { it.startsWith('+') && it.length in 8..16 && it[1] != '0' && it.drop(1).all { digit -> digit in '0'..'9' } }
}

private val TRUNK_PREFIX = Regex("""^(\(?\+[1-9][0-9]{0,2}\)?)\(0\)""")

/** How long a chat a bridge just opened is waited for, how much longer it is joined afterwards, and how often that is looked at. */
private const val PHONE_CHAT_WAIT_MS = 20_000L
private const val PHONE_CHAT_LATE_MS = 10 * 60_000L
private const val PHONE_CHAT_POLL_MS = 500L

/**
 * Has [create] open a chat and waits a while for it to be among the conversations ([isThere]), joining it if this
 * account is only invited. The second value is false when it hasn't arrived by then. All of it runs in [scope], so
 * a caller that gives up doesn't leave the invitation unanswered, and one that comes late is still joined. Only a
 * failure to [create] is thrown.
 */
internal suspend fun awaitPhoneChat(
    scope: CoroutineScope,
    create: suspend () -> PhoneChat,
    isThere: (roomId: String) -> Boolean,
    joinIfInvited: suspend (roomId: String) -> Unit,
    onArrival: suspend (roomId: String) -> Unit,
    signedIn: () -> Boolean,
    waitMillis: Long = PHONE_CHAT_WAIT_MS,
    lateMillis: Long = PHONE_CHAT_LATE_MS,
    pollMillis: Long = PHONE_CHAT_POLL_MS,
): Pair<PhoneChat, Boolean> {
    /** A step whose failure changes nothing about the chat having been created. */
    suspend fun attempt(step: suspend () -> Unit): Boolean = try {
        step()
        true
    } catch (failure: Exception) {
        currentCoroutineContext().ensureActive()
        android.util.Log.w("Send", "The new chat: ${failure.message}")
        false
    }
    val created = CompletableDeferred<PhoneChat>()
    val arrived = CompletableDeferred<Unit>()
    scope.launch {
        val chat = try {
            create()
        } catch (failure: Throwable) {
            created.completeExceptionally(failure)
            return@launch
        }
        created.complete(chat)
        val started = TimeSource.Monotonic.markNow()
        withTimeoutOrNull(waitMillis + lateMillis) {
            while (signedIn()) {
                if (isThere(chat.roomId)) {
                    attempt { onArrival(chat.roomId) }
                    arrived.complete(Unit)
                    break
                }
                val refused = !attempt { joinIfInvited(chat.roomId) }
                // Less often after a failure, which may be a rate limit, and once nobody waits any more.
                delay(if (refused || started.elapsedNow() >= waitMillis.milliseconds) pollMillis * 10 else pollMillis)
            }
        }
    }
    val chat = created.await()
    return chat to (withTimeoutOrNull(waitMillis) { arrived.await() } != null)
}
