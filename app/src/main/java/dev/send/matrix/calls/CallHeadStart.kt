package dev.send.matrix.calls

import android.os.SystemClock
import android.util.Log
import io.element.android.call.impl.rtc.MatrixRtcNative
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import org.matrix.rtc.FfiOpenIdToken
import org.matrix.rtc.MatrixBackend

/**
 * [backend] for the RTC core, with a head start: setting up a call takes the core a row of requests, each waiting for
 * the one before, and two of them have nothing to do with the call itself. They are asked ahead: which media servers the
 * homeserver names, when a conversation is opened ([prepare]), and the OpenID token that proves to such a server who is
 * calling, when a call is about to come ([expectCall]). What isn't there yet, or went wrong, is asked for as ever.
 */
internal class CallHeadStart(
    private val backend: MatrixBackend,
    private val scope: CoroutineScope,
    /** The core and WebRTC come as a large native library. */
    private val loadCore: () -> Unit = MatrixRtcNative::ensureInitialized,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) : MatrixBackend by backend {
    /** An answer, or one on its way; null when it [failed]. */
    private class Ahead<T>(val askedAt: Long) {
        lateinit var answer: Deferred<T?>
        @Volatile var failed = false
    }

    private val lock = Any()
    private var coreLoading = false
    private var transports: Ahead<String>? = null
    private var asking = false
    private var token: Ahead<FfiOpenIdToken>? = null

    /** Someone may call soon: they opened a conversation where they could. */
    fun prepare() {
        val load = synchronized(lock) { !coreLoading.also { coreLoading = true } }
        if (load) scope.launch(Dispatchers.IO) {
            try {
                loadCore()
            } catch (error: Throwable) {
                // The call tries again, and says so if it can't be done.
                Log.w(TAG, "The call core could not be loaded ahead", error)
            }
        }
        synchronized(lock) {
            val held = transports
            when {
                held == null || !held.isFresh(TRANSPORTS_KEPT_MS) -> transports = ask(backend::rtcTransports)
                // Good enough for a call right now, and renewed behind its back.
                !held.isFresh(TRANSPORTS_RENEWED_MS) && !asking -> {
                    asking = true
                    val renewed = ask(backend::rtcTransports)
                    scope.launch {
                        val names = renewed.answer.await()
                        synchronized(lock) {
                            asking = false
                            if (names != null) transports = renewed
                        }
                    }
                }
            }
        }
    }

    /** A call is being placed, or rings and may be answered. */
    fun expectCall() {
        prepare()
        synchronized(lock) { if (token?.isFresh(TOKEN_KEPT_MS) != true) token = ask(backend::openidToken) }
    }

    /** Nothing held is to be trusted: a call failed, and the homeserver may name other media servers by now. */
    fun forget() = synchronized(lock) {
        transports = null
        token = null
    }

    override suspend fun rtcTransports(): String {
        val held = synchronized(lock) { transports?.takeIf { it.isFresh(TRANSPORTS_KEPT_MS) } }
        // A server that names none may have been set up since.
        return held?.answer?.await()?.takeIf { it != NONE } ?: backend.rtcTransports()
    }

    /** Each token is used once: whoever reconnects gets a new one. */
    override suspend fun openidToken(): FfiOpenIdToken {
        val held = synchronized(lock) { token?.takeIf { it.isFresh(TOKEN_KEPT_MS) }.also { token = null } }
        val ready = held?.answer?.await()?.takeIf { now() - held.askedAt < it.expiresInSecs.toLong() * 1_000 - TOKEN_SPARE_MS }
        return ready ?: backend.openidToken()
    }

    private fun Ahead<*>.isFresh(keptMillis: Long) = !failed && now() - askedAt < keptMillis

    private fun <T : Any> ask(request: suspend () -> T): Ahead<T> = Ahead<T>(now()).apply {
        answer = scope.async {
            try {
                request()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.i(TAG, "Not ready ahead of the call", error)
                failed = true
                null
            }
        }
    }

    private companion object {
        const val TAG = "SendCalls"
        const val NONE = "[]"
        const val TRANSPORTS_KEPT_MS = 60 * 60_000L
        const val TRANSPORTS_RENEWED_MS = 10 * 60_000L
        const val TOKEN_KEPT_MS = 10 * 60_000L
        /** What the media server needs to check it, on a slow day. */
        const val TOKEN_SPARE_MS = 60_000L
    }
}
