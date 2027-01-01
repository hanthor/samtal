package dev.send.matrix

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface as Card
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import java.io.File
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlinx.coroutines.delay

/**
 * The zoom steps offered for a camera whose zoom runs from [lower] to [upper]: the widest it goes where that is wider
 * than normal, normal, and twice where it reaches that. Nothing is offered that the camera can't do.
 */
internal fun zoomChoices(lower: Float, upper: Float): List<Float> = listOfNotNull(lower.takeIf { it < 0.95f }, 1f, 2f.takeIf { upper >= 2f })

/** How far a picture from a sensor mounted at [sensor] degrees is turned to stand upright on a display turned [display] degrees. */
internal fun captureRotation(sensor: Int, display: Int, front: Boolean): Int = Math.floorMod(if (front) sensor + display else sensor - display, 360)

/**
 * Widest still the in-app camera takes for [quality]. Optimized photos are re-encoded to [CHAT_PHOTO_PX] before
 * sending, so capturing at full sensor size only to throw most of it away wastes the capture, the copy and the
 * write; 2560 keeps a quarter's headroom over what is sent, for the editor's crop. Original is the file as it is,
 * so it stays uncapped.
 */
internal fun captureWidest(quality: PhotoQuality): Int = if (quality == PhotoQuality.Optimized) 2560 else Int.MAX_VALUE

/**
 * The largest 4:3 size in [offered] (width to height) no wider than [widest], else the largest no wider than it,
 * else the smallest there is — the closest to the cap, never the largest past it. 640x480 when none is offered.
 */
internal fun fourByThreeSize(offered: List<Pair<Int, Int>>, widest: Int): Pair<Int, Int> {
    val all = offered.sortedByDescending { it.first.toLong() * it.second }
    return all.firstOrNull { it.first <= widest && it.first * 3 == it.second * 4 }
        ?: all.firstOrNull { it.first <= widest } ?: all.lastOrNull() ?: (640 to 480)
}

private fun zoomLabel(zoom: Float) = String.format(Locale.getDefault(), "%.1f", zoom)

/**
 * Messages' camera: full screen with zoom steps, a shutter, Photo and Video, and the way to the gallery underneath.
 * Built on the platform's Camera2; what it takes goes to [onCaptured] and is staged like any attachment.
 */
@Composable
internal fun InAppCamera(onCaptured: (SharedFile) -> Unit, onGallery: () -> Unit, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        CameraScreen(onCaptured, onGallery, onDismiss)
    }
}

@Composable
private fun CameraScreen(onCaptured: (SharedFile) -> Unit, onGallery: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val cameras = remember { cameraIds(context) }
    var front by rememberSaveable { mutableStateOf(false) }
    var video by rememberSaveable { mutableStateOf(false) }
    var zoom by remember(front) { mutableFloatStateOf(1f) }
    var recordingSince by remember { mutableLongStateOf(0L) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val captured by rememberUpdatedState(onCaptured)
    val cameraId = (if (front) cameras.second else cameras.first) ?: cameras.first ?: cameras.second
    val rig = remember(cameraId) {
        cameraId?.let { id ->
            runCatching { CameraRig(context, id, onFail = { error = str(R.string.the_camera_could_not_be_opened); busy = false; recordingSince = 0L }) }
                .onFailure { Log.w("Send", "The camera can't be read", it) }.getOrNull()
        }
    }
    DisposableEffect(rig) { onDispose { rig?.close() } }

    fun deliver(file: File, mimeType: String) = captured(SharedFile(file, file.name, mimeType))
    fun stopVideo() {
        recordingSince = 0L
        val file = rig?.finishRecording()
        if (file != null) deliver(file, "video/mp4") else error = str(R.string.the_video_could_not_be_recorded)
    }
    fun startVideo() {
        val camera = rig ?: return
        error = ""
        busy = true
        camera.record(newCameraFile(context, video = true), view.display?.rotation ?: Surface.ROTATION_0) { started ->
            busy = false
            if (started) recordingSince = SystemClock.elapsedRealtime() else error = str(R.string.the_video_could_not_be_recorded)
        }
    }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) error = str(R.string.microphone_access_is_needed_to_record_voice)
    }
    fun shutter() {
        val camera = rig ?: return
        error = ""
        when {
            recordingSince > 0L -> {
                stopVideo()
                if (error.isEmpty()) onDismiss()
            }
            video ->
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startVideo()
                else microphone.launch(Manifest.permission.RECORD_AUDIO)
            else -> {
                busy = true
                camera.takePhoto(newCameraFile(context), view.display?.rotation ?: Surface.ROTATION_0) { file ->
                    busy = false
                    if (file == null) error = str(R.string.the_photo_could_not_be_taken) else {
                        deliver(file, "image/jpeg")
                        onDismiss()
                    }
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().background(Color.Black).statusBarsPadding()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val portrait = LocalConfiguration.current.orientation != android.content.res.Configuration.ORIENTATION_LANDSCAPE
            if (rig != null) key(rig) {
                AndroidView(
                    factory = { viewContext ->
                        SurfaceView(viewContext).apply {
                            holder.setFixedSize(rig.previewSize.width, rig.previewSize.height)
                            holder.addCallback(object : SurfaceHolder.Callback {
                                override fun surfaceCreated(holder: SurfaceHolder) = Unit
                                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                                    // Only once the surface has the size the camera fills.
                                    if (width == rig.previewSize.width && height == rig.previewSize.height) rig.open(holder.surface)
                                }
                                override fun surfaceDestroyed(holder: SurfaceHolder) {
                                    // Leaving Send ends a running video; what was filmed is kept.
                                    if (recordingSince > 0L) stopVideo()
                                    busy = false
                                    rig.close()
                                }
                            })
                        }
                    },
                    modifier = Modifier.align(Alignment.Center).aspectRatio(
                        rig.previewSize.run { if (portrait) height.toFloat() / width else width.toFloat() / height },
                        matchHeightConstraintsFirst = !portrait,
                    ),
                )
            }
            IconButton(onClick = onDismiss, modifier = Modifier.align(Alignment.TopStart).padding(8.dp).background(Color(0x99000000), CircleShape)) {
                Icon(Icons.Filled.Close, contentDescription = str(R.string.close), tint = Color.White)
            }
            Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                val problem = if (cameraId == null) str(R.string.the_camera_could_not_be_opened) else error
                if (problem.isNotEmpty()) Text(problem, color = Color.White, modifier = Modifier.padding(8.dp).background(Color(0xCC000000), RoundedCornerShape(12.dp)).padding(12.dp))
                if (recordingSince > 0L) RecordingTime(recordingSince)
                val choices = rig?.zoomRange?.let { zoomChoices(it.first, it.second) }.orEmpty()
                if (choices.size > 1) Row(
                    Modifier.padding(bottom = 16.dp).background(Color(0xCC202020), CircleShape).padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    choices.forEach { step ->
                        val chosen = abs(zoom - step) < 0.01f
                        val label = str(R.string.zoom_level, zoomLabel(step))
                        Box(
                            Modifier.size(48.dp).background(if (chosen) MaterialTheme.colorScheme.primaryContainer else Color(0xFF383838), CircleShape)
                                .selectable(chosen, role = Role.RadioButton) { zoom = step; rig?.zoom(step) }
                                .semantics { contentDescription = label },
                            contentAlignment = Alignment.Center,
                        ) { Text(zoomLabel(step), color = if (chosen) MaterialTheme.colorScheme.onPrimaryContainer else Color.White, style = MaterialTheme.typography.labelLarge) }
                    }
                }
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    val shutterLabel = str(if (recordingSince > 0L) R.string.stop_recording else if (video) R.string.start_recording else R.string.take_photo)
                    Box(
                        Modifier.size(80.dp).border(4.dp, Color.White, CircleShape)
                            .clickable(enabled = !busy && rig != null, role = Role.Button, onClick = ::shutter)
                            .semantics { contentDescription = shutterLabel },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.size(if (recordingSince > 0L) 28.dp else 62.dp)
                                .background(if (video) Color(0xFFD93025) else Color.White, if (recordingSince > 0L) RoundedCornerShape(6.dp) else CircleShape),
                        )
                    }
                    if (cameras.first != null && cameras.second != null && recordingSince == 0L) IconButton(
                        onClick = { error = ""; busy = false; front = !front },
                        modifier = Modifier.align(Alignment.CenterEnd).padding(end = 48.dp).size(56.dp).border(2.dp, Color.White, CircleShape),
                    ) { Icon(Icons.Filled.Cameraswitch, contentDescription = str(R.string.switch_camera), tint = Color.White) }
                }
                Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    listOf(false, true).forEach { isVideo ->
                        val chosen = video == isVideo
                        Box(
                            Modifier.heightIn(min = 40.dp)
                                .background(if (chosen) MaterialTheme.colorScheme.primaryContainer else Color(0x99000000), CircleShape)
                                .selectable(chosen, enabled = recordingSince == 0L, role = Role.Tab) { video = isVideo; error = "" }
                                .padding(horizontal = 24.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) { Text(str(if (isVideo) R.string.video else R.string.photo), color = if (chosen) MaterialTheme.colorScheme.onPrimaryContainer else Color.White) }
                    }
                }
            }
        }
        // Messages has a strip of recent pictures here; the system's picker shows them without Samtal reading the gallery.
        Card(
            onClick = onGallery,
            enabled = recordingSince == 0L,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        ) {
            Row(Modifier.navigationBarsPadding().padding(vertical = 20.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Image, contentDescription = null)
                Text(str(R.string.gallery), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 12.dp))
            }
        }
    }
}

@Composable
private fun RecordingTime(since: Long) {
    var seconds by remember { mutableLongStateOf(0L) }
    LaunchedEffect(since) {
        while (true) {
            seconds = (SystemClock.elapsedRealtime() - since) / 1000
            delay(250)
        }
    }
    Text(
        "%02d:%02d".format(seconds / 60, seconds % 60),
        color = Color.White,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(bottom = 12.dp).background(Color(0xFFD93025), CircleShape).padding(horizontal = 12.dp, vertical = 4.dp),
    )
}

/** The first camera facing away and the first facing the user, where the phone has them. */
private fun cameraIds(context: Context): Pair<String?, String?> = try {
    val manager = context.getSystemService(CameraManager::class.java)
    fun facing(wanted: Int) = manager.cameraIdList.firstOrNull { manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == wanted }
    facing(CameraCharacteristics.LENS_FACING_BACK) to facing(CameraCharacteristics.LENS_FACING_FRONT)
} catch (failure: Exception) {
    Log.w("Send", "The cameras can't be listed", failure)
    null to null
}

/**
 * One opened camera: a preview, a still photo, or a video with sound. The camera calls run on the main thread
 * (the taken JPEG is copied and written off it); every call the camera can refuse ends in [onFail] rather than a crash.
 */
private class CameraRig(private val context: Context, private val cameraId: String, private val onFail: () -> Unit) {
    private val manager = context.getSystemService(CameraManager::class.java)
    private val characteristics = manager.getCameraCharacteristics(cameraId)
    private val sizes = checkNotNull(characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP))
    private val front = characteristics.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
    private val sensor = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
    private val main = Handler(Looper.getMainLooper())
    private val executor = ContextCompat.getMainExecutor(context)

    val previewSize: Size = fourByThree(sizes.getOutputSizes(SurfaceHolder::class.java), 1440)
    // Read once, as the rig is made: the quality can't change while the camera is open.
    private val photoSize = fourByThree(sizes.getOutputSizes(ImageFormat.JPEG), captureWidest(SendSettings.get(context).photoQuality.value))
    private val videoSize = fourByThree(sizes.getOutputSizes(MediaRecorder::class.java), 1440)
    val zoomRange: Pair<Float, Float> = characteristics.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.let { it.lower to it.upper } ?: (1f to 1f)

    private var zoomRatio = 1f
    private var surface: Surface? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var recorder: MediaRecorder? = null
    private var recording: File? = null
    private var recorderRunning = false
    /** Counts closes, so that a camera or session arriving late is let go of. */
    private var generation = 0

    private fun fourByThree(offered: Array<Size>?, widest: Int): Size =
        fourByThreeSize(offered.orEmpty().map { it.width to it.height }, widest).let { Size(it.first, it.second) }

    @SuppressLint("MissingPermission") // The composer opens this only once CAMERA is granted.
    fun open(target: Surface) {
        close()
        surface = target
        val opening = generation
        guarded {
            manager.openCamera(cameraId, executor, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (opening != generation) return camera.close()
                    device = camera
                    preview()
                }
                override fun onDisconnected(camera: CameraDevice) = lost(camera)
                override fun onError(camera: CameraDevice, error: Int) = lost(camera)
                private fun lost(camera: CameraDevice) {
                    camera.close()
                    if (opening != generation) return
                    close()
                    onFail()
                }
            })
        }
    }

    fun close() {
        generation++
        releaseRecorder()?.delete()
        session = null
        device?.close()
        device = null
        reader?.close()
        reader = null
    }

    fun zoom(ratio: Float) {
        zoomRatio = ratio
        guarded { repeat() }
    }

    private fun preview() {
        reader?.close()
        val stills = ImageReader.newInstance(photoSize.width, photoSize.height, ImageFormat.JPEG, 2)
        reader = stills
        configure(listOfNotNull(surface, stills.surface)) { repeat() }
    }

    private fun configure(targets: List<Surface>, ready: () -> Unit) {
        val camera = device ?: return
        val configuring = generation
        session = null
        guarded {
            camera.createCaptureSession(
                SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR,
                    targets.map(::OutputConfiguration),
                    executor,
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(configured: CameraCaptureSession) {
                            if (configuring != generation) return
                            session = configured
                            guarded(ready)
                        }
                        override fun onConfigureFailed(failed: CameraCaptureSession) {
                            if (configuring == generation) onFail()
                        }
                    },
                ),
            )
        }
    }

    private fun request(template: Int, targets: List<Surface>, set: CaptureRequest.Builder.() -> Unit = {}): CaptureRequest? =
        device?.createCaptureRequest(template)?.run {
            targets.forEach(::addTarget)
            set(CaptureRequest.CONTROL_ZOOM_RATIO, zoomRatio)
            set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            set()
            build()
        }

    private fun repeat() {
        val running = session ?: return
        val film = recorder?.surface
        val request = request(if (film == null) CameraDevice.TEMPLATE_PREVIEW else CameraDevice.TEMPLATE_RECORD, listOfNotNull(surface, film)) ?: return
        running.setRepeatingRequest(request, null, main)
    }

    private fun degrees(displayRotation: Int) = captureRotation(sensor, displayRotation * 90, front)

    fun takePhoto(file: File, displayRotation: Int, done: (File?) -> Unit) {
        val running = session
        val stills = reader
        if (running == null || stills == null) {
            file.parentFile?.delete()
            return done(null)
        }
        stills.setOnImageAvailableListener({ source ->
            // Only the acquire runs on the main thread; copying the whole JPEG out of the image and
            // writing it happen off it, so a large photo can't stall the shutter's dismissal.
            val image = source.acquireNextImage()
            source.setOnImageAvailableListener(null, null)
            thread {
                val written = image != null && runCatching {
                    image.use { it.planes[0].buffer.let { buffer -> ByteArray(buffer.remaining()).also(buffer::get) } }
                        .also(file::writeBytes)
                }.isSuccess
                main.post { done(file.takeIf { written }) }
            }
        }, main)
        guarded {
            request(CameraDevice.TEMPLATE_STILL_CAPTURE, listOf(stills.surface)) { set(CaptureRequest.JPEG_ORIENTATION, degrees(displayRotation)) }
                ?.let { running.capture(it, null, main) }
        }
    }

    fun record(file: File, displayRotation: Int, started: (Boolean) -> Unit) {
        val preview = surface
        if (device == null || preview == null) return started(false)
        val film = MediaRecorder(context)
        try {
            film.setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
            film.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            film.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            film.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            film.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            film.setVideoSize(videoSize.width, videoSize.height)
            film.setVideoFrameRate(30)
            film.setVideoEncodingBitRate(6_000_000)
            film.setAudioEncodingBitRate(128_000)
            film.setAudioSamplingRate(48_000)
            film.setOrientationHint(degrees(displayRotation))
            film.setOutputFile(file)
            film.prepare()
        } catch (failure: Exception) {
            Log.w("Send", "Video can't be recorded", failure)
            film.release()
            file.delete()
            return started(false)
        }
        recorder = film
        recording = file
        configure(listOf(preview, film.surface)) {
            repeat()
            film.start()
            recorderRunning = true
            started(true)
        }
    }

    /** Ends the video and goes back to the preview; null when nothing usable was filmed. */
    fun finishRecording(): File? {
        val file = releaseRecorder()
        if (device != null) guarded { preview() }
        return file?.takeIf { it.length() > 0 }
    }

    /** The finished file, or null; a video that never got a frame is deleted. */
    private fun releaseRecorder(): File? {
        val film = recorder ?: return null
        val file = recording
        recorder = null
        recording = null
        val ran = recorderRunning
        recorderRunning = false
        runCatching { session?.stopRepeating() }
        val finished = ran && runCatching { film.stop() }.isSuccess
        film.release()
        if (!finished) file?.delete()
        return file.takeIf { finished }
    }

    private fun guarded(action: () -> Unit) {
        try {
            action()
        } catch (failure: Exception) {
            // Another app or a running call can take the camera at any moment.
            Log.w("Send", "The camera refused", failure)
            onFail()
        }
    }
}
