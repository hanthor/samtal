package dev.send.matrix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** The timeline's reuse types: rows of one kind reuse each other, kinds apart don't. */
class MessageContentTypeTest {
    private fun message(
        attachment: MatrixAttachment? = null,
        call: CallEvent? = null,
        deleted: Boolean = false,
        poll: Poll? = null,
    ) = MatrixMessage(
        id = "\$1", sender = "@a:x", text = "hi", own = false, timestampMillis = 1, reactions = emptyList(),
        attachment = attachment, call = call, deleted = deleted, poll = poll,
    )

    private fun attachment(kind: AttachmentKind) = MatrixAttachment(
        kind = kind, filename = "f", mimetype = null, sizeBytes = null, sourceJson = "{}", thumbnailSourceJson = null,
        width = null, height = null, durationMillis = null,
    )

    @Test
    fun kindsAreApartAndSameKindsTogether() {
        assertEquals("text", messageContentType(message()))
        assertEquals(messageContentType(message()), messageContentType(message()))
        assertNotEquals(messageContentType(message()), messageContentType(message(deleted = true)))
        assertNotEquals(messageContentType(message()), messageContentType(message(call = CallEvent(video = false, outgoing = false))))
        assertNotEquals(
            messageContentType(message(attachment = attachment(AttachmentKind.Image))),
            messageContentType(message(attachment = attachment(AttachmentKind.Voice))),
        )
        assertEquals(
            messageContentType(message(attachment = attachment(AttachmentKind.Image))),
            messageContentType(message(attachment = attachment(AttachmentKind.Image))),
        )
    }
}
