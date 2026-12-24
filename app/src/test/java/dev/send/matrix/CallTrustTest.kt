package dev.send.matrix

import dev.send.matrix.calls.CallPhase
import dev.send.matrix.calls.CallScreenState
import dev.send.matrix.calls.RefusedCallKeys
import dev.send.matrix.calls.callsNeedVerification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.matrix.rtc.FfiEventEncryption
import org.matrix.rtc.FfiToDeviceMessageIn
import org.matrix.rustcomponents.sdk.VerificationState

class CallTrustTest {
    private fun key(confirmed: Boolean?, device: String = "PHONE", type: String = "io.element.call.encryption_keys") =
        FfiToDeviceMessageIn("@maya:example.org", type, "{}", FfiEventEncryption(encrypted = true, senderDeviceId = device, senderConfirmed = confirmed))

    @Test fun onlyAnUnverifiedSessionIsWarnedAbout() {
        assertTrue(callsNeedVerification(VerificationState.UNVERIFIED))
        assertFalse(callsNeedVerification(VerificationState.VERIFIED))
        assertFalse(callsNeedVerification(VerificationState.UNKNOWN))
    }

    @Test fun aKeyFromAnUnverifiedDeviceNamesItsOwnerUntilThatDeviceSendsAGoodOne() {
        val refused = RefusedCallKeys()
        refused.see(key(false, type = "org.example.other"))
        assertEquals(emptySet<String>(), refused.senders.value)
        refused.see(key(false))
        refused.see(key(true, device = "LAPTOP"))
        assertEquals(setOf("@maya:example.org"), refused.senders.value)
        refused.see(key(true))
        assertEquals(emptySet<String>(), refused.senders.value)
        refused.see(key(null))
        refused.clear()
        assertEquals(emptySet<String>(), refused.senders.value)
    }

    @Test fun aCallWithNoPicturesIsLaidOutAsAPhoneCall() {
        val voice = CallScreenState("Maya", phase = CallPhase.Connected)
        assertTrue(voice.phoneCall)
        assertTrue(voice.copy(phase = CallPhase.Calling).phoneCall)
        assertFalse(voice.copy(cameraOn = true).phoneCall)
        assertFalse(voice.copy(sharingScreen = true).phoneCall)
        assertFalse(voice.copy(video = true, phase = CallPhase.Calling).phoneCall)
        assertTrue(voice.copy(video = true).phoneCall)
    }
}
