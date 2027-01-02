package dev.send.matrix.calls

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.util.Rational
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import dev.send.matrix.AccountContext
import dev.send.matrix.AccountWindow
import dev.send.matrix.CallInProgress
import dev.send.matrix.LocalAvatarLoader
import dev.send.matrix.MainActivity
import dev.send.matrix.MatrixRepository
import dev.send.matrix.NativeMatrixCallSession
import dev.send.matrix.R
import dev.send.matrix.SendTheme
import dev.send.matrix.accountId
import dev.send.matrix.callEndNotice
import dev.send.matrix.matrixDirect
import dev.send.matrix.str
import dev.send.matrix.video
import dev.send.matrix.notifications.IncomingCalls
import dev.send.matrix.notifications.MessageNotifier
import io.element.android.call.api.ElementCallConnection
import io.element.android.call.api.ElementCallEndReason
import io.element.android.call.api.rtc.MatrixRtcScreenCaptureToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The call, in a task of its own as a phone's calls are: it stays over the lock screen, shrinks to a
 * picture-in-picture window while the user does something else (Send included), and closes when the call ends. The
 * call itself belongs to [NativeMatrixCallSession]; this is only its screen, and it may come and go.
 */
class CallActivity : ComponentActivity(), AccountWindow {
    /** The account in the call. */
    override var shownAccountId by mutableStateOf(dev.send.matrix.FIRST_ACCOUNT)
        private set
    private val repository get() = MatrixRepository.forAccount(this, shownAccountId)
    private var session by mutableStateOf<NativeMatrixCallSession?>(null)
    private var inPictureInPicture by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        // The call is dark in either theme.
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        addOnPictureInPictureModeChangedListener { info ->
            inPictureInPicture = info.isInPictureInPictureMode
            session?.controller?.setInPictureInPicture(info.isInPictureInPictureMode)
        }
        lifecycleScope.launch { connect(if (savedInstanceState == null) intent else null) }
        setContent { SendTheme { Call() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        lifecycleScope.launch { connect(intent) }
    }

    /** Attaches to the session's call, answering the ring in [intent] first (Answer on the lock screen). */
    private suspend fun connect(intent: Intent?) {
        try {
            val answer = intent?.takeIf { it.action == ACTION_ANSWER }?.getStringExtra(MessageNotifier.EXTRA_ROOM_ID)
            val named = (intent ?: this.intent).getStringExtra(MessageNotifier.EXTRA_ACCOUNT_ID)
            val account = named?.takeIf { answer != null } ?: CallInProgress.session.value?.accountId ?: named ?: applicationContext.accountId()
            if (account != shownAccountId) {
                visible(false)
                session = null
                shownAccountId = account
            }
            if (answer != null) {
                CallTimings.shared.begin("answer")
                IncomingCalls.stop(this, answer, end = null)
            }
            if (session == null) {
                if (!repository.restore()) return finish()
                session = repository.callSession()
            }
            if (answer != null) {
                session?.answer(answer, intent.getBooleanExtra(IncomingCalls.EXTRA_VIDEO, false))
                // Mostly running since the ring; the others' media keys come with it.
                repository.startSync()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w("SendCalls", "Couldn't open the call", error)
            finish()
        }
    }

    override fun onStart() {
        super.onStart()
        visible(true)
    }

    override fun onStop() {
        visible(false)
        super.onStop()
    }

    private fun visible(visible: Boolean) {
        session?.screenVisible?.value = visible
    }

    // The room flow's initial value is read once so the first frame already names the call; every
    // change after that arrives through the flow.
    @SuppressLint("StateFlowValueCalledInComposition")
    @androidx.compose.runtime.Composable
    private fun Call() {
        val session = session
        val call = session?.controller?.state?.collectAsState()?.value
        val starting = session?.starting?.collectAsState()?.value
        // The list comes with Element Call's native core, which the call has loaded by the time it is connected.
        val joined = call?.connection == ElementCallConnection.Connected
        val reactions = remember(session, joined) { if (joined) session?.controller?.reactionCatalogue.orEmpty() else emptyList() }
        val flying = remember { mutableStateListOf<FlyingReaction>() }
        LaunchedEffect(session) {
            session?.controller?.reactions?.collect { reaction ->
                val from = session.controller.state.value
                val name = if (reaction.memberId == from?.ownTile?.id?.memberId) str(R.string.you)
                else from?.roomMembers?.get(reaction.userId)?.displayName ?: reaction.userId.value.removePrefix("@").substringBefore(':')
                flying += FlyingReaction(reaction.id, reaction.emoji, name)
            }
        }
        val verification by repository.verificationState.collectAsState()
        val refused = session?.refusedKeys?.collectAsState()?.value.orEmpty()
        val roomId = call?.callData?.roomId?.value ?: starting?.roomId
        // Only this call's room, and only what the screen shows of it: the whole list is republished
        // whenever any of thousands of rooms changes, and collecting it redrew the call (and rebuilt
        // its state) on every publish for the length of the call.
        val room by remember(repository, roomId) {
            repository.joinedRooms
                .map { rooms -> rooms.firstOrNull { it.id == roomId } }
                .distinctUntilChanged { old, new ->
                    old?.id == new?.id && old?.name == new?.name && old?.avatarUrl == new?.avatarUrl && old?.matrixDirect == new?.matrixDirect
                }
                // The scan through thousands of rooms isn't main-thread work either.
                .flowOn(Dispatchers.Default)
        }.collectAsState(initial = repository.joinedRooms.value.firstOrNull { it.id == roomId })
        var last by remember { mutableStateOf<CallScreenState?>(null) }
        var outcome by remember { mutableStateOf<String?>(null) }
        var calledRoomId by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(session) { session?.notices?.collect { outcome = it } }
        val reactionEmoji = remember(reactions) { reactions.map { it.emoji } }
        val current = remember(call, starting, room, reactionEmoji, refused) {
            when {
                call != null -> callScreenState(call, room, reactionEmoji, refused)
                starting != null -> startingCallState(starting, room)
                else -> null
            }
        }
        LaunchedEffect(current) { if (current != null) last = current }
        LaunchedEffect(roomId) {
            if (roomId != null) {
                calledRoomId = roomId
                outcome = null
            }
        }
        // Like a voicemail: offered while it still rings, and once more when nobody picked up.
        val ringingOut = current != null && current.direct && current.phase == CallPhase.Calling
        var rangLong by remember { mutableStateOf(false) }
        LaunchedEffect(ringingOut) {
            rangLong = false
            if (ringingOut) {
                delay(MESSAGE_OFFER_MS)
                rangLong = true
            }
        }
        val unanswered = current == null && last?.direct == true && outcome == callEndNotice(ElementCallEndReason.UNANSWERED) && !inPictureInPicture
        LaunchedEffect(session) { if (session != null) visible(lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) }

        // The call is over (or there was none): say so for a moment, then leave.
        LaunchedEffect(session, current == null, unanswered) {
            if (session != null && current == null) {
                delay(if (unanswered) UNANSWERED_SHOWN_MS else if (last != null) ENDED_SHOWN_MS else NO_CALL_GRACE_MS)
                finishAndRemoveTask()
            }
        }

        Permissions(session, call?.connection, video = call?.video == true, cameraAllowed = call?.isCameraPermissionGranted == true)
        val state = current?.copy(offersMessage = ringingOut && rangLong, deviceUnverified = callsNeedVerification(verification))
            ?: last?.copy(phase = CallPhase.Ended, failure = outcome, cameraOn = false, others = emptyList(), self = null, offersMessage = unanswered, deviceUnverified = false, unheard = emptyList()) ?: return
        LaunchedEffect(state.showsVideo, state.muted, state.ended) { updatePictureInPicture(state) }
        LaunchedEffect(state.video, state.showsVideo) {
            // Watching a call isn't touching the phone; a voice call may let the screen go dark.
            if (state.showsVideo) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        val camera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            session?.controller?.setCameraPermissionGranted(granted)
            if (granted) session?.controller?.setCameraEnabled(true)
        }
        val projection = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            result.data?.takeIf { result.resultCode == RESULT_OK }?.let { session?.controller?.setScreenShareEnabled(MatrixRtcScreenCaptureToken(it)) }
        }
        val controller = session?.controller
        CompositionLocalProvider(LocalAvatarLoader provides repository::avatarBitmap) {
            if (controller != null) CallTileReports(controller, state)
            CallScreen(
                state = state,
                pictureInPicture = inPictureInPicture,
                flying = flying,
                onLanded = flying::remove,
                actions = CallScreenActions(
                    onMute = { controller?.setMicrophoneMuted(it) },
                    onCamera = { on ->
                        when {
                            !on -> controller?.setCameraEnabled(false)
                            checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED -> {
                                controller?.setCameraPermissionGranted(true)
                                controller?.setCameraEnabled(true)
                            }
                            else -> camera.launch(Manifest.permission.CAMERA)
                        }
                    },
                    onSwitchCamera = { controller?.switchCamera() },
                    onAudioDevice = { controller?.selectAudioDevice(it) },
                    onShareScreen = { share ->
                        if (share) {
                            val manager = getSystemService(MediaProjectionManager::class.java)
                            projection.launch(manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForUserChoice()))
                        } else {
                            controller?.setScreenShareEnabled(null)
                        }
                    },
                    onReaction = { emoji -> reactions.firstOrNull { it.emoji == emoji }?.let { controller?.sendReaction(it) } },
                    onRaiseHand = { controller?.setHandRaised(it) },
                    onHangUp = { if (current == null) finishAndRemoveTask() else controller?.hangUp() ?: finish() },
                    onLeaveMessage = { calledRoomId?.let { leaveMessage(it, state.video) } },
                    onMinimize = ::minimize,
                    onMessages = { if (roomId != null) showConversation(roomId) },
                    onVerify = ::showVerification,
                ),
                video = { tile, modifier, fill -> if (controller != null) CallVideo(controller, tile, state.frontCamera, modifier, fill) },
            )
        }
    }

    @androidx.compose.runtime.Composable
    private fun Permissions(session: NativeMatrixCallSession?, connection: ElementCallConnection?, video: Boolean, cameraAllowed: Boolean) {
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
            val microphone = granted[Manifest.permission.RECORD_AUDIO] ?: true
            if (microphone) session?.controller?.setMicrophonePermissionGranted(true) else session?.microphoneRefused()
            granted[Manifest.permission.CAMERA]?.let { session?.controller?.setCameraPermissionGranted(it) }
        }
        // Permissions given earlier are passed on by the session itself.
        LaunchedEffect(connection == ElementCallConnection.RequestingPermission) {
            if (connection != ElementCallConnection.RequestingPermission) return@LaunchedEffect
            val missing = buildList {
                add(Manifest.permission.RECORD_AUDIO)
                if (video && !cameraAllowed) add(Manifest.permission.CAMERA)
            }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (Manifest.permission.RECORD_AUDIO in missing) launcher.launch(missing.toTypedArray())
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Android 12+ enters by itself on the home gesture (setAutoEnterEnabled); this covers opening another app from here.
        if (canShrink) runCatching { enterPictureInPictureMode(pictureInPictureParams) }
    }

    private var canShrink = false
    private var pictureInPictureParams: PictureInPictureParams = PictureInPictureParams.Builder().build()

    /** Opens the conversation in Send's own window, with the call going on beside it; asks to unlock first. */
    private fun showConversation(roomId: String) {
        whenUnlocked {
            startActivity(MessageNotifier.conversationIntent(this, roomId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            minimize()
        }
    }

    /** Opens the call account's Security page, where the session is verified, with the call going on beside it. */
    private fun showVerification() {
        val account = AccountContext(this, shownAccountId)
        whenUnlocked {
            startActivity(MainActivity.verifyIntent(account).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            minimize()
        }
    }

    private fun whenUnlocked(show: () -> Unit) {
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (!keyguard.isKeyguardLocked) return show()
        keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = show()
        })
    }

    /** Hangs up if it still rings, and opens the conversation where a voice or video message is recorded. */
    private fun leaveMessage(roomId: String, video: Boolean) {
        val account = AccountContext(this, shownAccountId)
        whenUnlocked {
            lifecycleScope.launch {
                session?.controller?.let { controller ->
                    controller.hangUp()
                    // The microphone and the camera are needed next.
                    withTimeoutOrNull(HANG_UP_MS) { controller.state.first { it == null } }
                }
                startActivity(MessageNotifier.conversationIntent(account, roomId).putExtra(MessageNotifier.EXTRA_LEAVE_MESSAGE, if (video) "video" else "voice").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                finishAndRemoveTask()
            }
        }
    }

    private fun minimize() {
        if (canShrink && runCatching { enterPictureInPictureMode(pictureInPictureParams) }.getOrDefault(false)) return
        // A voice call has nothing to look at: Send's own bar and the notification lead back to it.
        moveTaskToBack(true)
    }

    private fun updatePictureInPicture(state: CallScreenState) {
        canShrink = state.showsVideo && !state.ended && packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        fun action(icon: Int, title: String, name: String, code: Int) = RemoteAction(
            Icon.createWithResource(this, icon), title, title,
            PendingIntent.getBroadcast(
                this, code, Intent(this, CallActionReceiver::class.java).setAction(name),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        pictureInPictureParams = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(9, 16))
            .setAutoEnterEnabled(canShrink)
            .setSeamlessResizeEnabled(false)
            .setActions(
                listOf(
                    if (state.muted) action(R.drawable.ic_call_mic_off, str(R.string.unmute_microphone), CallActionReceiver.UNMUTE, 1)
                    else action(R.drawable.ic_call_mic, str(R.string.mute_microphone), CallActionReceiver.MUTE, 2),
                    action(R.drawable.ic_call_end, str(R.string.end_call), CallActionReceiver.HANG_UP, 3),
                ),
            )
            .build()
        runCatching { setPictureInPictureParams(pictureInPictureParams) }
    }

    companion object {
        private const val ACTION_ANSWER = "dev.send.matrix.action.ANSWER_HERE"
        private const val ENDED_SHOWN_MS = 1_200L
        /** Time to take up the offer of leaving a message. */
        private const val UNANSWERED_SHOWN_MS = 15_000L
        /** How long it rings before a message is offered instead. */
        private const val MESSAGE_OFFER_MS = 20_000L
        private const val HANG_UP_MS = 3_000L
        private const val NO_CALL_GRACE_MS = 3_000L

        /** Shows the running call. */
        fun intent(context: Context): Intent = Intent(context, CallActivity::class.java).putExtra(MessageNotifier.EXTRA_ACCOUNT_ID, context.accountId())

        fun pendingIntent(context: Context): PendingIntent =
            PendingIntent.getActivity(context, 0, intent(context), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        /** Answers the ring in [roomId] on this screen, without going through Send: works over the lock screen. */
        fun answerIntent(context: Context, roomId: String, video: Boolean): Intent = intent(context)
            .setAction(ACTION_ANSWER)
            .putExtra(MessageNotifier.EXTRA_ROOM_ID, roomId)
            .putExtra(IncomingCalls.EXTRA_VIDEO, video)
    }
}

/** The picture-in-picture window's buttons. */
class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val session = CallInProgress.session.value ?: return
        when (intent.action) {
            MUTE -> session.controller.setMicrophoneMuted(true)
            UNMUTE -> session.controller.setMicrophoneMuted(false)
            HANG_UP -> session.hangUp()
        }
    }

    companion object {
        const val MUTE = "dev.send.matrix.action.CALL_MUTE"
        const val UNMUTE = "dev.send.matrix.action.CALL_UNMUTE"
        const val HANG_UP = "dev.send.matrix.action.CALL_HANG_UP"
    }
}
