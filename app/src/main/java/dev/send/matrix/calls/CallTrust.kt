package dev.send.matrix.calls

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.matrix.rtc.FfiToDeviceMessageIn
import org.matrix.rustcomponents.sdk.VerificationState

/**
 * Whether calls from this session are broken: other clients throw away the media keys of a session its owner hasn't
 * verified, so nobody hears or sees it, while the call itself looks connected. Still unknown is not a warning.
 */
internal fun callsNeedVerification(state: VerificationState): Boolean = state == VerificationState.UNVERIFIED

/**
 * Whose media keys the RTC core refuses because their device isn't verified, so this phone can't decrypt them. The
 * core keeps that to itself; this applies the same test to the keys on their way in, and changes nothing about it.
 */
internal class RefusedCallKeys {
    private val refused = mutableSetOf<Pair<String, String?>>()
    private val _senders = MutableStateFlow<Set<String>>(emptySet())
    val senders: StateFlow<Set<String>> = _senders.asStateFlow()

    fun see(message: FfiToDeviceMessageIn) {
        if (!message.eventType.contains("encryption_key")) return
        val from = message.sender to message.encryption.senderDeviceId
        synchronized(refused) {
            if (message.encryption.senderConfirmed == true) refused -= from else refused += from
            _senders.update { refused.map { it.first }.toSet() }
        }
    }

    fun clear() = synchronized(refused) {
        refused.clear()
        _senders.value = emptySet()
    }
}
