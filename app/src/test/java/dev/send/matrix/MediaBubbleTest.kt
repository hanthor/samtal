package dev.send.matrix

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class MediaBubbleTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun aGifBubbleLoadsItsPictureOnce() {
        // A GIF bubble plays through AnimatedOrStillImage, which loads the file itself. The
        // still preview beside it is never drawn, so it must not load the file a second
        // time (and decode a bubble-sized first frame into the preview cache).
        val gif = folder.newFile("party.gif").apply {
            writeBytes(Base64.getDecoder().decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7"))
        }
        val loads = mutableListOf<String>()
        val attachment = MatrixAttachment(
            kind = AttachmentKind.Image,
            filename = "party.gif",
            mimetype = "image/gif",
            sizeBytes = gif.length(),
            durationMillis = null,
            width = 720,
            height = 720,
            sourceJson = """{"url":"mxc://example.org/gif-once"}""",
            thumbnailSourceJson = null,
        )
        compose.setContent {
            SendTheme(ThemeChoice.Light) {
                AttachmentBubble(
                    messageId = "gif-once",
                    attachment = attachment,
                    isFromMe = true,
                    shape = RoundedCornerShape(20.dp),
                    loadMedia = { source, _ -> loads += source; gif },
                    playback = VoicePlayback(),
                    transcripts = null,
                    onLongPress = {},
                )
            }
        }
        compose.waitForIdle()
        println("gif bubble: media loaded ${loads.size} time(s); a still preview would make it 2 and keep 720x720x4=${720 * 720 * 4}B in the preview cache")
        assertEquals(1, loads.size)
    }
}
