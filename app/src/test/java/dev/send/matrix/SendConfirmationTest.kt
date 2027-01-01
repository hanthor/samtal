package dev.send.matrix

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SendConfirmationTest {
    @Test
    fun aBusyQueueDrainingDoesNotConfirmThisSend() {
        val confirmation = SendConfirmation(expected = 1)
        // Already queued when we subscribed, replayed before arming.
        confirmation.onQueued("older-1")
        confirmation.onQueued("older-2")
        confirmation.arm()
        assertFalse(confirmation.onSent("older-1"))
        assertFalse(confirmation.onSent("older-2"))
        assertFalse(confirmation.isOurs("older-1"))
        confirmation.onQueued("ours")
        assertTrue(confirmation.isOurs("ours"))
        assertTrue(confirmation.onSent("ours"))
    }

    @Test
    fun everyPartOfTheSendMustGo() {
        val confirmation = SendConfirmation(expected = 3)
        confirmation.arm()
        confirmation.onQueued("file-1")
        confirmation.onQueued("file-2")
        confirmation.onQueued("text")
        assertFalse(confirmation.onSent("file-2"))
        assertFalse(confirmation.onSent("text"))
        // The same event reported twice is still one part.
        assertFalse(confirmation.onSent("text"))
        assertTrue(confirmation.onSent("file-1"))
    }

    @Test
    fun onlyOurOwnFailureIsOurs() {
        val confirmation = SendConfirmation(expected = 1)
        confirmation.onQueued("wedged")
        confirmation.arm()
        confirmation.onQueued("ours")
        assertFalse(confirmation.isOurs("wedged"))
        assertFalse(confirmation.isOurs("someone-elses"))
        assertTrue(confirmation.isOurs("ours"))
    }

    @Test
    fun aSendThatFailsBeforeItIsQueuedIsStillOurs() {
        // Answering in a conversation this account isn't in: the error arrives with no echo before it.
        val confirmation = SendConfirmation(expected = 1)
        confirmation.onQueued("older")
        confirmation.arm()
        assertFalse(confirmation.isOurs("older"))
        assertTrue(confirmation.isOurs("never-queued"))
        // And one that goes out without an echo being seen confirms the same way.
        val sent = SendConfirmation(expected = 1)
        sent.onQueued("older")
        sent.arm()
        assertFalse(sent.onSent("older"))
        assertTrue(sent.onSent("never-queued"))
    }

    @Test
    fun echoesBeyondTheSendAreNotClaimed() {
        val confirmation = SendConfirmation(expected = 1)
        confirmation.arm()
        confirmation.onQueued("ours")
        confirmation.onQueued("queued-just-after")
        assertFalse(confirmation.isOurs("queued-just-after"))
        assertFalse(confirmation.onSent("queued-just-after"))
        assertTrue(confirmation.onSent("ours"))
    }
}
