package dev.send.matrix

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import androidx.annotation.StringRes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/** Settings → Swipe actions: what swiping a conversation row does in each direction. */
enum class SwipeAction(@StringRes private val labelRes: Int) {
    Archive(R.string.archive),
    Delete(R.string.trash),
    /** Toggles read / unread (Messages' "Mark as read or unread"). */
    MarkRead(R.string.mark_as_read_or_unread),
    /** Asks until when, and takes the conversation out of the list. */
    Snooze(R.string.snooze),
    None(R.string.off),
    ;

    val label: String get() = str(labelRes)
}

/** Both directions of the swipe-actions setting; [start] is a swipe from the leading edge (right, in LTR). */
data class SwipeActions(val start: SwipeAction = SwipeAction.Archive, val end: SwipeAction = SwipeAction.Archive)

/**
 * This device's app preferences (Settings): theme, in-conversation sounds, automatic link previews and swipe
 * actions. Kept in SharedPreferences; the flows let every screen follow a change at once.
 */
class SendSettings internal constructor(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    // The per-room sender picks live in their own file: there can be one per room, and in the
    // settings file every setting written dragged the whole map along with it.
    private val sendAsPrefs = context.applicationContext.getSharedPreferences(SEND_AS_PREFS, Context.MODE_PRIVATE)

    private val _theme = MutableStateFlow(
        prefs.getString(KEY_THEME, null)?.let { saved -> ThemeChoice.entries.firstOrNull { it.name == saved } } ?: ThemeChoice.System,
    )
    val theme: StateFlow<ThemeChoice> = _theme.asStateFlow()

    private val _wallpaperColors = MutableStateFlow(prefs.getBoolean(KEY_WALLPAPER_COLORS, true))
    /** Material You: the phone's own palette, made from its wallpaper, in place of Send's. */
    val wallpaperColors: StateFlow<Boolean> = _wallpaperColors.asStateFlow()

    fun setWallpaperColors(enabled: Boolean) {
        if (enabled == _wallpaperColors.value) return
        prefs.edit().putBoolean(KEY_WALLPAPER_COLORS, enabled).apply()
        _wallpaperColors.value = enabled
    }

    private val _networkMarks = MutableStateFlow(prefs.getBoolean(KEY_NETWORK_MARKS, true))
    /** The small mark of its network on a bridged conversation's picture. */
    val networkMarks: StateFlow<Boolean> = _networkMarks.asStateFlow()

    fun setNetworkMarks(enabled: Boolean) {
        if (enabled == _networkMarks.value) return
        prefs.edit().putBoolean(KEY_NETWORK_MARKS, enabled).apply()
        _networkMarks.value = enabled
    }

    private val loadedSenders = loadSenders(prefs, sendAsPrefs)
    /** The old copy is still in the settings file (its move could not be finished); see [loadSenders]. */
    private var sendersInSettings = loadedSenders.second
    private val _sendAs = MutableStateFlow(loadedSenders.first)
    /** The account picked last to write from, by room, for rooms that several accounts are in. */
    val sendAs: StateFlow<Map<String, String>> = _sendAs.asStateFlow()

    fun setSendAs(roomId: String, accountId: String) = keepSenders(_sendAs.value + (roomId to accountId))

    /** [accountId] was signed out. */
    fun forgetSender(accountId: String) = keepSenders(_sendAs.value.filterValues { it != accountId })

    private fun keepSenders(senders: Map<String, String>) {
        // The whole map is one blob; picking the same sender again writes nothing. A move
        // still to finish is retried even then.
        if (senders == _sendAs.value && !sendersInSettings) return
        // Written even when empty: "{}" in the new file is what says the move happened, so
        // an old copy left behind can never bring signed-out senders back.
        val json = org.json.JSONObject(senders).toString()
        if (sendersInSettings) {
            // On disk in its new home before the old copy goes, as in [loadSenders].
            if (sendAsPrefs.edit().putString(KEY_SEND_AS, json).commit()) {
                prefs.edit().remove(KEY_SEND_AS).apply()
                sendersInSettings = false
            }
        } else {
            sendAsPrefs.edit().putString(KEY_SEND_AS, json).apply()
        }
        _sendAs.value = senders
    }

    private val _sounds = MutableStateFlow(prefs.getBoolean(KEY_SOUNDS, true))
    /** Messages' "Hear outgoing and incoming message sounds" (in the open conversation). */
    val sounds: StateFlow<Boolean> = _sounds.asStateFlow()

    private val _linkPreviews = MutableStateFlow(prefs.getBoolean(KEY_LINK_PREVIEWS, true))
    /** Automatic previews: fetch homeserver URL previews for links in messages. */
    val linkPreviews: StateFlow<Boolean> = _linkPreviews.asStateFlow()

    private val _swipeActions = MutableStateFlow(
        SwipeActions(
            start = SwipeAction.entries.firstOrNull { it.name == prefs.getString(KEY_SWIPE_START, null) } ?: SwipeAction.Archive,
            end = SwipeAction.entries.firstOrNull { it.name == prefs.getString(KEY_SWIPE_END, null) } ?: SwipeAction.Archive,
        ),
    )
    /** Messages' Settings → Swipe actions. */
    val swipeActions: StateFlow<SwipeActions> = _swipeActions.asStateFlow()

    private val _pinchToZoom = MutableStateFlow(prefs.getBoolean(KEY_PINCH_TO_ZOOM, true))
    /** Messages' "Pinch to zoom conversation text". */
    val pinchToZoom: StateFlow<Boolean> = _pinchToZoom.asStateFlow()

    private val _textZoom = MutableStateFlow(prefs.getFloat(KEY_TEXT_ZOOM, 1f).coerceIn(TEXT_ZOOM_RANGE))
    /** The size pinched to, on top of the system's font size; the same in every conversation. */
    val textZoom: StateFlow<Float> = _textZoom.asStateFlow()

    private val _expressiveAnimations = MutableStateFlow(prefs.getBoolean(KEY_EXPRESSIVE, true))
    /** Messages' "Show expressive animations": full-screen effects for festive messages. */
    val expressiveAnimations: StateFlow<Boolean> = _expressiveAnimations.asStateFlow()

    private val _smartReplies = MutableStateFlow(prefs.getBoolean(KEY_SMART_REPLIES, true))
    /** Messages' "Smart reply": short answers offered over the composer, worked out on the device. */
    val smartReplies: StateFlow<Boolean> = _smartReplies.asStateFlow()

    fun setSmartReplies(enabled: Boolean) {
        if (enabled == _smartReplies.value) return
        prefs.edit().putBoolean(KEY_SMART_REPLIES, enabled).apply()
        _smartReplies.value = enabled
    }

    private val _smartReplySends = MutableStateFlow(prefs.getBoolean(KEY_SMART_REPLY_SENDS, false))
    /** A suggested reply goes out when picked; off, it goes into the composer to change first. */
    val smartReplySends: StateFlow<Boolean> = _smartReplySends.asStateFlow()

    fun setSmartReplySends(enabled: Boolean) {
        if (enabled == _smartReplySends.value) return
        prefs.edit().putBoolean(KEY_SMART_REPLY_SENDS, enabled).apply()
        _smartReplySends.value = enabled
    }

    private val _downloadOnMobile = MutableStateFlow(prefs.getBoolean(KEY_DOWNLOAD_MOBILE, true))
    /** Photos and videos in a conversation show by themselves over mobile data and other metered connections. */
    val downloadOnMobile: StateFlow<Boolean> = _downloadOnMobile.asStateFlow()

    fun setDownloadOnMobile(enabled: Boolean) {
        if (enabled == _downloadOnMobile.value) return
        prefs.edit().putBoolean(KEY_DOWNLOAD_MOBILE, enabled).apply()
        _downloadOnMobile.value = enabled
    }

    private val _downloadRoaming = MutableStateFlow(prefs.getBoolean(KEY_DOWNLOAD_ROAMING, false))
    /** The same while roaming. */
    val downloadRoaming: StateFlow<Boolean> = _downloadRoaming.asStateFlow()

    fun setDownloadRoaming(enabled: Boolean) {
        if (enabled == _downloadRoaming.value) return
        prefs.edit().putBoolean(KEY_DOWNLOAD_ROAMING, enabled).apply()
        _downloadRoaming.value = enabled
    }

    private val _previewsWifiOnly = MutableStateFlow(prefs.getBoolean(KEY_PREVIEWS_WIFI_ONLY, false))
    /** Link previews and street maps are fetched only over connections that aren't metered. */
    val previewsWifiOnly: StateFlow<Boolean> = _previewsWifiOnly.asStateFlow()

    fun setPreviewsWifiOnly(enabled: Boolean) {
        if (enabled == _previewsWifiOnly.value) return
        prefs.edit().putBoolean(KEY_PREVIEWS_WIFI_ONLY, enabled).apply()
        _previewsWifiOnly.value = enabled
    }

    private val _transcripts = MutableStateFlow(prefs.getBoolean(KEY_TRANSCRIPTS, true))
    /** Transcripts are offered under voice messages. */
    val transcripts: StateFlow<Boolean> = _transcripts.asStateFlow()

    fun setTranscripts(enabled: Boolean) {
        if (enabled == _transcripts.value) return
        prefs.edit().putBoolean(KEY_TRANSCRIPTS, enabled).apply()
        _transcripts.value = enabled
    }

    private val _streetMaps = MutableStateFlow(prefs.getBoolean(KEY_STREET_MAPS, true))
    /** Shared places show on street maps, which come from a map service; off, on a drawn sketch. */
    val streetMaps: StateFlow<Boolean> = _streetMaps.asStateFlow()

    fun setStreetMaps(enabled: Boolean) {
        if (enabled == _streetMaps.value) return
        prefs.edit().putBoolean(KEY_STREET_MAPS, enabled).apply()
        _streetMaps.value = enabled
    }

    private val _detailedLogs = MutableStateFlow(prefs.getBoolean(KEY_DETAILED_LOGS, false))
    /** Developer options: the Matrix SDK writes a detailed log on this device, from the next start of the app. */
    val detailedLogs: StateFlow<Boolean> = _detailedLogs.asStateFlow()

    fun setDetailedLogs(enabled: Boolean) {
        if (enabled == _detailedLogs.value) return
        prefs.edit().putBoolean(KEY_DETAILED_LOGS, enabled).apply()
        _detailedLogs.value = enabled
    }

    private val _readReceipts = MutableStateFlow(prefs.getBoolean(KEY_READ_RECEIPTS, true))
    /** Messages' "Send read receipts": others see how far you have read. */
    val readReceipts: StateFlow<Boolean> = _readReceipts.asStateFlow()

    fun setReadReceipts(enabled: Boolean) {
        if (enabled == _readReceipts.value) return
        prefs.edit().putBoolean(KEY_READ_RECEIPTS, enabled).apply()
        _readReceipts.value = enabled
    }

    private val _typingIndicators = MutableStateFlow(prefs.getBoolean(KEY_TYPING, true))
    /** Messages' "Show typing indicators": others see that you are typing. */
    val typingIndicators: StateFlow<Boolean> = _typingIndicators.asStateFlow()

    fun setTypingIndicators(enabled: Boolean) {
        if (enabled == _typingIndicators.value) return
        prefs.edit().putBoolean(KEY_TYPING, enabled).apply()
        _typingIndicators.value = enabled
    }

    private val _contactRows = MutableStateFlow(prefs.getBoolean(KEY_CONTACT_ROWS, false))
    /** "Message on Samtal" in the contacts app. Only [ContactRows] changes it, together with the rows. */
    val contactRows: StateFlow<Boolean> = _contactRows.asStateFlow()

    fun setContactRows(enabled: Boolean) {
        if (enabled == _contactRows.value) return
        prefs.edit().putBoolean(KEY_CONTACT_ROWS, enabled).apply()
        _contactRows.value = enabled
    }

    private val _contactRowsLost = MutableStateFlow(prefs.getBoolean(KEY_CONTACT_ROWS_LOST, false))
    /** [contactRows] went off because access to contacts was taken back, and nobody has been told yet. */
    val contactRowsLost: StateFlow<Boolean> = _contactRowsLost.asStateFlow()

    fun setContactRowsLost(lost: Boolean) {
        if (lost == _contactRowsLost.value) return
        prefs.edit().putBoolean(KEY_CONTACT_ROWS_LOST, lost).apply()
        _contactRowsLost.value = lost
    }

    private val _photoQuality = MutableStateFlow(PhotoQuality.entries.firstOrNull { it.name == prefs.getString(KEY_PHOTO_QUALITY, null) } ?: PhotoQuality.Optimized)
    /** Messages' photo quality: how photos go out. */
    val photoQuality: StateFlow<PhotoQuality> = _photoQuality.asStateFlow()

    fun setPhotoQuality(quality: PhotoQuality) {
        if (quality == _photoQuality.value) return
        prefs.edit().putString(KEY_PHOTO_QUALITY, quality.name).apply()
        _photoQuality.value = quality
    }

    private val _undoSendSeconds = MutableStateFlow(prefs.getInt(KEY_UNDO_SEND, 0))
    /** Undo send: how long a message waits, so that it can be taken back; 0 sends at once. */
    val undoSendSeconds: StateFlow<Int> = _undoSendSeconds.asStateFlow()

    fun setUndoSendSeconds(seconds: Int) {
        if (seconds == _undoSendSeconds.value) return
        prefs.edit().putInt(KEY_UNDO_SEND, seconds).apply()
        _undoSendSeconds.value = seconds
    }

    fun setPinchToZoom(enabled: Boolean) {
        if (enabled == _pinchToZoom.value) return
        prefs.edit().putBoolean(KEY_PINCH_TO_ZOOM, enabled).apply()
        _pinchToZoom.value = enabled
    }

    fun setTextZoom(zoom: Float) {
        if (zoom == _textZoom.value) return
        prefs.edit().putFloat(KEY_TEXT_ZOOM, zoom).apply()
        _textZoom.value = zoom
    }

    fun setExpressiveAnimations(enabled: Boolean) {
        if (enabled == _expressiveAnimations.value) return
        prefs.edit().putBoolean(KEY_EXPRESSIVE, enabled).apply()
        _expressiveAnimations.value = enabled
    }

    fun setSwipeActions(actions: SwipeActions) {
        if (actions == _swipeActions.value) return
        prefs.edit().putString(KEY_SWIPE_START, actions.start.name).putString(KEY_SWIPE_END, actions.end.name).apply()
        _swipeActions.value = actions
    }

    fun setTheme(choice: ThemeChoice) {
        if (choice == _theme.value) return
        prefs.edit().putString(KEY_THEME, choice.name).apply()
        _theme.value = choice
    }

    fun setSounds(enabled: Boolean) {
        if (enabled == _sounds.value) return
        prefs.edit().putBoolean(KEY_SOUNDS, enabled).apply()
        _sounds.value = enabled
    }

    fun setLinkPreviews(enabled: Boolean) {
        if (enabled == _linkPreviews.value) return
        prefs.edit().putBoolean(KEY_LINK_PREVIEWS, enabled).apply()
        _linkPreviews.value = enabled
    }

    companion object {
        private const val PREFS = "send_settings"
        private const val SEND_AS_PREFS = "send_as"
        private const val KEY_THEME = "theme"
        internal const val KEY_SEND_AS = "send_as"
        private const val KEY_WALLPAPER_COLORS = "wallpaper_colors"
        private const val KEY_NETWORK_MARKS = "network_marks"
        private const val KEY_SOUNDS = "conversation_sounds"
        private const val KEY_SWIPE_START = "swipe_start"
        private const val KEY_SWIPE_END = "swipe_end"
        private const val KEY_LINK_PREVIEWS = "link_previews"
        private const val KEY_PINCH_TO_ZOOM = "pinch_to_zoom"
        private const val KEY_TEXT_ZOOM = "text_zoom"
        private const val KEY_DETAILED_LOGS = "detailed_logs"
        private const val KEY_STREET_MAPS = "street_maps"
        private const val KEY_SMART_REPLIES = "smart_replies"
        private const val KEY_SMART_REPLY_SENDS = "smart_reply_sends"
        private const val KEY_DOWNLOAD_MOBILE = "download_on_mobile"
        private const val KEY_DOWNLOAD_ROAMING = "download_roaming"
        private const val KEY_PREVIEWS_WIFI_ONLY = "previews_wifi_only"
        private const val KEY_TRANSCRIPTS = "voice_transcripts"
        private const val KEY_CONTACT_ROWS = "contact_rows"
        private const val KEY_CONTACT_ROWS_LOST = "contact_rows_lost"
        private const val KEY_PHOTO_QUALITY = "photo_quality"
        private const val KEY_UNDO_SEND = "undo_send_seconds"
        private const val KEY_READ_RECEIPTS = "read_receipts"
        private const val KEY_TYPING = "typing_indicators"
        private const val KEY_EXPRESSIVE = "expressive_animations"

        @Volatile private var instance: SendSettings? = null

        fun get(context: Context): SendSettings = instance ?: synchronized(this) {
            instance ?: SendSettings(context).also { instance = it }
        }
    }
}

/** The sender picks in [json], or null when it cannot be read. */
internal fun parseSenders(json: String?): Map<String, String>? = runCatching {
    org.json.JSONObject(json ?: return@runCatching emptyMap()).let { saved -> saved.keys().asSequence().associateWith(saved::getString) }
}.getOrNull()

/**
 * The sender picks, from their own file ([sendAsPrefs]) — moving them out of the settings
 * file ([settingsPrefs]), where they used to live, the first time. The new copy is committed
 * before the old one is dropped, so a process ending mid-move leaves both and the new one
 * wins next time; nothing is lost either way. A copy that cannot be read falls back to the
 * other, and an unreadable old copy is left where it is rather than thrown away. The second
 * value says that old copy is still there and the move is to be finished on the next change.
 */
internal fun loadSenders(settingsPrefs: SharedPreferences, sendAsPrefs: SharedPreferences): Pair<Map<String, String>, Boolean> {
    if (sendAsPrefs.contains(SendSettings.KEY_SEND_AS)) {
        parseSenders(sendAsPrefs.getString(SendSettings.KEY_SEND_AS, null))?.let { senders ->
            if (settingsPrefs.contains(SendSettings.KEY_SEND_AS)) settingsPrefs.edit().remove(SendSettings.KEY_SEND_AS).apply()
            return senders to false
        }
        // Unreadable in its new home: fall through to the old copy, if there is one.
    }
    val legacy = settingsPrefs.getString(SendSettings.KEY_SEND_AS, null) ?: return emptyMap<String, String>() to false
    val senders = parseSenders(legacy) ?: return emptyMap<String, String>() to true
    if (!sendAsPrefs.edit().putString(SendSettings.KEY_SEND_AS, org.json.JSONObject(senders).toString()).commit()) return senders to true
    settingsPrefs.edit().remove(SendSettings.KEY_SEND_AS).apply()
    return senders to false
}

/**
 * Plays [ConversationSounds] for the open conversation: "sent" when one of this account's messages finishes sending,
 * "received" when someone else's new message arrives. Messages already there when the conversation loaded, and
 * older history paged in later, stay silent.
 */
@androidx.compose.runtime.Composable
internal fun PlayConversationSounds(messages: List<MatrixMessage>, enabled: Boolean) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val baseline = androidx.compose.runtime.remember { java.util.concurrent.atomic.AtomicLong(-1L) }
    val counts = androidx.compose.runtime.remember { IntArray(2) { -1 } }
    androidx.compose.runtime.LaunchedEffect(messages) {
        if (messages.isEmpty()) return@LaunchedEffect
        if (baseline.get() < 0) baseline.set(messages.maxOf { it.timestampMillis })
        val since = baseline.get()
        val sent = messages.count { it.own && it.status == DeliveryStatus.Sent && it.call == null && it.timestampMillis > since }
        val received = messages.count { !it.own && it.call == null && !it.deleted && it.timestampMillis > since }
        if (enabled && counts[0] >= 0 && sent > counts[0]) ConversationSounds.play(context, ConversationSounds.Kind.Sent)
        if (enabled && counts[1] >= 0 && received > counts[1]) ConversationSounds.play(context, ConversationSounds.Kind.Received)
        counts[0] = sent
        counts[1] = received
    }
}

/**
 * Short in-conversation sounds for a message leaving (rising "pop") and one arriving (falling two-note chime), as
 * Messages plays them while a conversation is open. Synthesised once into static AudioTracks; silent while the
 * ringer is silent or on vibrate, like other sonification sounds.
 */
internal object ConversationSounds {
    enum class Kind { Sent, Received }

    private const val RATE = 44_100
    private val tracks = HashMap<Kind, AudioTrack>()
    /** Sounds played since start, by kind (read by tests). */
    internal val played = java.util.concurrent.ConcurrentHashMap<Kind, Int>()

    fun play(context: Context, kind: Kind) {
        val audio = context.getSystemService(AudioManager::class.java)
        if (audio != null && audio.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        runCatching {
            val track = synchronized(tracks) { tracks.getOrPut(kind) { build(kind) } }
            track.stop()
            track.reloadStaticData()
            track.play()
            played.merge(kind, 1) { old, added -> old + added }
        }.onFailure { android.util.Log.w("ConversationSounds", "Could not play $kind", it) }
    }

    private fun build(kind: Kind): AudioTrack {
        val samples = when (kind) {
            // 70 ms rising sweep.
            Kind.Sent -> tone(durationMs = 70) { t -> 660.0 + 660.0 * t }
            // Two short notes, high then lower.
            Kind.Received -> tone(durationMs = 80) { 1318.5 } + tone(durationMs = 110) { 987.8 }
        }
        val bytes = samples.size * 2
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(bytes)
            .build()
            .also { it.write(samples, 0, samples.size) }
    }

    /** A sine tone with a quick attack and exponential decay; [frequency] maps progress 0..1 to Hz. */
    private fun tone(durationMs: Int, frequency: (Double) -> Double): ShortArray {
        val count = RATE * durationMs / 1000
        var phase = 0.0
        return ShortArray(count) { index ->
            val t = index.toDouble() / count
            phase += 2 * PI * frequency(t) / RATE
            val envelope = minOf(1.0, index / (RATE * 0.004)) * exp(-4.0 * t)
            (sin(phase) * envelope * 0.35 * Short.MAX_VALUE).toInt().toShort()
        }
    }
}

/** How photos are sent. */
enum class PhotoQuality(@StringRes private val labelRes: Int, @StringRes private val summaryRes: Int) {
    Optimized(R.string.optimized_for_chat, R.string.smaller_and_faster_to_send_without_the),
    Original(R.string.original_quality, R.string.the_file_as_it_is_with_everything),
    ;

    val label: String get() = str(labelRes)
    val summary: String get() = str(summaryRes)
}
