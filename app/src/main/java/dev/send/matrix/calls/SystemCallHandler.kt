package dev.send.matrix.calls

import android.content.Context
import android.util.Log
import dev.send.matrix.AccountContext
import dev.send.matrix.MatrixRepository
import dev.send.matrix.R
import dev.send.matrix.notifications.IncomingCalls
import dev.send.matrix.str
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Carries out what the system asks of a call: a watch's Answer, a headset's hang-up button, a car's mute. */
internal class SystemCallHandler(private val context: Context) : SystemCallRequests {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private fun account(call: SystemCall) = AccountContext(context, call.accountId)

    override fun onAnswer(call: SystemCall) {
        val context = account(call)
        CallTimings.shared.begin("answer")
        IncomingCalls.stop(context, call.roomId, end = null)
        scope.launch {
            try {
                val repository = MatrixRepository.get(context)
                check(repository.restore()) { str(R.string.signed_out) }
                repository.callSession().answer(call.roomId, call.video)
                // The call runs without its screen where Android won't open it from here (answered on a watch, say).
                context.startActivity(CallActivity.intent(context).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                // Mostly running since the ring; the others' media keys come with it.
                repository.startSync()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("SendTelecom", "Couldn't answer the call", error)
                TelecomCalls.get(context).end(call.key, SystemCallEnd.Local)
            }
        }
    }

    override fun onDisconnect(call: SystemCall, ringing: Boolean) {
        val context = account(call)
        val ring = IncomingCalls.ringing.value[call.key]
        if (ringing && ring != null) {
            IncomingCalls.decline(context, call.roomId, ring.eventId)
        } else {
            scope.launch { MatrixRepository.get(context).runningCallSession()?.takeIf { it.activeRoomId == call.roomId }?.hangUp() }
        }
    }

    override fun onMuted(call: SystemCall, muted: Boolean) {
        scope.launch {
            MatrixRepository.get(account(call)).runningCallSession()?.takeIf { it.activeRoomId == call.roomId }?.controller?.setMicrophoneMuted(muted)
        }
    }
}
