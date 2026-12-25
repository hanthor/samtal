package dev.send.matrix

import android.graphics.BitmapFactory
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.send.matrix.notifications.NotificationRouter
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Photos as Beeper's Signal bridge sends them, through the real SDK, which can't read the ones without a hash. */
@RunWith(AndroidJUnit4::class)
class ZZBeeperFilesIntegrationTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val repository get() = MatrixRepository.get(context)
    private var bob: TestBob? = null

    @After
    fun closeBob() { bob?.close() }

    @Test
    fun photosInTheBridgesOwnEncryptionOpen() {
        composeRule.signInAsAliceIfNeeded()
        waitUntil("Alice's session", { "account=${repository.account.value}" }) { repository.account.value != null }
        val roomId = runBlocking { repository.createEncryptedGroup("Bridge photos", listOf(BOB)) }
        val bob = TestBob(context, "matrix-beeper-files-bob").also { bob = it; it.join(roomId) }
        composeRule.runOnUiThread { composeRule.activity.pendingConversation.value = roomId }
        fun state() = "visible=${NotificationRouter.visibleRoomId} messages=${repository.messages.value.map { "${it.text}/${it.attachment?.filename}/${it.unshown}" }}"
        composeRule.waitUntilShown("the conversation", ::state) { NotificationRouter.visibleRoomId == roomId }

        val url = bob.upload(Base64.getDecoder().decode(DATA))
        fun photo(name: String, hash: Boolean) = JSONObject().put("msgtype", "m.image").put("body", name)
            .put("info", JSONObject().put("mimetype", "image/png").put("w", 40).put("h", 30))
            .put("file", JSONObject().put("v", "com.beeper.floe.v1").put("url", url).put("floe_key", KEY).put("floe_header", HEADER).apply { if (hash) put("hashes", JSONObject().put("sha256", SHA256)) })
        for ((name, hash) in listOf("without-hash.png" to false, "with-hash.png" to true)) {
            runBlocking(Dispatchers.IO) { bob.room(roomId).sendRaw("m.room.message", photo(name, hash).toString()) }
            fun attachment() = repository.messages.value.firstNotNullOfOrNull { message -> message.attachment?.takeIf { it.filename == name } }
            composeRule.waitUntilShown("$name in Alice's conversation", ::state) { attachment() != null }
            val sent = checkNotNull(attachment())
            assertEquals(AttachmentKind.Image, sent.kind)
            val picture = runBlocking { BitmapFactory.decodeFile(repository.mediaFile(sent.sourceJson, sent.filename).path) }
            assertEquals(40 to 30, picture.width to picture.height)
        }
        composeRule.auditShot("bridge-photos")
    }

    private companion object {
        /** A blue PNG of 40 by 30, encrypted with the bridges' own code (mautrix-go 0.34.0). */
        const val KEY = "Nf9uL2GQ96d6R7b6ChtJ7/6rTeSFgc/i0MrfCK9ok8g"
        const val HEADER = "AAAAABAAAAAAIJqIWW7395AL0pkwWIuiEZYK+ONJwOaG1ReADgsCdOCb0EJYAFW3l5fe0amekzGX083EUIiAnBLtyn3w0KWXBE8"
        const val SHA256 = "9lPZK3OAhBStLQdaF9EUpHgnWgscit9GVV97bXxR+Mo"
        const val DATA = "AAAAhEgeA6nxqoWglnQDAle5KFGGK3QzTcN4eNHbKjxFfTgUN2P/vg07CP/lOiNwc4C7FqMdP3+URx+EGTgw67RiFo/OR07aKf9V6w+2hLhUPQmcHQrMzoyj28MrY7sLwab/4lqNelmcKU4YwEtaualpqn2LcfU0Y6b3cj+Ht+0FWlqg"
    }
}
