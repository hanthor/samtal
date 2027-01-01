package dev.send.matrix

import dev.send.matrix.notifications.NotificationContent
import dev.send.matrix.notifications.NotificationRules
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Runs `spec/vectors`, the cases every Samtal client answers the same way, against this one, and checks that
 * `spec/requirements.md` names only tests and vector files that exist. `spec/README.md` says what each function means.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlainApplication::class)
class SpecTest {
    // Unit tests run in the module's directory.
    private val spec = File("../spec")

    @Test
    fun everyVectorHolds() {
        val files = File(spec, "vectors").listFiles { file -> file.extension == "json" }.orEmpty().sorted()
        assertTrue("no vectors in ${spec.absolutePath}", files.isNotEmpty())
        val failures = mutableListOf<String>()
        for (file in files) {
            val cases = JSONArray(file.readText())
            for (index in 0 until cases.length()) {
                val case = cases.getJSONObject(index)
                val name = "${file.name}: ${case.getString("name")}"
                try {
                    val got = plain(run(case.getString("fn"), case.getJSONObject("in")))
                    val wanted = plain(case.get("out"))
                    if (got != wanted) failures += "$name: expected $wanted, got $got"
                } catch (error: Exception) {
                    failures += "$name: $error"
                }
            }
        }
        if (failures.isNotEmpty()) fail(failures.joinToString("\n"))
    }

    @Test
    fun requirementsNameRealTestsAndVectors() {
        val text = File(spec, "requirements.md").readText()
        val sources = listOf("src/test", "src/androidTest").flatMap { File(it).walk().filter { file -> file.extension == "kt" }.toList() }
            .associateBy { it.nameWithoutExtension }
        for (reference in Regex("""`(\w+Test)(?:\.(\w+))?`""").findAll(text)) {
            val (type, method) = reference.destructured
            val source = sources[type]
            assertTrue("requirements.md names $type, which is not there", source != null)
            if (method.isNotEmpty()) assertTrue("requirements.md names $type.$method, which is not there", "fun $method(" in source!!.readText())
        }
        val named = Regex("""vectors/([\w-]+\.json)""").findAll(text).map { it.groupValues[1] }.toSortedSet()
        assertEquals(File(spec, "vectors").list().orEmpty().toSortedSet(), named)
    }

    private fun run(function: String, input: JSONObject): Any? {
        fun string(key: String) = input.getString(key)
        fun optional(key: String) = if (input.isNull(key)) null else input.getString(key)
        return when (function) {
            "isBeeper" -> isBeeper(string("server"))
            "serverNameFromMxid" -> serverNameFromMxid(string("value"))
            "namesServer" -> namesServer(string("value"))
            "typedMxid" -> typedMxid(string("value"))
            "effectiveServerInput" -> effectiveServerInput(string("homeserver"), string("user"))
            "phoneNumber" -> phoneNumber(string("typed"))
            "phoneBridges" -> phoneBridges(strings(input.getJSONArray("names"))).map { mapOf("name" to it.name, "label" to it.label) }
            "likeliestBridge" -> likeliestFirst(strings(input.getJSONArray("names")), string("botId")).first()
            "parseBridge" -> parseBridge(input.getJSONObject("content"), optional("sender"))?.let {
                mapOf(
                    "id" to it.id, "name" to it.name, "botId" to it.botId, "roomType" to it.roomType, "channel" to it.channel,
                    "title" to it.title, "fromBot" to it.fromBot, "login" to it.login, "avatarUrl" to it.avatarUrl,
                )
            }
            "saysDirect" -> saysDirect(
                BridgedNetwork("whatsapp", "WhatsApp", null, null, string("botId"), "dm", null, null, null, input.getBoolean("fromBot"), null),
                string("userId"), input.getBoolean("beeper"),
            )
            "bridgeIdentifiers" -> bridgeIdentifiers(input.getJSONObject("profile"))
            "parseBridgeStatus" -> parseBridgeStatus(string("bridge"), string("body"))?.let { status ->
                mapOf("label" to status.label, "logins" to status.logins?.map { mapOf("name" to it.name, "state" to it.state.name) })
            }
            "parseSendStatuses" -> parseSendStatuses(input.getJSONArray("events"), string("botId")).mapValues { it.value.delivery.name }
            "roomFeature" -> roomFeature(input)
            "messageActions" -> messageActions(input)
            "contactAddress" -> contactAddress(string("userId"))
            "contactNamesKey" -> java.util.Base64.getEncoder().withoutPadding().encodeToString(contactNamesKey(bytes(string("backupKey"))))
            "openContactNames" -> openContactNames(bytes(string("backupKey")), string("userId"), input.getJSONObject("content"))
            "fromBridge" -> fromBridge(string("sender"), optional("botId"))
            "messageExtras" -> parseMessageExtras(input.getJSONObject("event").toString()).believed(input.getBoolean("fromBridge")).let { extras ->
                mapOf(
                    "profile" to extras.profile?.let { mapOf("id" to it.id, "name" to it.name, "avatar" to it.avatar, "inText" to it.inText) },
                    "videoCall" to extras.videoCall,
                    "viewLimit" to extras.viewLimit?.let { mapOf("times" to it.times, "millis" to it.millis) },
                    "unfetchedType" to extras.unfetched?.type,
                    "previewUrls" to extras.linkPreviews?.map { it.url },
                )
            }
            "bridgeNotes" -> parseBridgeNotes(input.getJSONArray("events"), string("botId")).let { mapOf("transcripts" to it.transcripts, "viewsLeft" to it.viewsLeft) }
            "allowNotification" -> RoomMarks().updatedBy(input.getJSONObject("response"), inbox = true).allowNotification(
                string("roomId"), if (input.isNull("mention")) null else input.getBoolean("mention"), input.getLong("now"),
            )
            "conversationState" -> {
                val marks = RoomMarks().updatedBy(input.getJSONObject("response"), inbox = input.getBoolean("beeper"))
                val room = marks.applyTo(
                    MatrixRoom(
                        id = string("roomId"), name = "Maya", encrypted = true, direct = true,
                        lastTimestampMillis = input.getLong("lastTimestampMillis"), pinned = input.getBoolean("pinned"),
                    ),
                )
                mapOf("archived" to room.archived, "pinned" to room.pinned, "labels" to room.labels.sorted(), "hidden" to room.hiddenByLabel)
            }
            "notificationRules" -> {
                val content = NotificationContent.valueOf(string("content"))
                val rules = NotificationRules(content, input.getBoolean("appLock"), strings(input.getJSONArray("lockedRooms")).toSet())
                val room = string("roomId")
                mapOf("content" to rules.contentFor(room).name, "actions" to rules.allowsActions, "shortcut" to rules.allowsShortcut(room))
            }
            "beeperSendCode" -> signIn(input.getJSONArray("answers").let { all -> List(all.length()) { all.getJSONObject(it) } }) { beeper ->
                beeper.sendCode(string("email"))
            }
            "beeperAnswer" -> signIn(listOf(input)) { beeper ->
                when (val answer = beeper.answer(string("request"), string("code"))) {
                    is BeeperAnswer.SignedIn -> mapOf("token" to answer.token)
                    is BeeperAnswer.WrongCode -> mapOf("triesLeft" to answer.triesLeft)
                    BeeperAnswer.Spent -> "spent"
                }
            }
            "startChat" -> startChat(input)
            else -> error("no such function: $function")
        }
    }

    private fun bytes(base64: String) = java.util.Base64.getDecoder().decode(base64)

    private fun messageActions(input: JSONObject): Any {
        val features = input.optJSONObject("features")?.let(::parseRoomFeatures)
        val facts = input.getJSONObject("message")
        fun says(name: String) = facts.getBoolean(name)
        val now = 10_000_000L
        val message = MatrixMessage(
            id = if (says("onServer")) "\$event" else "transaction",
            sender = "@maya:example.org",
            text = facts.getString("text"),
            own = says("own"),
            timestampMillis = now - facts.getLong("ageMillis"),
            reactions = emptyList(),
            attachment = if (says("attachment") && !says("viewOnce")) MatrixAttachment(AttachmentKind.Image, "a.png", "image/png", 100, null, null, null, "mxc://example.org/a", null) else null,
            status = if (says("onServer")) DeliveryStatus.Sent else DeliveryStatus.Failed,
            decryptionFailure = if (says("unreadable")) DecryptionFailure.MissingKey else null,
            call = if (says("call")) CallEvent(video = false, outgoing = false) else null,
            deleted = says("deleted"),
            editable = says("editable"),
            edited = says("edited"),
            // Somebody else's view-once media isn't among the attachments.
            viewOnce = if (says("viewOnce")) ViewOnceMedia(MatrixAttachment(AttachmentKind.Image, "a.png", "image/png", 100, null, null, null, "mxc://example.org/a", null), ViewLimit(times = 1, millis = null, raw = "")) else null,
        )
        val actions = actionsFor(message, features, now)
        return mapOf(
            "reply" to actions.reply, "copy" to actions.copy, "edit" to actions.edit, "delete" to actions.delete,
            "forward" to actions.forward, "react" to actions.react,
        )
    }

    private fun roomFeature(input: JSONObject): Any? {
        val features = parseRoomFeatures(input.getJSONObject("content"))
        val query = input.getString("query")
        if (query == "present") return features != null
        checkNotNull(features)
        fun age() = input.getLong("ageMillis")
        return when (query) {
            "canReply" -> features.canReply
            "canReact" -> features.canReact
            "canPoll" -> features.canPoll
            "canSendLocation" -> features.canSendLocation
            "canEdit" -> features.canEdit(age(), input.getBoolean("edited"))
            "canDelete" -> features.canDelete(age())
            "reactionKey" -> features.reactionKey(input.getString("key"))
            "attachmentKind" -> features.attachmentKind(input.getString("mimeType"))
            "checkFile" -> when (features.checkFile(input.getString("kind"), input.getString("mimeType"), input.getLong("size"))) {
                FileCheck.Ok -> "ok"
                FileCheck.Unsupported -> "unsupported"
                is FileCheck.TooLarge -> "tooLarge"
            }
            else -> error("no such query: $query")
        }
    }

    /** What [work] returned or how it failed, and what it asked of Beeper's sign-in service on the way. */
    private fun signIn(answers: List<JSONObject>, work: suspend (BeeperSignIn) -> Any): Any {
        val left = ArrayDeque(answers)
        val asked = mutableListOf<Map<String, Any?>>()
        val beeper = BeeperSignIn { path, body ->
            asked += mapOf("path" to path, "body" to body)
            val answer = left.removeFirst()
            answer.getInt("status") to answer.getString("body")
        }
        val result = try {
            runBlocking { work(beeper) }
        } catch (error: IllegalStateException) {
            if (error.message == str(R.string.no_beeper_account_with_this_email)) "noAccount" else "failed"
        }
        return mapOf("result" to result, "requests" to asked)
    }

    private fun startChat(input: JSONObject): Any {
        val asked = AtomicReference<Map<String, String>>()
        val requests = BeeperBridgeRequests({ method, path, _ ->
            asked.set(mapOf("method" to method, "path" to path))
            input.getInt("status") to input.getString("body")
        }, { listOf(input.getString("bridge")) })
        val number = input.getString("number")
        val bridge = PhoneBridge(input.getString("bridge"), "WhatsApp")
        val result: Any = try {
            val chat = runBlocking { requests.startChat(bridge, input.getString("userId"), number) }
            mapOf("roomId" to chat.roomId, "name" to chat.name)
        } catch (error: IllegalStateException) {
            when (error.message) {
                str(R.string.wasnt_found_on, number, bridge.label) -> "notFound"
                str(R.string.cant_start_a_chat_by_phone_number, bridge.label) -> "unsupported"
                else -> "failed"
            }
        }
        return mapOf("request" to asked.get(), "result" to result)
    }

    private fun strings(array: JSONArray) = List(array.length()) { array.getString(it) }

    /** JSON and Kotlin values in one shape, so that they compare: maps, lists, longs and null. */
    private fun plain(value: Any?): Any? = when (value) {
        null, JSONObject.NULL -> null
        is JSONObject -> value.keys().asSequence().associateWith { plain(value.opt(it)) }
        is JSONArray -> List(value.length()) { plain(value.opt(it)) }
        is Map<*, *> -> value.entries.associate { it.key to plain(it.value) }
        is Collection<*> -> value.map(::plain)
        is Int -> value.toLong()
        else -> value
    }
}
