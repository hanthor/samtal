package dev.send.matrix

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.graphics.asAndroidBitmap
import dev.send.matrix.calls.CallPhase
import dev.send.matrix.calls.CallScreen
import dev.send.matrix.calls.CallScreenActions
import dev.send.matrix.calls.CallScreenState
import dev.send.matrix.calls.CallTile
import io.element.android.call.api.audio.CallAudioDevice
import io.element.android.call.api.audio.CallAudioDeviceType
import io.element.android.call.api.rtc.MatrixRtcTileId
import io.element.android.call.api.rtc.MatrixRtcTileKind
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The pictures in the README and the store listing: Send's own screens with made-up conversations, each in the light
 * and the dark theme. `dev/readme/screenshots.sh` saves and frames them. The people and photos are drawn here, and
 * message times are fixed, so that the pictures only change when a screen does.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h866dp-420dpi")
class ShowcaseTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val folder = TemporaryFolder()

    private val friday = LocalDateTime.of(2026, 11, 6, 17, 48)
    private fun at(minute: Long) = friday.plusMinutes(minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private var theme by mutableStateOf(ThemeChoice.Light)

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        SendTheme(theme) { CompositionLocalProvider(LocalAvatarLoader provides { url, _ -> picture(url) }) { content() } }
    }

    /** Saves the screen in both themes. */
    private fun shots(name: String, dialog: Boolean = false) {
        for (choice in listOf(ThemeChoice.Light, ThemeChoice.Dark)) {
            theme = choice
            // Pictures load on other threads.
            repeat(if (System.getProperty("send.screenshots").isNullOrBlank()) 1 else 6) {
                Thread.sleep(50)
                compose.waitForIdle()
                if (!compose.mainClock.autoAdvance) compose.mainClock.advanceTimeBy(300)
            }
            val saved = "$name-${choice.name.lowercase()}"
            if (!dialog) saveScreenshot(compose, saved) else System.getProperty("send.screenshots")?.takeIf { it.isNotBlank() }?.let { dir ->
                File(dir, "$saved.png").outputStream().use { compose.onNode(isDialog()).captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }

    private fun waitFor(text: String) = compose.waitUntil(10_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    private fun rooms(): List<MatrixRoom> {
        // Times within the hour show as "4 min", whatever the date.
        fun room(id: String, name: String, last: String, minutes: Int, unread: Int = 0, direct: Boolean = true, pinned: Boolean = false, avatar: String? = null) =
            MatrixRoom("!$id:example.org", name, encrypted = true, direct = direct, lastMessage = last, lastTimestampMillis = System.currentTimeMillis() - minutes * 60_000L - 10_000, unreadCount = unread, pinned = pinned, avatarUrl = avatar)
        return listOf(
            room("maya", "Maya Lin", "Bring the good coffee ☕", 1, unread = 2, pinned = true, avatar = "person:1"),
            room("hikes", "Weekend hikes", "Sam: Meet at the trailhead at 8?", 4, unread = 5, direct = false, avatar = "lake"),
            room("theo", "Theo", "You: Photo", 12, avatar = "person:2"),
            room("home", "Flat 4B", "Priya: The plumber is coming at noon", 19, direct = false, avatar = "dusk"),
            room("mum", "Mum", "Voice message", 26),
            room("book", "Book club", "Ade: Next pick is up for a vote", 33, direct = false),
            room("priya", "Priya", "Thanks for the recommendation!", 41, avatar = "person:4"),
            room("climbing", "Climbing crew", "Jonas: Thursday at the wall?", 48, direct = false, avatar = "forest"),
            room("jonas", "Jonas", "You: See you there 👋", 55),
        )
    }

    private fun message(id: String, text: String, minute: Long, own: Boolean = false, who: String = "Maya", face: Int = 1, reactions: List<String> = emptyList(), attachment: MatrixAttachment? = null, replyTo: ReplyQuote? = null, read: Boolean = false, mentions: List<String> = emptyList()) =
        MatrixMessage(
            id = "\$$id", sender = if (own) "@me:example.org" else "@${who.lowercase()}:example.org", text = text, own = own,
            timestampMillis = at(minute), reactions = reactions, attachment = attachment, senderName = who.takeIf { !own },
            senderAvatarUrl = "person:$face".takeIf { !own }, replyTo = replyTo, readBy = if (read) mapOf("@maya:example.org" to at(minute)) else emptyMap(), mentions = mentions,
        )

    private fun photo(source: String) = MatrixAttachment(AttachmentKind.Image, "$source.jpg", "image/jpeg", 2_400_000, null, 1600, 1100, source, null)

    private val maya = listOf(
        message("1", "Are we still on for the lake this weekend?", 0),
        message("2", "Yes! Leaving Friday after work 🏕️", 1, own = true, reactions = listOf("🎉")),
        message("3", "This was the view last time", 3, attachment = photo("lake"), reactions = listOf("😍")),
        message("4", "Okay wow, packing right now", 5, own = true, replyTo = ReplyQuote("\$3", "Maya", own = false, text = "Photo"), read = true),
        message("5", "Bring the good coffee ☕", 6),
    )

    private val hikes = listOf(
        message("1", "Sunrise or a normal human hour?", 0, who = "Priya", face = 4),
        message("2", "Sunrise. Always sunrise.", 1, who = "Theo", face = 2, reactions = listOf("😴", "👍")),
        message("3", "@Sam can you bring the stove?", 3, own = true, mentions = listOf("Sam"), read = true),
        message("4", "", 5, who = "Sam", face = 3, attachment = MatrixAttachment(AttachmentKind.Voice, "voice.ogg", "audio/ogg", 21_000, 7_000, null, null, "voice", null, List(40) { 0.25f + 0.7f * kotlin.math.abs(kotlin.math.sin(it * 0.9f) * kotlin.math.cos(it * 0.23f)) })),
        message("5", "Meet at the trailhead at 8?", 7, who = "Sam", face = 3),
    )

    private val people = listOf(
        RoomPerson("@me:example.org", "You", null, role = PersonRole.Admin, isMe = true),
        RoomPerson("@priya:example.org", "Priya", "person:4"), RoomPerson("@sam:example.org", "Sam", "person:3", role = PersonRole.Moderator), RoomPerson("@theo:example.org", "Theo", "person:2"),
    )

    private fun details(name: String, direct: Boolean) = ConversationDetailsActions(
        load = {
            RoomDetails("!hikes:example.org", name, if (direct) null else "Somewhere high, most weekends", if (direct) "person:1" else "lake", direct, encrypted = true,
                people = people, notifications = NotificationLevel.All, canInvite = true, canRename = true, canSetTopic = true, canSetAvatar = true, dmUserId = null, dmIdentity = null)
        },
        setNotifications = {}, invite = {}, rename = {}, setTopic = {}, setAvatar = {}, archive = {}, delete = {}, block = {}, message = {}, setTheme = {}, snooze = {},
    )

    private fun pictureFile(source: String): File = File(folder.root, "$source.jpg").also { file ->
        if (!file.exists()) file.outputStream().use { picture(source).compress(Bitmap.CompressFormat.JPEG, 92, it) }
    }

    private val transcriber = object : Transcriber {
        override val available = true
        override val permitted = true
        override suspend fun transcribe(clip: File) = "Stove, gas and the big pot. Somebody else is on breakfast."
    }

    @Composable
    private fun Chat(title: String, direct: Boolean, messages: List<MatrixMessage>, draft: String = "", chatTheme: ChatTheme = ChatTheme.Default, typing: List<String> = emptyList()) = ChatThemed(chatTheme) {
        ConversationScreen(
            title = title, isDirect = direct, draft = draft, onDraft = {}, messages = messages, onBack = {}, onSend = {}, onOlder = {}, onReact = { _, _ -> }, onCall = {},
            onSendAttachment = {}, onSendVoice = {}, loadMedia = { source, _ -> pictureFile(source) }, uploading = false, error = "", decryptionActionLabel = null, onDecryptionAction = {},
            details = details(title, direct), loadStarred = { emptyList() }, typingUsers = typing, chatSettings = ChatSettings(chatTheme.name),
            avatarUrl = if (direct) "person:1" else "lake",
            stickers = StickerActions(loadPacks = { emptyList() }, send = { _, _ -> }, add = { error("unused") }, remove = {}),
            transcriber = transcriber,
        )
    }

    @Composable
    private fun Home(open: String? = null) = HomeScreen(
        rooms = rooms(), onOpen = {}, error = "", notice = "", creatingDirectRoom = false, onCreateDirectRoom = { _, _ -> }, onCreateGroup = { _, _, _ -> },
        onAccount = {}, onVerifyDevice = null, openRoomId = open,
    )

    @Test
    fun chats() {
        show { Home() }
        waitFor("Weekend hikes")
        shots("chats")
    }

    @Test
    fun conversation() {
        show { Chat("Maya Lin", true, maya) }
        waitFor("Bring the good coffee")
        shots("conversation")
    }

    @Test
    fun group() {
        show { Chat("Weekend hikes", false, hikes) }
        compose.onNodeWithText("View transcript").performClick()
        waitFor("Stove, gas")
        shots("group")
    }

    @Test
    fun chatThemes() {
        show { Chat("Maya Lin", true, maya.drop(3) + message("6", "Already packed", 8, own = true, read = true), draft = "See you Friday", chatTheme = ChatTheme.Teal) }
        compose.onNodeWithContentDescription("Emoji").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Delete last character").fetchSemanticsNodes().isNotEmpty() }
        shots("theme")
    }

    @Test
    fun conversationDetails() {
        show { Chat("Weekend hikes", false, hikes) }
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Details").performClick()
        waitFor("4 people")
        shots("details")
    }

    @Test
    fun settings() {
        show {
            SettingsScreen(
                notificationSummary = "Push through ntfy", onNotifications = {}, sounds = true, onSounds = {}, theme = ThemeChoice.System, onTheme = {},
                linkPreviews = true, onLinkPreviews = {}, securitySummary = "Device verified · recovery on", onSecurity = {}, onDevices = {}, onBlocked = {},
                onArchived = {}, onAbout = {}, onBack = {},
            )
        }
        waitFor("Chat & messaging")
        shots("settings")
    }

    @Test
    fun welcome() {
        // The typing dots never stop by themselves; the picture is at rest after four seconds.
        compose.mainClock.autoAdvance = false
        show { SignInScreen("", {}, "", {}, "", {}, false, "", {}, ssoPending = false, onCancelSso = {}, onQrLogin = {}, onSsoLogin = {}, onLogin = {}) }
        repeat(40) { compose.mainClock.advanceTimeBy(150); compose.waitForIdle() }
        compose.onNodeWithText("Get started").assertExists()
        shots("welcome")
    }

    @Test
    fun incomingCall() {
        compose.mainClock.autoAdvance = false
        show { IncomingCallScreen("Maya Lin", roomName = null, video = true, onAnswer = {}, onDecline = {}, callerAvatarUrl = "person:1") }
        compose.mainClock.advanceTimeBy(900)
        compose.onNodeWithText("Maya Lin").assertExists()
        shots("incoming-call")
    }

    @Test
    @Config(qualifiers = "w866dp-h411dp-land-420dpi")
    fun incomingCallLandscape() {
        compose.mainClock.autoAdvance = false
        show { IncomingCallScreen("Maya Lin", roomName = null, video = true, onAnswer = {}, onDecline = {}, callerAvatarUrl = "person:1") }
        compose.mainClock.advanceTimeBy(900)
        compose.onNodeWithContentDescription("Answer").assertIsDisplayed()
        compose.onNodeWithContentDescription("Decline").assertIsDisplayed()
        shots("incoming-call-landscape")
    }

    @Test
    fun videoCall() {
        compose.mainClock.autoAdvance = false
        fun tile(name: String, video: Boolean = true, muted: Boolean = false, speaking: Boolean = false, local: Boolean = false) =
            CallTile(MatrixRtcTileId(name, MatrixRtcTileKind.PERSON), name, hasVideo = video, muted = muted, speaking = speaking, local = local)
        val devices = listOf(CallAudioDevice(1, CallAudioDeviceType.EARPIECE, null), CallAudioDevice(2, CallAudioDeviceType.SPEAKER, null))
        val state = CallScreenState(
            "Weekend hikes", direct = false, phase = CallPhase.Connected, connectedAt = 0, audioDevices = devices, audioDevice = devices[1], cameraOn = true,
            others = listOf(tile("Maya", speaking = true), tile("Theo", muted = true), tile("Priya"), tile("Sam")), self = tile("Me", local = true),
        )
        val faces = mapOf("Maya" to 1, "Theo" to 2, "Sam" to 3, "Priya" to 4, "Me" to 5)
        show {
            CallScreen(state, CallScreenActions(), pictureInPicture = false, now = { 754_000 }, video = { tile, modifier, _ ->
                Image(person(faces.getValue(tile.name), if (tile.local) 1200 else 720).asImageBitmap(), contentDescription = null, modifier = modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            })
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithContentDescription("End call").assertExists()
        shots("video-call")
    }

    @Test
    fun photoEditor() {
        show { PhotoEditor(SharedFile(pictureFile("lake"), "lake.jpg", "image/jpeg"), newDir = { folder.newFolder() }, onDone = {}, onDismiss = {}) }
        compose.waitUntil(10_000) { compose.onAllNodes(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.TestTag, PHOTO_CANVAS_TAG)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Yellow pen").performClick()
        // A ring around the sun.
        compose.onNodeWithTag(PHOTO_CANVAS_TAG).performTouchInput {
            val middle = androidx.compose.ui.geometry.Offset(width * 0.7f, height * 0.5f - width * 0.11f)
            fun around(step: Int) = middle + androidx.compose.ui.geometry.Offset(kotlin.math.cos(step / 6f) * width * 0.13f, kotlin.math.sin(step / 6f) * width * 0.12f)
            down(around(0)); (1..40).forEach { moveTo(around(it)) }; up()
        }
        shots("photo-editor", dialog = true)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-240dpi")
    fun tablet() {
        show {
            AdaptiveScreenHost(SCREEN_CONVERSATION, listPaneWidth(), list = { Home(open = "!maya:example.org") }) { Chat("Maya Lin", true, maya) }
        }
        waitFor("Weekend hikes")
        waitFor("Okay wow")
        shots("tablet")
    }

    // --- Drawn pictures ----------------------------------------------------------------------------------------------

    private fun picture(name: String): Bitmap = if (name.startsWith("person:")) person(name.substringAfter(':').toInt()) else landscape(name)

    private fun paint(color: Long) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color.toInt() }
    private fun paint(height: Float, vararg colors: Long, from: Float = 0f) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, from, 0f, height, colors.map { it.toInt() }.toIntArray(), null, Shader.TileMode.CLAMP)
    }

    /** A lake between mountains, at the hour and in the colours that [name] stands for. */
    private fun landscape(name: String): Bitmap = Bitmap.createBitmap(1600, 1100, Bitmap.Config.ARGB_8888).also { bitmap ->
        val canvas = Canvas(bitmap)
        val (sky, hills) = when (name) {
            "dusk" -> longArrayOf(0xFF2B2E5E, 0xFF7A4E8C, 0xFFF08A7A) to longArrayOf(0xFF6A4A84, 0xFF46386E, 0xFF25244C)
            "forest" -> longArrayOf(0xFF8CC6C4, 0xFFD9EBD3, 0xFFF9F2D2) to longArrayOf(0xFF7FB09A, 0xFF3F7F68, 0xFF1C4A40)
            else -> longArrayOf(0xFF5C86C9, 0xFFF6B79A, 0xFFFFE0A8) to longArrayOf(0xFF9A86B4, 0xFF5F6799, 0xFF2D3F69)
        }
        val shore = 720f
        canvas.drawRect(0f, 0f, 1600f, shore, paint(shore, *sky))
        canvas.drawCircle(1120f, 380f, 150f, paint(0x33FFFFFF))
        canvas.drawCircle(1120f, 380f, 92f, paint(0xFFFFF6DC))
        fun range(color: Long, base: Float, height: Float, stretch: Float, shift: Float) = Path().apply {
            moveTo(0f, shore)
            for (x in 0..1600 step 8) lineTo(x.toFloat(), base - height * (0.55f * kotlin.math.abs(kotlin.math.sin(x / stretch + shift)) + 0.3f * kotlin.math.abs(kotlin.math.sin(x / stretch * 2.3f + shift * 3)) + 0.06f * kotlin.math.sin(x / 19f)))
            lineTo(1600f, shore)
            close()
        }.let { canvas.drawPath(it, paint(color)) }
        range(hills[0], 700f, 420f, 330f, 0.4f)
        range(hills[1], 730f, 300f, 240f, 1.9f)
        range(hills[2], 740f, 130f, 150f, 0.2f)
        canvas.drawRect(0f, shore, 1600f, 1100f, paint(1100f, sky[2], sky[1], sky[0], from = shore))
        // The sun on the water, and a dark near shore.
        val glint = paint(0x66FFF6DC)
        repeat(13) { i -> canvas.drawRoundRect(RectF(1120f - 150 + i * 7 % 40, 745f + i * 22, 1120f + 130 - i * 11 % 50, 751f + i * 22), 4f, 4f, glint) }
        val near = Path().apply { moveTo(0f, 1100f); lineTo(0f, 960f); cubicTo(300f, 900f, 520f, 1010f, 820f, 1040f); cubicTo(1000f, 1060f, 1200f, 1100f, 1200f, 1100f); close() }
        canvas.drawPath(near, paint(hills[2]))
        fun pine(x: Float, foot: Float, tall: Float) = repeat(4) { i ->
            val top = foot - tall + i * tall * 0.2f
            val wide = tall * (0.12f + i * 0.055f)
            canvas.drawPath(Path().apply { moveTo(x, top); lineTo(x - wide, top + tall * 0.4f); lineTo(x + wide, top + tall * 0.4f); close() }, paint(hills[2]))
        }
        pine(120f, 980f, 420f); pine(270f, 975f, 330f); pine(400f, 1000f, 260f); pine(30f, 990f, 300f)
    }

    /** A flat portrait; [which] picks colours and hair. */
    private fun person(which: Int, width: Int = 720): Bitmap = Bitmap.createBitmap(width, 720, Bitmap.Config.ARGB_8888).also { bitmap ->
        val canvas = Canvas(bitmap)
        val look = listOf(
            longArrayOf(0xFFFFD9C2, 0xFFF29E8E, 0xFFE8B08E, 0xFF2B1B1B, 0xFF2F6F73),
            longArrayOf(0xFFCFE3F7, 0xFF7FA8D8, 0xFFF0C7A6, 0xFF8A4B2A, 0xFF32406E),
            longArrayOf(0xFFFBE7B0, 0xFFE9B85A, 0xFF8D5A3C, 0xFF1D1412, 0xFFB4483C),
            longArrayOf(0xFFE4D4F4, 0xFFA98BD6, 0xFFB97A56, 0xFF231815, 0xFFE0A63A),
            longArrayOf(0xFFCDEBD8, 0xFF74B894, 0xFFE3AE88, 0xFF4A3426, 0xFF3E4A5C),
        )[which - 1]
        canvas.drawPaint(paint(720f, look[0], look[1]))
        canvas.translate((width - 720) / 2f, 0f)
        val hair = paint(look[3])
        val skin = paint(look[2])
        val long = which == 1 || which == 4
        if (long) canvas.drawRoundRect(RectF(212f, 170f, 508f, 560f), 148f, 148f, hair)
        canvas.drawRoundRect(RectF(312f, 400f, 408f, 560f), 48f, 48f, skin)
        canvas.drawRoundRect(RectF(140f, 520f, 580f, 900f), 170f, 170f, paint(look[4]))
        canvas.drawOval(RectF(318f, 490f, 402f, 556f), skin)
        canvas.drawOval(RectF(244f, 200f, 476f, 480f), skin)
        canvas.save()
        canvas.clipPath(Path().apply { addOval(RectF(236f, 176f, 484f, 490f), Path.Direction.CW) })
        if (long) canvas.drawPath(Path().apply { moveTo(220f, 340f); quadTo(260f, 250f, 420f, 230f); quadTo(470f, 280f, 500f, 350f); lineTo(500f, 160f); lineTo(220f, 160f); close() }, hair)
        else canvas.drawRect(220f, 160f, 500f, 262f, hair)
        canvas.restore()
        val ink = paint(0xFF2A1D1A)
        canvas.drawCircle(312f, 344f, 13f, ink)
        canvas.drawCircle(408f, 344f, 13f, ink)
        val smile = Paint(ink).apply { style = Paint.Style.STROKE; strokeWidth = 10f; strokeCap = Paint.Cap.ROUND }
        canvas.drawArc(RectF(318f, 368f, 402f, 428f), 25f, 130f, false, smile)
        if (which == 2) { smile.strokeWidth = 8f; canvas.drawCircle(312f, 344f, 38f, smile); canvas.drawCircle(408f, 344f, 38f, smile); canvas.drawLine(350f, 344f, 370f, 344f, smile) }
    }
}
