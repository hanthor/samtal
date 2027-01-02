package dev.send.matrix

import dev.send.matrix.notifications.logPerfStep
import dev.send.matrix.notifications.notificationText
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import java.net.URI
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import java.io.File
import java.time.Duration
import androidx.annotation.StringRes
import kotlinx.coroutines.yield
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import dev.send.matrix.notifications.IncomingCalls
import dev.send.matrix.notifications.MessageNotifier
import dev.send.matrix.notifications.NotificationRouter
import dev.send.matrix.notifications.PushRegistration
import uniffi.matrix_sdk_ui.TimelineReadReceiptTracking
import org.matrix.rustcomponents.sdk.TimelineFilter
import org.matrix.rustcomponents.sdk.TimelineConfiguration
import org.matrix.rustcomponents.sdk.DateDividerMode
import org.matrix.rustcomponents.sdk.HttpPusherData
import org.matrix.rustcomponents.sdk.NotificationClient
import org.matrix.rustcomponents.sdk.NotificationItem
import org.matrix.rustcomponents.sdk.NotificationProcessSetup
import org.matrix.rustcomponents.sdk.NotificationSettings
import org.matrix.rustcomponents.sdk.NotificationSettingsDelegate
import org.matrix.rustcomponents.sdk.NotificationStatus
import org.matrix.rustcomponents.sdk.PushFormat
import org.matrix.rustcomponents.sdk.PusherIdentifiers
import org.matrix.rustcomponents.sdk.PusherKind
import org.matrix.rustcomponents.sdk.ReceiptThread
import org.matrix.rustcomponents.sdk.RoomNotificationMode
import org.matrix.rustcomponents.sdk.OtherState
import org.matrix.rustcomponents.sdk.RtcCallIntent
import org.matrix.rustcomponents.sdk.RtcCallIntentConsensus
import org.matrix.rustcomponents.sdk.RtcTransport
import org.matrix.rustcomponents.sdk.PowerLevels
import org.matrix.rustcomponents.sdk.RoomSendQueueUpdate
import org.matrix.rustcomponents.sdk.SendQueueListener
import org.matrix.rustcomponents.sdk.SyncNotificationListener
import org.matrix.rustcomponents.sdk.BackupState
import org.matrix.rustcomponents.sdk.BackupStateListener
import org.matrix.rustcomponents.sdk.EnableRecoveryProgress
import org.matrix.rustcomponents.sdk.EnableRecoveryProgressListener
import org.matrix.rustcomponents.sdk.EncryptedMessage
import org.matrix.rustcomponents.sdk.Encryption
import org.matrix.rustcomponents.sdk.RecoveryState
import org.matrix.rustcomponents.sdk.RecoveryStateListener
import org.matrix.rustcomponents.sdk.SessionVerificationController
import org.matrix.rustcomponents.sdk.SessionVerificationControllerDelegate
import org.matrix.rustcomponents.sdk.SessionVerificationData
import org.matrix.rustcomponents.sdk.SessionVerificationRequestDetails
import org.matrix.rustcomponents.sdk.SendQueueRoomErrorListener
import org.matrix.rustcomponents.sdk.TaskHandle
import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineListener
import org.matrix.rustcomponents.sdk.VerificationState
import org.matrix.rustcomponents.sdk.VerificationStateListener
import uniffi.matrix_sdk_crypto.UtdCause
import org.matrix.rustcomponents.sdk.Client
import dev.send.matrix.notifications.ParsedNotification
import org.matrix.rustcomponents.sdk.RtcNotificationType
import org.matrix.rustcomponents.sdk.ClientBuilder
import org.matrix.rustcomponents.sdk.ClientException
import org.matrix.rustcomponents.sdk.ClientSessionDelegate
import org.matrix.rustcomponents.sdk.Session
import org.matrix.rustcomponents.sdk.SlidingSyncVersion
import org.matrix.rustcomponents.sdk.SlidingSyncVersionBuilder
import org.matrix.rustcomponents.sdk.MessageType
import org.matrix.rustcomponents.sdk.IgnoredUsersListener
import org.matrix.rustcomponents.sdk.Membership
import org.matrix.rustcomponents.sdk.MessageLikeEventContent
import org.matrix.rustcomponents.sdk.TimelineEventContent
import org.matrix.rustcomponents.sdk.GrantGeneratedQrLoginProgress
import org.matrix.rustcomponents.sdk.GrantGeneratedQrLoginProgressListener
import org.matrix.rustcomponents.sdk.QrCodeData
import org.matrix.rustcomponents.sdk.QrLoginProgress
import uniffi.matrix_sdk.QrCodeLoginSupport
import uniffi.matrix_sdk_crypto.QrCodeIntent
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.RoomListEntriesDynamicFilterKind
import org.matrix.rustcomponents.sdk.RoomListEntriesUpdate
import org.matrix.rustcomponents.sdk.SqliteStoreBuilder
import org.matrix.rustcomponents.sdk.SsoHandler
import org.matrix.rustcomponents.sdk.TextMessageContent
import org.matrix.rustcomponents.sdk.Timeline
import org.matrix.rustcomponents.sdk.TimelineFocus
import org.matrix.rustcomponents.sdk.CreateRoomParameters
import org.matrix.rustcomponents.sdk.RoomPreset
import org.matrix.rustcomponents.sdk.RoomVisibility
import org.matrix.rustcomponents.sdk.AudioInfo
import org.matrix.rustcomponents.sdk.EventOrTransactionId
import org.matrix.rustcomponents.sdk.EventSendState
import org.matrix.rustcomponents.sdk.FileInfo
import org.matrix.rustcomponents.sdk.ImageInfo
import org.matrix.rustcomponents.sdk.LatestEventValue
import org.matrix.rustcomponents.sdk.MediaSource
import org.matrix.rustcomponents.sdk.AccountManagementAction
import org.matrix.rustcomponents.sdk.MembershipState
import org.matrix.rustcomponents.sdk.ProfileListener
import org.matrix.rustcomponents.sdk.UserProfile
import uniffi.matrix_sdk.RoomMemberRole
import uniffi.ruma_events.StateEventType
import org.matrix.rustcomponents.sdk.BeaconInfoListener
import org.matrix.rustcomponents.sdk.BeaconInfoUpdate
import org.matrix.rustcomponents.sdk.LiveLocationShare
import org.matrix.rustcomponents.sdk.LiveLocationShareUpdate
import org.matrix.rustcomponents.sdk.LiveLocationsListener
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import org.matrix.rustcomponents.sdk.MsgLikeKind
import org.matrix.rustcomponents.sdk.EmbeddedEventDetails
import org.matrix.rustcomponents.sdk.EditedContent
import org.matrix.rustcomponents.sdk.ProfileDetails
import org.matrix.rustcomponents.sdk.contentWithoutRelationFromMessage
import org.matrix.rustcomponents.sdk.FormattedBody
import org.matrix.rustcomponents.sdk.Mentions
import org.matrix.rustcomponents.sdk.MessageFormat
import org.matrix.rustcomponents.sdk.ReceiptType
import org.matrix.rustcomponents.sdk.ThumbnailInfo
import org.matrix.rustcomponents.sdk.TimelineItemContent
import org.matrix.rustcomponents.sdk.UploadParameters
import org.matrix.rustcomponents.sdk.UploadSource
import org.matrix.rustcomponents.sdk.VideoInfo

/** A conversation in the Trash: when it went there, and whether it was already muted (Restore keeps that). */
data class TrashEntry(val trashedAtMillis: Long, val wasMuted: Boolean)

/** A starred message as listed on the conversation's Starred screen. */
data class StarredMessage(
    val eventId: String,
    val sender: String,
    val own: Boolean,
    /** Text or media summary ("Photo", …); null when the event can't be loaded or decrypted here. */
    val text: String?,
    val timestampMillis: Long?,
)

/** A tag or unread change made here, shown on the room until sync reports it (null fields are untouched). */
private data class PendingRoomFlags(
    val pinned: Boolean? = null,
    val archived: Boolean? = null,
    /** True: marked unread; false: read (flag cleared, unread count gone). */
    val unread: Boolean? = null,
    val sinceMillis: Long = 0L,
) {
    fun applyTo(room: MatrixRoom): MatrixRoom = room.copy(
        pinned = pinned ?: room.pinned,
        archived = archived ?: room.archived,
        markedUnread = unread ?: room.markedUnread,
        unreadCount = if (unread == false) 0 else room.unreadCount,
    )
}

enum class AttachmentKind { Image, Video, Audio, Voice, File, Sticker }

/**
 * One image of an MSC2545 image pack: a sticker, a GIF or an emote the user, a room or a pack room shares.
 * [sourceJson] is the SDK media source for its `mxc://` URL, loadable like any attachment.
 */
data class PackImage(
    val shortcode: String,
    /** Description sent as the sticker's body (its alt text). */
    val body: String,
    val url: String,
    val sourceJson: String,
    val mimetype: String?,
    val width: Int?,
    val height: Int?,
    val sizeBytes: Long?,
    /** Animated (GIF/animated WebP), shown under Messages' GIFs tab. */
    val animated: Boolean,
    /** Declared usable as a sticker (or with no usage declared: usable as anything). */
    val sticker: Boolean,
) {
    /** Keyed by URL so a pack shared through several rooms counts once. */
    val key: String get() = url
}

/** An MSC2545 image pack: the user's own, a room's, or one the user enabled from another room. */
data class ImagePack(val id: String, val name: String, val images: List<PackImage>)

/** Media carried by an m.image / m.video / m.audio / m.file / m.sticker event. Sources are kept as SDK JSON so the model stays a plain value. */
data class MatrixAttachment(
    val kind: AttachmentKind,
    val filename: String,
    val mimetype: String?,
    val sizeBytes: Long?,
    val durationMillis: Long?,
    val width: Int?,
    val height: Int?,
    val sourceJson: String,
    val thumbnailSourceJson: String?,
    /** Voice waveform normalised to 0..1 (empty when the sender did not include one). */
    val waveform: List<Float> = emptyList(),
)

/** How often the account on screen re-reads its chat settings from the store sync fills. */
internal const val CHAT_SETTINGS_FOLLOW_MS = 10_000L

/** The longest an account that isn't on screen waits between those readings while nothing changes. */
internal const val CHAT_SETTINGS_FOLLOW_MAX_MS = 120_000L

/**
 * Wait before the next chat-settings reading, given the [previousMs] wait. On screen it never grows: what another
 * device changed shows within [CHAT_SETTINGS_FOLLOW_MS], as before. Off screen it doubles while nothing changes,
 * up to [CHAT_SETTINGS_FOLLOW_MAX_MS], and a change (or a failed reading) starts it over.
 */
internal fun chatSettingsFollowDelay(previousMs: Long, changed: Boolean, onScreen: Boolean): Long = when {
    onScreen || changed -> CHAT_SETTINGS_FOLLOW_MS
    else -> (previousMs * 2).coerceIn(CHAT_SETTINGS_FOLLOW_MS, CHAT_SETTINGS_FOLLOW_MAX_MS)
}

enum class DeliveryStatus { Sending, Sent, Failed }

/** Why an encrypted message can't be shown yet, mapped from the SDK's unable-to-decrypt cause. */
enum class DecryptionFailure {
    /** The room key hasn't reached this device (or the SDK doesn't know why). */
    MissingKey,
    /** Sent before this account joined the conversation. */
    SentBeforeJoined,
    /** Older than this device, and this device isn't verified. */
    UnverifiedDevice,
    /** Older than this device, and key backup isn't enabled here. */
    BackupDisabled,
    /** The sender only shares keys with verified devices. */
    WithheldForUnverified,
    /** The sender deliberately withheld the key. */
    WithheldBySender,
    /** The sender's verified identity changed. */
    SenderIdentityChanged,
    /** Sent from a device its owner never verified. */
    InsecureSenderDevice,
}

/** A homeserver URL preview (OpenGraph) of a link in a message; [image] is the downloaded og:image, if any. */
data class LinkPreview(val url: String, val title: String?, val description: String?, val siteName: String?, val image: File?)

/**
 * Who read a message, from the receipts the SDK placed on it: everyone but this account and the
 * sender, whose own receipt is implicit and isn't a "read", by when they read it (0 where the
 * receipt carries no time). One pass over [receipts] into the map that is kept: filtering the map
 * and then mapping its values walked it twice and built a throwaway map between, for every message
 * converted, and most messages carry no receipts at all — those keep the shared empty map and
 * allocate nothing. [timestamp] reads a receipt's time; inline, so asking costs no lambda either.
 */
internal inline fun <V> readByOf(receipts: Map<String, V>, ownUserId: String?, sender: String, timestamp: (V) -> Long?): Map<String, Long> {
    if (receipts.isEmpty()) return emptyMap()
    val readBy = HashMap<String, Long>(receipts.size)
    for ((userId, receipt) in receipts) {
        if (userId != ownUserId && userId != sender) readBy[userId] = timestamp(receipt) ?: 0L
    }
    return if (readBy.isEmpty()) emptyMap() else readBy
}

data class MatrixMessage(
    val id: String,
    val sender: String,
    val text: String,
    val own: Boolean,
    val timestampMillis: Long,
    val reactions: List<String>,
    val attachment: MatrixAttachment? = null,
    /** Local echoes are [DeliveryStatus.Sending] until the homeserver acknowledges them; their [id] is then a transaction id. */
    val status: DeliveryStatus = DeliveryStatus.Sent,
    /** What the room's bridge last reported about passing an own message on; [status] only covers the homeserver. */
    val bridged: BridgeDelivery = BridgeDelivery.Unconfirmed,
    /** Set when the event is still encrypted for this device; [text] is empty then. */
    val decryptionFailure: DecryptionFailure? = null,
    /** Set for a MatrixRTC call notification, which renders as a call row rather than a bubble. */
    val call: CallEvent? = null,
    /** The sender's display name in this room, when the SDK has their profile. */
    val senderName: String? = null,
    /** The sender's picture in this room (`mxc://`), shown beside their messages in groups. */
    val senderAvatarUrl: String? = null,
    /** Set when this message replies to another one. */
    val replyTo: ReplyQuote? = null,
    /** The thread under this message, when it has one; its replies aren't among the conversation's own messages. */
    val thread: MessageThread? = null,
    /** The text was replaced by an edit (`m.replace`). */
    val edited: Boolean = false,
    /** Redacted ("deleted for everyone"); [text] and [attachment] are empty then. */
    val deleted: Boolean = false,
    /** The SDK allows this account to edit the message (own text messages). */
    val editable: Boolean = false,
    /** Other people's read receipts that sit on this event: user ID → receipt time in ms (0 when unknown). */
    val readBy: Map<String, Long> = emptyMap(),
    /**
     * Stable timeline identity (the SDK's unique item ID): unlike [id] it survives the local echo becoming the
     * remote event, so list rows keep their state and don't replay entry animations.
     */
    val key: String = id,
    /** Who left each reaction in [reactions], by emoji: Matrix IDs, first reaction first. */
    val reactionSenders: Map<String, List<String>> = emptyMap(),
    /** How parts of [text] look. */
    val spans: List<TextSpan> = emptyList(),
    /** Links in [text] that lead elsewhere than it says there. */
    val links: List<TextLink> = emptyList(),
    /** The message as it was typed, when [text] is that without its markup; an edit starts from it. */
    val typed: String? = null,
    /** Names in [text] that mention someone, shown bold. */
    val mentions: List<String> = emptyList(),
    /** One of them is this account. */
    val mentionsMe: Boolean = false,
    /** Set for a shared location (`m.location`). */
    val location: SharedLocation? = null,
    /** Set for a live location: [location] is then the latest place, null until the first one arrives. */
    val live: LiveLocationMessage? = null,
    /** Set for a poll; [text] is then its question. */
    val poll: Poll? = null,
    /** Says what this is when Send can't show it, or not all of it ([unshownLine]). */
    val unshown: String? = null,
    /** Whom a bridge passed this on for, when that isn't [sender]; [senderName] and the picture are theirs then. */
    val relayedFrom: String? = null,
    /** The previews of links it was sent with; null when it says nothing about them, empty when there are none. */
    val sentPreviews: List<SentLinkPreview>? = null,
    /** Set for media that can't be opened as often as one likes; [attachment] is null then. */
    val viewOnce: ViewOnceMedia? = null,
    /** How many times [viewOnce] can still be opened, when the bridge has said so since. */
    val viewsLeft: Int? = null,
    /** Media the bridge can fetch from its network when asked. */
    val unfetched: UnfetchedMedia? = null,
    /** What is said in a voice message, when the bridge knows. */
    val transcript: String? = null,
)

/** The signed-in Matrix account and this device's session. */
data class AccountInfo(val userId: String, val deviceId: String)

/** This account's profile as others see it. */
data class OwnProfile(val displayName: String?, val avatarUrl: String?)

/** A conversation's notification level (Details → Notifications): the room's push rule. */
enum class NotificationLevel(@StringRes private val labelRes: Int) {
    All(R.string.all_messages),
    Mentions(R.string.mentions_only),
    Off(R.string.off),
    ;

    val label: String get() = str(labelRes)
}

internal fun RoomNotificationMode.toLevel(): NotificationLevel = when (this) {
    RoomNotificationMode.ALL_MESSAGES -> NotificationLevel.All
    RoomNotificationMode.MENTIONS_AND_KEYWORDS_ONLY -> NotificationLevel.Mentions
    RoomNotificationMode.MUTE -> NotificationLevel.Off
}

internal fun NotificationLevel.toMode(): RoomNotificationMode = when (this) {
    NotificationLevel.All -> RoomNotificationMode.ALL_MESSAGES
    NotificationLevel.Mentions -> RoomNotificationMode.MENTIONS_AND_KEYWORDS_ONLY
    NotificationLevel.Off -> RoomNotificationMode.MUTE
}

enum class PersonRole { Admin, Moderator, Member }

/** Someone in a conversation: joined, or invited and not yet joined. */
data class RoomPerson(
    val userId: String,
    val displayName: String?,
    val avatarUrl: String?,
    val invited: Boolean = false,
    val role: PersonRole = PersonRole.Member,
    val isMe: Boolean = false,
    /** Theirs in the phone's contacts, which stands in for [displayName] here and is never sent. */
    val contactName: String? = null,
    /** How their bridge knows them (username, phone, email); empty for Matrix people. */
    val bridgeIdentifiers: List<String> = emptyList(),
) {
    val name: String get() = contactName ?: sentName
    /** What they are called in what is sent from here. */
    val sentName: String get() = displayName ?: userId
}

/** Cross-signing state of the other person in a DM, as this device's crypto store sees it. */
enum class IdentityState {
    /** Verified by this account. */
    Verified,
    /** Has a cross-signing identity this account hasn't verified. */
    NotVerified,
    /** Was verified, and their identity changed since. */
    Changed,
    /** No cross-signing identity known. */
    Unknown,
}

/** Conversation details: what the page shows and which edits the room's power levels allow this account. */
data class RoomDetails(
    val roomId: String,
    val name: String,
    val topic: String?,
    val avatarUrl: String?,
    val direct: Boolean,
    val encrypted: Boolean,
    val people: List<RoomPerson>,
    val notifications: NotificationLevel,
    val canInvite: Boolean,
    val canRename: Boolean,
    val canSetTopic: Boolean,
    val canSetAvatar: Boolean,
    val dmUserId: String?,
    val dmIdentity: IdentityState?,
    /** The network a bridge brings it from; its bot isn't among [people]. */
    val bridge: BridgedNetwork? = null,
    /** [direct] only because its bridge says so. */
    val directByBridge: Boolean = false,
    /** Whether [name] is the conversation's own, not made of the names of who is in it. */
    val hasOwnName: Boolean = true,
)

/** A chat of two to Matrix itself, not only to its bridge; only such a one offers what needs the other person there. */
internal val MatrixRoom.matrixDirect get() = direct && !directByBridge

/** Which of several chats with one person comes first: one Matrix calls direct before a bridge's word, then the latest. */
internal val CHAT_WITH_ORDER = compareBy<MatrixRoom> { it.directByBridge }.thenByDescending { it.lastTimestampMillis ?: 0L }

data class VerificationEmoji(val symbol: String, val description: String)

/** Progress of the SAS (emoji) device verification driven by the SDK's SessionVerificationController. */
sealed interface VerificationFlow {
    data object Idle : VerificationFlow
    /** This device asked the user's other sessions to verify it. */
    data object Requesting : VerificationFlow
    /** Another session asked to verify; waiting for the user to accept or decline. */
    data class Incoming(val userId: String, val deviceId: String, val deviceName: String?) : VerificationFlow
    /** Request accepted here; waiting for the other session to start the emoji comparison. */
    data object Accepted : VerificationFlow
    /** SAS started; waiting for the key exchange that produces the emoji. */
    data object Starting : VerificationFlow
    data class Emojis(val emojis: List<VerificationEmoji>) : VerificationFlow
    data class Decimals(val values: List<Int>) : VerificationFlow
    /** Confirmed here; waiting for the other session to confirm too. */
    data object Confirming : VerificationFlow
    data object Verified : VerificationFlow
    data class Cancelled(val reason: String?) : VerificationFlow
    data class Failed(val reason: String?) : VerificationFlow
}

private val VerificationFlow.inProgress: Boolean
    get() = when (this) {
        VerificationFlow.Idle, VerificationFlow.Verified, is VerificationFlow.Cancelled, is VerificationFlow.Failed -> false
        else -> true
    }

/** A finished voice recording ready for upload. */
data class VoiceRecording(
    val file: File,
    val durationMillis: Long,
    val waveform: List<Float>,
    /** An emoji chosen to go with it, sent as the voice message's caption. */
    val effect: String? = null,
)

/** One account: its session, conversations and everything kept for it. [get] is the account in view. */
class MatrixRepository(context: Context, internal val accountId: String = FIRST_ACCOUNT) {
    /** Files and preferences opened with it are this account's own; see [AccountContext]. */
    internal val accountContext: Context = AccountContext(context, accountId)
    private val appContext = accountContext
    private val repositoryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    /**
     * Where room conversions run: [CONVERSION_AT_ONCE] wide, off [repositoryScope]. That scope stays
     * one thread wide — the ordering of everything else on it depends on that — but a conversion
     * blocks in the SDK's FFI calls, so on the repository thread the eight-at-a-time chunks of
     * [convertInSteps] serialised and held up every diff, refresh and member fetch queued behind
     * them. Only conversions move here; the lists they fill, the locks around them and the order
     * they are shown in stay on the repository thread, and this cap is shared by every batch of
     * this account at once, so the room list and a refresh together still convert no wider than
     * one batch was always meant to. Whether they truly overlap is what [ConversionProbe] logs.
     */
    private val conversionDispatcher = Dispatchers.IO.limitedParallelism(CONVERSION_AT_ONCE)
    private val _callSession = MutableStateFlow<NativeMatrixCallSession?>(null)
    /** The call session once a call needed it; watching this never builds one, so list-only use pays nothing for calls. */
    internal val existingCallSession: StateFlow<NativeMatrixCallSession?> = _callSession.asStateFlow()
    private val callSession: NativeMatrixCallSession? get() = _callSession.value
    @Volatile private var client: Client? = null

    /**
     * This account's user ID, which never changes while a client lives, kept with the client it came from
     * ([CachedClientUserId]). Asked per conversation otherwise: converting 2,777 rooms was 2,777 FFI calls
     * for it, through [RoomMarkStore.current], for an answer that was the same every time. Whether the
     * account is Beeper's is remembered separately, when the client is taken on: see [beeperAccount].
     */
    private val clientUserId = CachedClientUserId<Client>()
    /** Guards sealed values against each other: a migration against a save of a newer one, and both against sign-out clearing them. */
    private val sealedLock = Any()
    /**
     * This account's Keystore wrapping key, loaded once rather than on every seal and unseal ([CachedWrappingKey]):
     * drafts, the widget's rows, the room marks and the thread reads all seal through here, the widget as often as
     * once a second in a burst, and each one used to reload the Keystore and ask it for the key again. The handle
     * is all that is kept — the key itself never leaves the Keystore — and it is forgotten wherever the key is
     * deleted or found invalid, so a signed-out account's key is never the one a later sign-in seals with.
     */
    private val wrappingKeyCache = CachedWrappingKey()
    /**
     * What each sealed value was last kept as, by hash ([SealedTexts]), so keeping the same text again — the
     * widget's rows unchanged through a burst, above all — seals and rewrites nothing. Forgotten with the values
     * themselves on sign-out, or the next sign-in's first save of the same text would be skipped into an empty file.
     */
    private val sealedTexts = SealedTexts()
    /**
     * Whether [client]'s account is Beeper's, remembered when the client is taken on: asking the client
     * (`homeserver()`) throws once it is destroyed, and room conversion can still be running then — that
     * crashed the sign-out test on main (#267). Cleared with the client, so a signed-out account is not Beeper's.
     */
    @Volatile private var beeperAccount = false
    /**
     * Built once per session and shared: [startSync] runs it, and the notification client (push / background
     * fetches) uses it for its single-process setup even when it isn't running. [syncStarted] tells the two apart.
     */
    @Volatile private var syncService: org.matrix.rustcomponents.sdk.SyncService? = null
    @Volatile private var syncStarted = false
    @Volatile private var syncRestarts: SyncRestarts? = null
    private var syncStateHandle: org.matrix.rustcomponents.sdk.TaskHandle? = null
    private var networkCallback: android.net.ConnectivityManager.NetworkCallback? = null
    private val syncLock = Mutex()
    /** Serialises [restore] so a notification action, a worker and the activity never build two clients on one store. */
    private val restoreLock = Mutex()
    /**
     * What sign-in discovery last found, for five minutes ([DiscoveryCache]): the sign-in screen asks a
     * server how it signs people in, and signing in then used to resolve its well-known and read its
     * login details all over again before the login itself. Per account instance, which is the one
     * signing in; a recreated repository simply asks again, as before.
     */
    private val discoveryCache = DiscoveryCache()
    /** Security-status refreshes coalesced to one running plus one trailing ([CoalescedRefresh]). */
    private val securityRefresh = CoalescedRefresh()
    @Volatile private var notificationClient: NotificationClient? = null
    private val notificationClientLock = Mutex()
    @Volatile private var notificationSettings: NotificationSettings? = null
    private val notificationSettingsLock = Mutex()
    private val _mutedRoomIds = MutableStateFlow<Set<String>>(emptySet())
    /** Rooms whose user-defined push rule is MUTE (`NotificationSettings`); kept current by the settings delegate. */
    val mutedRoomIds: StateFlow<Set<String>> = _mutedRoomIds.asStateFlow()
    @Volatile private var roomListService: org.matrix.rustcomponents.sdk.RoomListService? = null
    private var roomList: org.matrix.rustcomponents.sdk.RoomList? = null
    private var roomEntriesResult: org.matrix.rustcomponents.sdk.RoomListEntriesWithDynamicAdaptersResult? = null
    private var roomEntriesController: org.matrix.rustcomponents.sdk.RoomListDynamicEntriesController? = null
    private var roomEntriesHandle: org.matrix.rustcomponents.sdk.TaskHandle? = null
    private var requestEntriesResult: org.matrix.rustcomponents.sdk.RoomListEntriesWithDynamicAdaptersResult? = null
    private var requestEntriesController: org.matrix.rustcomponents.sdk.RoomListDynamicEntriesController? = null
    private var requestEntriesHandle: org.matrix.rustcomponents.sdk.TaskHandle? = null
    private var roomListStateHandle: org.matrix.rustcomponents.sdk.TaskHandle? = null
    private var timelineHandle: org.matrix.rustcomponents.sdk.TaskHandle? = null

    /**
     * The open conversation's timeline, mirrored index for index with what each item converted to, so a change
     * converts the items it touched rather than the whole conversation again ([TimelineMirror]). Guarded by its
     * own monitor: the SDK calls back on its thread, [resend] looks its message up from another.
     */
    /** Marks a mirrored item not converted yet ([TimelineMirror]); shows nothing until it is. */
    private val pendingItem = ConvertedItem(null)
    private val timelineMirror = TimelineMirror(
        pending = pendingItem,
        convert = ::convertTimelineItem,
        affectsContextual = { old, new -> old?.callRelevant == true || new?.callRelevant == true },
        refreshContextual = ::refreshCallRows,
    )

    /** What the mirrored values were converted with; a change in any of them converts the whole list again. */
    private var convertedOwnUserId: String? = null
    private var convertedBot: String? = null
    private var convertedContacts: Map<String, AddressContact>? = null
    private var convertedLocales: String? = null
    private var conversionContextKnown = false
    private val _joinedRooms = MutableStateFlow<List<MatrixRoom>>(emptyList())
    val joinedRooms: StateFlow<List<MatrixRoom>> = _joinedRooms.asStateFlow()

    /**
     * How much of the conversation list is here yet ([conversationListLoad]): the list shows skeleton
     * rows, then rows with a loading footer, and only says it is empty or a search found nothing once
     * this is [ConversationListLoad.Ready]. Guarded by the [roomEntries] monitor, like the list itself.
     */
    private val _listLoad = MutableStateFlow(ConversationListLoad.Loading)
    internal val listLoad: StateFlow<ConversationListLoad> = _listLoad.asStateFlow()
    /** The room list has handed over something this session, even if it was nothing. */
    @Volatile private var listPublished = false
    /** The list stopped growing while more was expected; see [conversationListLoad]. */
    @Volatile private var listSettled = false
    private var listSettleJob: Job? = null
    private var listSettleForLoaded = -1
    @Volatile private var listBeganMs = 0L
    private val locallyCreatedRooms = mutableMapOf<String, MatrixRoom>()
    /**
     * Index-for-index mirror of the SDK room list. Diff batches apply one at a time (under [roomEntriesLock]);
     * [roomListGeneration] changes when a session's list is torn down so late batches are dropped.
     */
    private val roomEntries = mutableListOf<MatrixRoom>()
    private val roomEntriesLock = Mutex()
    private var roomListGeneration = 0
    private val joinedSpaces = JoinedSpaces(repositoryScope)
    /** The spaces this account joined, for filtering the conversations; they are no conversations themselves. */
    val spaces: StateFlow<List<JoinedSpace>> get() = joinedSpaces.spaces
    /** Labels and bridged networks, which the SDK's sync leaves out. */
    internal val roomMarks = RoomMarkStore(
        userId = { ownUserId() },
        api = ::clientApi,
        stream = ::clientStream,
        load = { loadSealed(KEY_ROOM_MARKS) },
        save = { saveSealed(KEY_ROOM_MARKS, it) },
        classic = { usesClassicSync() },
        beeper = { beeperAccount },
        mainSyncCaughtUp = { classicMainSyncCaughtUp() },
        changed = { renamed ->
            synchronized(roomEntries) { publishRooms(roomEntries.toList()) }
            refreshRooms(renamed)
            rebuildMessages()
            if (notificationSettings != null) refreshMutedRooms()
        },
    )
    init {
        // Spaces count towards the homeserver's room count; the list may only be complete once they are known.
        repositoryScope.launch {
            joinedSpaces.spaces.drop(1).collect { refreshListLoad() }
        }
        // The phone's contacts were read, or changed: bridged people may go by other names now.
        repositoryScope.launch {
            BridgedContacts.byAddress.drop(1).collect {
                refreshRooms(synchronized(roomEntries) { roomEntries.filter { it.bridge != null }.mapTo(HashSet()) { it.id } })
                rebuildMessages(always = true)
                shareContactNamesSoon()
            }
        }
        // A new iMessage chat may bring someone the contacts know. Nothing is looked at unless sharing is on.
        repositoryScope.launch {
            _joinedRooms.map { rooms -> rooms.count { it.bridge?.id?.contains("imessage") == true } }
                .distinctUntilChanged().collect { if (it > 0) shareContactNamesSoon() }
        }
    }
    /** Tag and unread changes sent from here that sync hasn't echoed back yet (guarded by the [roomEntries] monitor). */
    private val pendingRoomFlags = HashMap<String, PendingRoomFlags>()
    /** Conversations being left and forgotten, hidden until the SDK list drops them (guarded by [roomEntries]). */
    private val pendingRemovals = HashSet<String>()
    /** The last publish, where nothing was pending over it; see [PublishedRoomsCache]. Guarded by [roomEntries]. */
    private val publishedRooms = PublishedRoomsCache()
    @Volatile private var ignoredUsersHandle: TaskHandle? = null
    @Volatile private var sendQueueHandle: TaskHandle? = null
    /** Retries of the send queues after an error, and when a network returns; see [SendQueueRetries]. */
    @Volatile private var sendQueueRetries: SendQueueRetries? = null
    /** Guarded by the [roomEntries] monitor: the invitations as sync has them, and those being answered here. */
    private var requestEntries: List<MessageRequest> = emptyList()
    private val answeredRequests = mutableSetOf<String>()
    private val _messageRequests = MutableStateFlow<List<MessageRequest>>(emptyList())
    /** Invitations that wait for an answer, newest first; people blocked here may still be among them. */
    val messageRequests: StateFlow<List<MessageRequest>> = _messageRequests.asStateFlow()
    private val _ignoredUsers = MutableStateFlow<Set<String>>(emptySet())
    /** Users this account blocked (`m.ignored_user_list`); their DMs leave the conversation list. */
    val ignoredUsers: StateFlow<Set<String>> = _ignoredUsers.asStateFlow()
    private val _trashed = MutableStateFlow<Map<String, TrashEntry>>(emptyMap())
    /** Conversations in the Trash (account data [TRASH_EVENT_TYPE]), by room ID. */
    val trashed: StateFlow<Map<String, TrashEntry>> = _trashed.asStateFlow()
    /** Null until read in this process. */
    private val _chatSettings = MutableStateFlow<Map<String, ChatSettings>?>(null)
    /** Chat themes, timed mutes and snoozes by room ID (account data [CHAT_SETTINGS_EVENT_TYPE]). */
    val chatSettings: StateFlow<Map<String, ChatSettings>?> = _chatSettings.asStateFlow()
    private val chatSettingsLock = Mutex()
    /** When [chatSettings] was last read from the server, by [SystemClock.elapsedRealtime], and by which session. */
    @Volatile private var chatSettingsReadAt: Pair<Client, Long>? = null
    /** The store's copy when [chatSettings] were last read: once sync brings another, some device changed them. */
    private val trashLock = Mutex()
    private val _starredEvents = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    /** Starred messages per room, oldest star first, from the account data event [STARRED_EVENT_TYPE]. */
    val starredEvents: StateFlow<Map<String, List<String>>> = _starredEvents.asStateFlow()
    @Volatile private var ownProfileHandle: TaskHandle? = null
    private val _ownProfile = MutableStateFlow<OwnProfile?>(null)
    /** This account's display name and avatar (Settings → profile), kept current from the homeserver. */
    val ownProfile: StateFlow<OwnProfile?> = _ownProfile.asStateFlow()
    private val starredLock = Mutex()
    /** Which threads have been read. */
    internal val threadReads = ThreadReads(load = { loadSealed(KEY_THREADS) }, save = { saveSealed(KEY_THREADS, it) })
    /** The starred map this device last wrote and when, until sync brings it back into the store. */
    private var starredWrite: Pair<Map<String, List<String>>, Long>? = null
    private val _roomListServiceState = MutableStateFlow(org.matrix.rustcomponents.sdk.RoomListServiceState.INITIAL)
    val roomListServiceState: StateFlow<org.matrix.rustcomponents.sdk.RoomListServiceState> = _roomListServiceState.asStateFlow()
    private val _messages = MutableStateFlow<List<MatrixMessage>>(emptyList())
    val messages: StateFlow<List<MatrixMessage>> = _messages.asStateFlow()
    /** The open conversation's timeline (the one [messages] mirrors). */
    @Volatile private var observedTimeline: Timeline? = null
    /** Reply events whose quoted event was asked for with `fetchDetailsForEvent`, so each is fetched once. */
    private val replyDetailsRequested = java.util.Collections.synchronizedSet(HashSet<String>())
    @Volatile private var typingHandle: TaskHandle? = null
    /** Typing notices worth handing to the SDK; the composer asks on every keystroke. */
    private val typingNotices = TypingNotices(TYPING_REFRESH_MS) { now() }
    /**
     * Read receipts for the open conversation, coalesced ([CoalescedSends]): one arriving message after another
     * while it is watched would otherwise send a receipt and re-publish the whole conversation list for each.
     */
    private val readReceipts = CoalescedSends<String, Timeline>(RECEIPT_QUIET_MS, RECEIPT_MAX_WAIT_MS, { now() }) { roomId, timeline ->
        try {
            timeline.markAsRead(readReceipt())
            readUpToHere { timeline.markAsRead(ReceiptType.FULLY_READ) }
            client?.getRoom(roomId)?.use { room ->
                if (room.roomInfo().isMarkedUnread) room.setUnreadFlag(false)
            }
            // Only where the list still shows something to clear: a busy conversation watched on screen
            // sends a receipt every few seconds, and re-publishing the whole list for each, when it
            // already shows read, is the list put together again to say what it already says.
            val shown = _joinedRooms.value.firstOrNull { it.id == roomId }
            if (receiptRefreshNeeded(shown?.unreadCount, shown?.markedUnread == true)) refreshRoom(roomId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w(TAG, "Read receipt could not be sent", error)
        }
    }
    private val _typingUsers = MutableStateFlow<List<String>>(emptyList())
    /** Other people typing in the open conversation (display names, Matrix ID when unknown). */
    val typingUsers: StateFlow<List<String>> = _typingUsers.asStateFlow()

    // E2EE account state: SDK listeners feed these while a session is active; they reset on sign-out.
    @Volatile private var encryption: Encryption? = null
    @Volatile private var verificationController: SessionVerificationController? = null
    private val verificationControllerLock = Mutex()
    private val securityHandles = mutableListOf<TaskHandle>()
    @Volatile private var securityJob: Job? = null
    /** True when this device asked to be verified, so it is the side that starts the SAS exchange. */
    @Volatile private var outgoingVerification = false
    private val _account = MutableStateFlow<AccountInfo?>(null)
    val account: StateFlow<AccountInfo?> = _account.asStateFlow()
    private val _recoveryState = MutableStateFlow(RecoveryState.UNKNOWN)
    val recoveryState: StateFlow<RecoveryState> = _recoveryState.asStateFlow()
    private val _backupState = MutableStateFlow(BackupState.UNKNOWN)
    val backupState: StateFlow<BackupState> = _backupState.asStateFlow()
    private val _backupUploading = MutableStateFlow(false)
    /** A recovery setup's room keys are still uploading in the background; see [enableRecovery]. */
    val backupUploading: StateFlow<Boolean> = _backupUploading.asStateFlow()
    /** Server answers for a DM identity the crypto store doesn't hold; see [roomDetails]. */
    private val dmIdentityCache = ExpiringCache<String, IdentityState>(DM_IDENTITY_CACHE_MS, DM_IDENTITIES_CACHED)
    /** The last few rooms' details, briefly; see [roomDetails]. */
    private val roomDetailsCache = RoomDetailsCache(ROOM_DETAILS_CACHE_MS, ROOM_DETAILS_CACHED_ROOMS)
    private val roomDetailsFetches = SharedFetches<String, RoomDetails>()
    /** Bridge identifiers by person, asked for only when their card is opened; see [bridgeIdentifiersFor]. */
    private val bridgeIdentifierCache = ExpiringCache<String, List<String>>(BRIDGE_IDENTIFIER_CACHE_MS, BRIDGE_IDENTIFIERS_CACHED)
    private val bridgeIdentifierFetches = SharedFetches<String, List<String>?>()
    /** Who a verification request reaches, briefly; see [verificationHelpers]. */
    private val verificationHelpersCache = ExpiringCache<String, VerificationHelpers>(VERIFICATION_HELPERS_CACHE_MS, VERIFICATION_HELPERS_CACHED)
    private val _verificationState = MutableStateFlow(VerificationState.UNKNOWN)
    val verificationState: StateFlow<VerificationState> = _verificationState.asStateFlow()
    private val _hasDevicesToVerifyAgainst = MutableStateFlow(false)
    /** Whether another cross-signed session of this account exists that could verify this one. */
    val hasDevicesToVerifyAgainst: StateFlow<Boolean> = _hasDevicesToVerifyAgainst.asStateFlow()
    private val _verificationFlow = MutableStateFlow<VerificationFlow>(VerificationFlow.Idle)
    val verificationFlow: StateFlow<VerificationFlow> = _verificationFlow.asStateFlow()
    private val _verificationPeer = MutableStateFlow<String?>(null)
    /** Who [verificationFlow] is with: someone else's Matrix ID, or null for another session of this account. */
    val verificationPeer: StateFlow<String?> = _verificationPeer.asStateFlow()

    private val _drafts = MutableStateFlow<Map<String, String>>(emptyMap())
    /** Unsent text by room ID, kept encrypted on this device until it is sent or the account signs out. */
    val drafts: StateFlow<Map<String, String>> = _drafts.asStateFlow()
    @Volatile private var draftsLoaded = false
    private var draftsWrite: Job? = null

    /** The next cancel the SDK reports is of a request that a newer one takes the place of. */
    private val replacing = java.util.concurrent.atomic.AtomicBoolean(false)

    private suspend fun cancelQuietly(controller: SessionVerificationController) {
        replacing.set(true)
        try {
            controller.cancelVerification()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            replacing.set(false)
            android.util.Log.w(TAG, "The earlier request could not be cancelled", error)
        }
    }

    // Called on SDK threads; it only publishes state and hands follow-up SDK calls to the repository scope.
    private val verificationDelegate = object : SessionVerificationControllerDelegate {
        override fun didReceiveVerificationRequest(details: SessionVerificationRequestDetails) {
            val before = _verificationFlow.value
            if (before.inProgress && before !is VerificationFlow.Incoming) return
            repositoryScope.launch {
                try {
                    val controller = verificationController ?: return@launch
                    // Asked again: the request still waiting for an answer here is the old one.
                    if (_verificationFlow.value is VerificationFlow.Incoming) cancelQuietly(controller)
                    controller.acknowledgeVerificationRequest(details.senderProfile.userId, details.flowId)
                    outgoingVerification = false
                    _verificationPeer.value = details.senderProfile.userId.takeIf { it != ownUserId() }
                    _verificationFlow.value = VerificationFlow.Incoming(
                        userId = details.senderProfile.userId,
                        deviceId = details.deviceId,
                        deviceName = details.deviceDisplayName?.takeIf { it.isNotBlank() },
                    )
                } catch (error: Exception) {
                    android.util.Log.w(TAG, "Could not acknowledge verification request", error)
                }
            }
        }

        override fun didAcceptVerificationRequest() {
            if (!outgoingVerification) {
                _verificationFlow.value = VerificationFlow.Accepted
                return
            }
            _verificationFlow.value = VerificationFlow.Starting
            repositoryScope.launch {
                try {
                    verificationController?.startSasVerification()
                } catch (error: Exception) {
                    _verificationFlow.value = VerificationFlow.Failed(error.message)
                }
            }
        }

        override fun didStartSasVerification() {
            val current = _verificationFlow.value
            if (current !is VerificationFlow.Emojis && current !is VerificationFlow.Decimals) {
                _verificationFlow.value = VerificationFlow.Starting
            }
        }

        override fun didReceiveVerificationData(data: SessionVerificationData) {
            _verificationFlow.value = when (data) {
                is SessionVerificationData.Emojis ->
                    VerificationFlow.Emojis(data.emojis.map { VerificationEmoji(it.symbol(), it.description()) })
                is SessionVerificationData.Decimals -> VerificationFlow.Decimals(data.values.map { it.toInt() })
            }
        }

        override fun didFail() {
            _verificationFlow.value = VerificationFlow.Failed(null)
        }

        override fun didCancel() {
            if (replacing.getAndSet(false)) return
            // A cancel this device initiated already returned the flow to Idle.
            if (_verificationFlow.value == VerificationFlow.Idle) return
            val controller = verificationController
            val info = controller?.sasCancelInfo() ?: controller?.requestCancelInfo()
            _verificationFlow.value = VerificationFlow.Cancelled(info?.reason)
        }

        override fun didFinish() {
            _verificationFlow.value = VerificationFlow.Verified
            // Whoever was just verified, their DM details must not serve the answer from before.
            dmIdentityCache.clear()
            roomDetailsCache.clear()
            verificationHelpersCache.clear()
            refreshSecurityStatus()
        }
    }

    // The SDK calls this on token refresh (save) and when it needs the stored tokens again (retrieve).
    private val sessionDelegate = object : ClientSessionDelegate {
        override fun retrieveSessionFromKeychain(userId: String): Session =
            savedSession()?.takeIf { it.userId == userId }
                ?: throw ClientException.Generic(str(R.string.no_saved_session_for, userId), null)

        override fun saveSessionInKeychain(session: Session) {
            try {
                persistSession(session)
            } catch (error: Exception) {
                android.util.Log.e(TAG, "Refreshed session could not be saved", error)
            }
        }
    }

    /**
     * Reopens the session saved at sign-in (or on the last token refresh) on the existing store, as on a
     * cold start. Returns false when there is nothing to restore. When there is a client to build, [beside] gets the
     * session's homeserver before the session is restored; it mustn't wait or throw.
     */
    suspend fun restore(beside: (homeserver: String) -> Unit = {}): Boolean = withContext(Dispatchers.IO) {
        restoreLock.withLock {
            if (client != null) return@withLock true
            if (hasUnencryptedLegacyStore()) {
                // The key can't open a store written without it: start over with a new sign-in.
                android.util.Log.w(TAG, "Discarding an unencrypted store from an older build")
                wipeLocalSession()
                return@withLock false
            }
            val session = savedSession() ?: return@withLock false
            val sdk = createClient(session.homeserverUrl)
            try {
                beside(session.homeserverUrl)
                sdk.restoreSession(session)
                beeperAccount = needsClassicSync(session.homeserverUrl)
                client = sdk
                attachNotificationHandler(sdk)
                AccountRegistry.get(appContext).signedIn(accountId, session.userId)
                true
            } catch (error: Exception) {
                if (client === sdk) {
                    client = null
                    beeperAccount = false
                }
                sdk.close()
                throw error
            }
        }
    }

    /**
     * Routes notifications computed from sync responses (push rules evaluated on the decrypted event when the
     * key is already here) to [NotificationRouter], which posts them while the app is in the background.
     */
    private suspend fun attachNotificationHandler(sdk: Client) {
        sdk.registerNotificationHandler(object : SyncNotificationListener {
            override fun onNotification(notification: NotificationItem, roomId: String) {
                if (client === sdk) NotificationRouter.onSyncNotification(appContext, notification, roomId)
            }
        })
    }

    /** Signs in with the code that another device shows, scanned as [scanned]; the code names the server. */
    internal suspend fun qrLogin(scanned: ByteArray, onStep: (QrSignInStep) -> Unit) = withContext(Dispatchers.IO) {
        val code = try {
            QrCodeData.fromBytes(scanned)
        } catch (error: Exception) {
            throw IllegalStateException(str(R.string.that_isnt_a_code_for_signing_in), error)
        }
        code.use { data ->
            if (data.intent() == QrCodeIntent.LOGIN) error(str(R.string.that_device_isnt_signed_in_show_the))
            val server: String = data.baseUrl() ?: data.serverName() ?: error(str(R.string.that_code_doesnt_say_which_server_it))
            discardUnrestorableStore()
            val url = resolveHomeserverUrl(server)
            val sdk = createClient(url)
            try {
                check(reaching(url) { sdk.isLoginWithQrCodeSupported() }) { str(R.string.this_homeserver_does_not_support_matrix_qr) }
                sdk.newLoginWithQrCodeHandler(oauthConfiguration()).use { handler ->
                    val task = handler.scan(
                        data,
                        object : org.matrix.rustcomponents.sdk.QrLoginProgressListener {
                            override fun onUpdate(state: QrLoginProgress) {
                                when (state) {
                                    is QrLoginProgress.EstablishingSecureChannel -> onStep(QrSignInStep.Digits(state.checkCodeString))
                                    is QrLoginProgress.WaitingForToken -> onStep(QrSignInStep.Compare(state.userCode))
                                    is QrLoginProgress.SyncingSecrets -> onStep(QrSignInStep.Finishing)
                                    else -> Unit
                                }
                            }
                        },
                    )
                    // The exchange runs on its own: signed in only once it is through.
                    task.use {
                        try {
                            it.wait()
                        } catch (cancelled: CancellationException) {
                            it.cancel()
                            throw cancelled
                        }
                    }
                }
                // Signed in already: restoring the session on this client as well would crash the SDK.
                saveAuthenticatedClient(sdk)
            } catch (error: Exception) {
                discoveryCache.invalidate(server)
                sdk.close()
                throw error
            }
        }
    }

    /** Whether the server lets this device show a code that signs another one in. */
    internal suspend fun canLinkDevices(): Boolean = withContext(Dispatchers.IO) {
        requireClient().checkQrGrantLoginSupport() == QrCodeLoginSupport.SCAN_AND_GENERATE
    }

    /** Shows a code that signs another device in to this account, and hands it the account's keys. */
    internal suspend fun linkDevice(onStep: (LinkStep) -> Unit) = withContext(Dispatchers.IO) {
        requireClient().newGrantLoginWithQrCodeHandler().use { handler ->
            val task = handler.generate(object : GrantGeneratedQrLoginProgressListener {
                override fun onUpdate(state: GrantGeneratedQrLoginProgress) {
                    when (state) {
                        is GrantGeneratedQrLoginProgress.QrReady -> onStep(LinkStep.Code(state.qrCode.toBytes()))
                        is GrantGeneratedQrLoginProgress.QrScanned -> onStep(LinkStep.EnterCode { state.checkCodeSender.send(it.toUByte()) })
                        is GrantGeneratedQrLoginProgress.WaitingForAuth -> onStep(LinkStep.Approve(state.verificationUri) { state.continuationSender.confirm() })
                        is GrantGeneratedQrLoginProgress.SyncingSecrets -> onStep(LinkStep.Sharing)
                        else -> Unit
                    }
                }
            })
            task.use {
                try {
                    it.wait()
                } catch (cancelled: CancellationException) {
                    it.cancel()
                    throw cancelled
                }
            }
        }
    }

    /**
     * Asks [server] (a name, an address or a Matrix ID) how it signs people in. The answer is kept
     * in memory for five minutes ([discoveryCache]) so signing in does not ask it all again;
     * nothing is kept on this device beyond that.
     */
    internal suspend fun signInWays(server: String): SignInWays = withContext(Dispatchers.IO) {
        discoveryCache.get(server, android.os.SystemClock.elapsedRealtime())?.ways?.let { return@withContext it }
        val (url, cacheable) = resolveDiscovery(server)
        val name = serverLabel(server)
        val beeper = needsClassicSync(url)
        var browser: BrowserSignIn? = null
        // Only a complete answer is cached: a QR check that failed may be a server that didn't answer.
        var complete = false
        val ways = try {
            reaching(url) {
                ClientBuilder().homeserverUrl(url).slidingSyncVersionBuilder(SlidingSyncVersionBuilder.UNSTABLE).inMemoryStore().build().use { sdk ->
                    val found = sdk.homeserverLoginDetails().use {
                        val oauth = it.supportsOauthLogin()
                        val sso = it.supportsSsoLogin()
                        browser = when {
                            oauth -> BrowserSignIn.OAuth
                            sso -> BrowserSignIn.Sso
                            else -> null
                        }
                        SignInWays(browser = oauth || sso, password = it.supportsPasswordLogin(), qr = false, beeper = beeper)
                    }
                    try {
                        found.copy(qr = sdk.isLoginWithQrCodeSupported()).also { complete = true }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        // The login details don't tell a server without any from one that didn't answer; this does.
                        if (!found.any) throw failure
                        found
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (explained: IllegalStateException) {
            discoveryCache.invalidate(server)
            throw explained
        } catch (failure: Exception) {
            discoveryCache.invalidate(server)
            android.util.Log.w(TAG, "The server's ways to sign in could not be read", failure)
            throw IllegalStateException(str(R.string.doesnt_answer_like_a_matrix_server_check, name), failure)
        }
        if (!ways.any) {
            discoveryCache.invalidate(server)
            error(str(R.string.doesnt_offer_a_way_to_sign_in, name))
        }
        if (cacheable && complete) {
            discoveryCache.put(server, url, ways = ways, browser = browser, nowMillis = android.os.SystemClock.elapsedRealtime())
        }
        ways
    }

    @Volatile private var ssoClient: Client? = null
    /** Null while signing in on an OAuth server, where the client itself takes the callback. */
    @Volatile private var ssoHandler: SsoHandler? = null

    /** Starts signing in through the browser, by OAuth or by SSO, whichever the server has; returns the page to open. */
    suspend fun beginSsoLogin(homeserver: String): String = withContext(Dispatchers.IO) {
        cancelSsoLogin()
        discardUnrestorableStore()
        val cached = discoveryCache.get(homeserver, android.os.SystemClock.elapsedRealtime())
        val (url, cacheable) = resolveDiscovery(homeserver)
        val sdk = try {
            createClient(url)
        } catch (error: Exception) {
            discoveryCache.invalidate(homeserver)
            throw error
        }
        try {
            reaching(url) {
                // The sign-in screen already asked which browser sign-in this server has; only ask again
                // when that answer is not cached for this exact input and address.
                val way = cached?.takeIf { it.url == url }?.browser
                    ?: sdk.homeserverLoginDetails().use { browserSignIn(oauth = it.supportsOauthLogin(), sso = it.supportsSsoLogin()) }
                        .also { fresh ->
                            if (cacheable) discoveryCache.put(homeserver, url, browser = fresh, nowMillis = android.os.SystemClock.elapsedRealtime())
                        }
                val handler = if (way == BrowserSignIn.Sso) sdk.startSsoLogin(SSO_REDIRECT_URI, null) else null
                val page = handler?.url() ?: sdk.urlForOauth(oauthConfiguration(), null, null, null, null).use { it.loginUrl() }
                ssoClient = sdk
                ssoHandler = handler
                BrowserSignIns.began(accountId)
                page
            }
        } catch (error: Exception) {
            // Whatever was cached may be why this failed (a delegation that moved): the retry asks afresh.
            discoveryCache.invalidate(homeserver)
            sdk.close()
            throw error
        }
    }

    suspend fun finishSsoLogin(callback: String) = withContext(Dispatchers.IO) {
        val sdk = ssoClient ?: error(str(R.string.this_sso_sign_in_has_expired_start))
        val handler = ssoHandler
        try {
            if (handler != null) handler.finish(callback) else sdk.loginWithOauthCallback(callback)
            // Signed in already: restoring the session on this client as well would crash the SDK.
            saveAuthenticatedClient(sdk)
            ssoClient = null
            ssoHandler = null
        } catch (error: Exception) {
            sdk.close()
            ssoClient = null
            ssoHandler = null
            throw error
        } finally {
            BrowserSignIns.ended(accountId)
        }
    }

    fun cancelSsoLogin() {
        ssoClient?.close()
        ssoClient = null
        ssoHandler = null
        BrowserSignIns.ended(accountId)
    }
    suspend fun passwordLogin(homeserver: String, user: String, password: String) = withContext(Dispatchers.IO) {
        discardUnrestorableStore()
        val input = effectiveServerInput(homeserver, user)
        val url = resolveHomeserverUrl(input)
        val sdk = try {
            createClient(url)
        } catch (error: Exception) {
            discoveryCache.invalidate(input)
            throw error
        }
        try {
            reaching(url) { sdk.login(user, password, "Samtal Android", null) }
            saveAuthenticatedClient(sdk)
        } catch (error: Exception) {
            // Whatever was cached may be why this failed (a delegation that moved): the retry asks afresh.
            discoveryCache.invalidate(input)
            sdk.close()
            throw error
        }
    }

    /** Signs in to Beeper with the token that [BeeperSignIn] got; it is good for one time. */
    internal suspend fun beeperLogin(token: String) = withContext(Dispatchers.IO) {
        discardUnrestorableStore()
        val sdk = createClient(BEEPER_HOMESERVER)
        try {
            reaching(BEEPER_HOMESERVER) { sdk.customLoginWithJwt(token, "Samtal Android", null) }
            saveAuthenticatedClient(sdk)
        } catch (error: Exception) {
            sdk.close()
            throw error
        }
    }

    private suspend fun saveAuthenticatedClient(sdk: Client) {
        val userId = sdk.userId()
        if (accountRepositories(appContext).any { it !== this && it.savedSession()?.userId == userId }) {
            runCatching { sdk.logout() }
            error(str(R.string.is_signed_in_to_samtal_already, userId))
        }
        attachNotificationHandler(sdk)
        persistSession(sdk.session())
        AccountRegistry.get(appContext).signedIn(accountId, userId)
        // Notifications only cover what arrives after this sign-in, not the history a new device syncs.
        NotificationRouter.onSignedIn(appContext)
        stopSync()
        replaceAuthenticatedClient(sdk)
    }

    /** A new sign-in is a new device: a store left without saved credentials can't be reused, so remove it first. */
    private fun discardUnrestorableStore() {
        if (client == null && (savedSession() == null || hasUnencryptedLegacyStore()) && appContext.filesDir.resolve(STORE_DIR).exists()) {
            wipeLocalSession()
        }
    }

    /** Builds before the store key applied wrote unencrypted SQLite stores to `cache` and `crypto-store`. */
    private fun hasUnencryptedLegacyStore(): Boolean =
        appContext.filesDir.resolve(STORE_DIR).resolve(LEGACY_UNENCRYPTED_STORE_DIR).exists()

    private fun replaceAuthenticatedClient(sdk: Client) {
        closeSessionResources()
        // Read once, while the client is alive; see [beeperAccount].
        beeperAccount = runCatching { needsClassicSync(sdk.homeserver()) }.getOrDefault(false)
        client = sdk
    }

    private fun closeSessionResources() {
        timelineHandle?.close()
        timelineHandle = null
        observedTimeline = null
        typingHandle?.close()
        typingHandle = null
        readReceipts.cancelAll()
        _typingUsers.value = emptyList()
        closeSecurityResources()
        closeRoomListResources()
        joinedSpaces.close()
        notificationClient?.close()
        notificationClient = null
        notificationSettings?.let { settings ->
            settings.setDelegate(null)
            settings.close()
        }
        notificationSettings = null
        _mutedRoomIds.value = emptySet()
        ignoredUsersHandle?.close()
        ignoredUsersHandle = null
        _ignoredUsers.value = emptySet()
        sendQueueHandle?.close()
        sendQueueHandle = null
        sendQueueRetries?.cancel()
        sendQueueRetries = null
        ownProfileHandle?.close()
        ownProfileHandle = null
        _ownProfile.value = null
        draftsWrite?.cancel()
        _drafts.value = emptyMap()
        draftsLoaded = false
        _starredEvents.value = emptyMap()
        _trashed.value = emptyMap()
        _chatSettings.value = null
        threadReads.clear()
        starredWrite = null
        closeSyncRestarts()
        classicSync?.cancel()
        classicSync = null
        newestSearch?.cancel()
        newestSearch = null
        latestEventsLost = false
        newestRead.clear()
        newestSuspect.clear()
        syncedGate.clear()
        newestSuspectEpoch++
        syncService?.close()
        syncService = null
        syncStarted = false
        val closingCallSession = _callSession.value
        _callSession.value = null
        closingCallSession?.close()
        beeperAccount = false
        client?.close()
        client = null
        roomMarks.close()
        bridgeNotes.clear()
        bridgeNotesFetched.clear()
        synchronized(locallyCreatedRooms) { locallyCreatedRooms.clear() }
        synchronized(roomEntries) {
            roomListGeneration++
            roomEntries.clear()
            pendingRoomFlags.clear()
            pendingRemovals.clear()
            publishedRooms.clear()
            _joinedRooms.value = emptyList()
            requestEntries = emptyList()
            answeredRequests.clear()
            _messageRequests.value = emptyList()
        }
        synchronized(timelineMirror) {
            timelineMirror.clear()
            conversionContextKnown = false
        }
        latestJson.clear()
        _messages.value = emptyList()
        _roomListServiceState.value = org.matrix.rustcomponents.sdk.RoomListServiceState.INITIAL
        listSettleJob?.cancel()
        listSettleJob = null
        listPublished = false
        listSettled = false
        _listLoad.value = ConversationListLoad.Loading
    }

    private fun closeRoomListResources() {
        roomListStateHandle?.close()
        roomListStateHandle = null
        roomsLoadingHandle?.close()
        roomsLoadingHandle = null
        roomEntriesHandle?.close()
        roomEntriesHandle = null
        roomEntriesController?.close()
        roomEntriesController = null
        roomEntriesResult?.close()
        roomEntriesResult = null
        requestEntriesHandle?.close()
        requestEntriesHandle = null
        requestEntriesController?.close()
        requestEntriesController = null
        requestEntriesResult?.close()
        requestEntriesResult = null
        roomList?.close()
        roomList = null
        backfill?.cancel()
        synchronized(followedRooms) { shownRooms = emptyList(); emptyRows = emptyList(); silentRooms = emptyList() }
        synchronized(backfilled) { backfilled.clear() }
        roomListService?.close()
        roomListService = null
        roomsOnServer = null
    }

    /** How many conversations the homeserver says there are, spaces included; null until it has. */
    @Volatile private var roomsOnServer: Int? = null
    private var roomsLoadingHandle: TaskHandle? = null

    /** What Developer options says about this account: counts and states, nothing about anybody. */
    internal suspend fun status(): List<StatusLine> = withContext(Dispatchers.IO) {
        val sdk = client ?: return@withContext listOf(StatusLine("Sync", "Signed out"))
        var joined = 0
        var spaces = 0
        var unencrypted = 0
        var unknown = 0
        for (room in sdk.rooms()) room.use {
            if (it.membership() != Membership.JOINED) return@use
            if (it.isSpace()) { spaces++; return@use }
            joined++
            when (it.encryptionState()) {
                uniffi.matrix_sdk_base.EncryptionState.NOT_ENCRYPTED -> unencrypted++
                uniffi.matrix_sdk_base.EncryptionState.UNKNOWN -> unknown++
                else -> Unit
            }
        }
        val listed = _joinedRooms.value
        val inbox = inboxConversations(listed, _ignoredUsers.value, trashed.value.keys)
        val push = dev.send.matrix.notifications.PushRegistration.also { it.refreshStatus(accountContext) }.status.value
        listOf(
            StatusLine("Sync", if (syncStarted) _roomListServiceState.value.name.lowercase().replace('_', ' ') + (if (classicSync != null) ", classic" else "") else "not started"),
            // Shadow count for a grace-period stop of the classic sync; see ClassicSync.askings.
            StatusLine("Classic sync askings this session", classicSync?.askings?.toString() ?: "not classic"),
            StatusLine("Conversations and spaces on the server", roomsOnServer?.toString() ?: "not known yet"),
            StatusLine("Conversations on this device", "$joined, and $spaces spaces"),
            StatusLine("Of these, not encrypted", if (unknown == 0) "$unencrypted" else "$unencrypted, and $unknown not known yet"),
            // What each store holds on disk, so growth is a number here before any vacuum
            // (the SDK's optimizeStores is never run blind: it rewrites the databases).
            StatusLine("Stores on this device", runCatching { storeSizesValue(sdk.getStoreSizes()) }.getOrElse { "couldn't ask" }),
            StatusLine("Loaded into the list", "${listed.size}"),
            StatusLine("Time to fill the list", listFilledMs?.let { "the first after ${listFirstMs ?: it} ms, all after $it ms" } ?: "not filled yet"),
            StatusLine("Shown in the list", "${inbox.size}"),
            StatusLine("Kept out of the list", "${listed.count { it.archived }} archived, ${trashed.value.size} in the trash, ${listed.count { it.hiddenByLabel }} by labels"),
            StatusLine("Message requests", "${_messageRequests.value.size}"),
            StatusLine("Push", push.distributor?.let { (if (it == accountContext.packageName) "Google Play services" else "UnifiedPush") + if (push.endpoint != null) "" else ", not registered yet" } ?: "None: checked in the background"),
            // Without it the homeserver sends this phone nothing, whatever the line above says.
            StatusLine("Server has this phone's pusher", push.endpoint?.let { endpoint ->
                runCatching { hasPusher(endpoint) }.getOrNull()?.let { if (it) "yes" else "no" } ?: "couldn't ask"
            } ?: "nothing registered"),
            StatusLine("Recent pushes", dev.send.matrix.notifications.PushLog.lines(appContext).takeLast(20).joinToString("\n", prefix = "\n").ifBlank { "none yet" }),
        )
    }

    /**
     * Releases every SDK object (stopping sync first) without signing out, as process death would;
     * [restore] reopens the saved session afterwards.
     */
    suspend fun close() = withContext(Dispatchers.IO) {
        stopSync()
        closeSessionResources()
        cancelSsoLogin()
    }

    /** Stops sync for good. Has to come before closing the sync service: that alone leaves its sync running. */
    private suspend fun stopSync() {
        syncRestarts?.end()
        closeSyncRestarts()
        classicSync?.stop()
        classicSync = null
        try {
            syncService?.stop()
        } catch (error: Exception) {
            android.util.Log.w(TAG, "Sync did not stop cleanly", error)
        }
    }

    /** Runs instead of the sync service where that would leave conversations out; see [needsClassicSync]. */
    @Volatile private var classicSync: ClassicSync? = null

    private suspend fun beginSync(service: org.matrix.rustcomponents.sdk.SyncService) {
        val classic = classicSync
        if (classic != null) classic.start() else service.start()
    }

    private fun usesClassicSync(): Boolean = classicSyncEverywhere || beeperAccount

    /** Whether [roomMarks] may ask over the classic sync without acknowledging this sync's to-device messages. */
    private fun classicMainSyncCaughtUp(): Boolean = classicSync?.arrivedWithin(MAIN_SYNC_FRESH_MS) == true

    private fun classicSync(sdk: Client): ClassicSync = ClassicSync(
        repositoryScope, now = android.os.SystemClock::elapsedRealtime,
        request = { timeout ->
            val joined = sdk.syncOnceV2(org.matrix.rustcomponents.sdk.SyncSettingsV2(timeoutMs = timeout.toULong(), fullState = false)).rooms.joined
            if (joined.size >= LATEST_EVENTS_AT_ONCE) latestEventsLost = true
            refreshSynced(joined)
            // Whether the answer named a conversation, for the spacing of the next asking.
            joined.isNotEmpty()
        },
        arrived = {
            // The classic sync has no RUNNING state of its own to report; its answers are its health.
            syncRestarts?.noteHealthy()
            _roomListServiceState.value = org.matrix.rustcomponents.sdk.RoomListServiceState.RUNNING
            refreshListLoad()
            if (newestSearch == null) newestSearch = repositoryScope.launch(Dispatchers.IO) { findNewestMessages() }
        },
        failed = { error ->
            android.util.Log.w(TAG, "The classic sync stopped", error)
            _roomListServiceState.value = org.matrix.rustcomponents.sdk.RoomListServiceState.ERROR
            refreshListLoad()
            syncRestarts?.onState(org.matrix.rustcomponents.sdk.SyncServiceState.ERROR)
        },
    )

    /** Has [service] started again when it ends by itself; see [SyncRestarts]. */
    private fun watchSync(service: org.matrix.rustcomponents.sdk.SyncService) {
        closeSyncRestarts()
        val restarts = SyncRestarts(repositoryScope, now = android.os.SystemClock::elapsedRealtime) {
            syncLock.withLock { if (syncService === service && syncStarted) beginSync(service) }
        }
        syncRestarts = restarts
        syncStateHandle = service.state(object : org.matrix.rustcomponents.sdk.SyncServiceStateObserver {
            override fun onUpdate(state: org.matrix.rustcomponents.sdk.SyncServiceState) = restarts.onState(state)
        })
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                restarts.onNetwork()
                // Queued messages waiting out a send-error timer need not wait for it now.
                sendQueueRetries?.onNetwork()
            }
        }
        try {
            appContext.getSystemService(android.net.ConnectivityManager::class.java).registerDefaultNetworkCallback(callback)
            networkCallback = callback
        } catch (error: RuntimeException) {
            android.util.Log.w(TAG, "The network can't be followed; sync waits its time after an error", error)
        }
    }

    private fun closeSyncRestarts() {
        syncRestarts?.cancel()
        syncRestarts = null
        networkCallback?.let { appContext.getSystemService(android.net.ConnectivityManager::class.java).unregisterNetworkCallback(it) }
        networkCallback = null
        syncStateHandle?.close()
        syncStateHandle = null
    }

    /**
     * Runs the sync service (room list, encryption, security state). Once started, calling it again restarts a
     * sync that stopped on an error or while the process was frozen in the background; the SDK ignores the call
     * while it is running.
     */
    suspend fun startSync() = withContext(Dispatchers.IO) {
        syncLock.withLock {
            val sdk = requireClient()
            val running = syncService
            if (syncStarted && running != null) {
                beginSync(running)
                sdk.enableAllSendQueues(true)
                return@withLock
            }
            val service = ensureSyncService(sdk)
            classicSync = if (usesClassicSync()) classicSync(sdk) else null
            try {
                startRoomList(service)
                watchSync(service)
                // A request to verify that waits on the server comes with the first sync, and is lost if nothing listens yet.
                try {
                    ensureVerificationController()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    // Right after signing in, the account's identity isn't known yet; startSecurity tries again.
                    android.util.Log.i(TAG, "Verification is set up after the first sync", error)
                }
                beginSync(service)
                syncStarted = true
                watchSendQueues(sdk)
                sdk.enableAllSendQueues(true)
                startSecurity(sdk)
            } catch (error: Exception) {
                closeSyncRestarts()
                closeSecurityResources()
                closeRoomListResources()
                throw error
            }
        }
        refreshMutedRooms()
        startListState()
    }

    /**
     * Send came to the foreground with this account on screen. The other accounts are kept up on every
     * resume ([AccountSync.keepUp]); the shown one was not, so a sync that died in the background and
     * was waiting out its restart backoff — up to five minutes — left the list being looked at stale
     * for the rest of the wait. A waiting restart is brought forward now; where none waits but the
     * sync ended outright (its restart already failed), it is begun again directly. A sync that is
     * running is left entirely alone — no re-start, no send queues switched back on — so an ordinary
     * resume costs nothing and changes nothing. Deliberately not [startSync] whole either: that also
     * re-reads the muted rooms and re-follows the spaces, which every resume has no business doing.
     */
    suspend fun nudgeSyncOnForeground() {
        if (!syncStarted) return
        if (syncRestarts?.onForeground() == true) return
        val state = _roomListServiceState.value
        if (state != org.matrix.rustcomponents.sdk.RoomListServiceState.ERROR &&
            state != org.matrix.rustcomponents.sdk.RoomListServiceState.TERMINATED
        ) return
        try {
            withContext(Dispatchers.IO) {
                syncLock.withLock {
                    val service = syncService
                    if (syncStarted && service != null) {
                        beginSync(service)
                        client?.enableAllSendQueues(true)
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w(TAG, "Sync could not be nudged on coming to the foreground", error)
        }
    }

    /**
     * Keeps unsent messages going; see [SendQueueRetries]. [startSync] (the app coming to the foreground) also
     * switches the queues back on at once.
     */
    private fun watchSendQueues(sdk: Client) {
        sendQueueHandle?.close()
        sendQueueRetries?.cancel()
        val retries = SendQueueRetries(repositoryScope, now = android.os.SystemClock::elapsedRealtime) {
            if (client === sdk) sdk.enableAllSendQueues(true)
        }
        sendQueueRetries = retries
        sendQueueHandle = sdk.subscribeToSendQueueStatus(object : SendQueueRoomErrorListener {
            override fun onError(roomId: String, error: ClientException) {
                if (client === sdk) retries.onError()
            }
        })
    }

    /** Sends an own message that failed again (Not sent → Check options → Send again). */
    suspend fun resend(room: Room, messageId: String) = withContext(Dispatchers.IO) {
        val transaction = eventOrTransactionId(messageId)
        val event = synchronized(timelineMirror) { timelineMirror.items.toList() }.firstNotNullOfOrNull { item ->
            item.asEvent()?.takeIf { it.eventOrTransactionId == transaction }
        } ?: error(str(R.string.this_message_is_no_longer_waiting_to))
        event.lazyProvider.getSendHandle()?.use { it.tryResend() }
        // tryResend only clears a permanent failure; the queue itself may still be off after a lost connection.
        room.enableSendQueue(true)
    }

    /** [resend] for a message in [side], such as one in a thread. */
    internal suspend fun resend(room: Room, side: SideTimeline, messageId: String) = withContext(Dispatchers.IO) {
        val event = side.find(messageId) ?: error(str(R.string.this_message_is_no_longer_waiting_to))
        event.lazyProvider.getSendHandle()?.use { it.tryResend() }
        room.enableSendQueue(true)
    }

    /** Follows the ignored-user list and loads starred messages for the session that just started syncing. */
    private fun startListState() {
        val sdk = client ?: return
        if (ignoredUsersHandle == null) {
            ignoredUsersHandle = sdk.subscribeToIgnoredUsers(object : IgnoredUsersListener {
                override fun call(ignoredUserIds: List<String>) {
                    if (client === sdk) _ignoredUsers.value = ignoredUserIds.toSet()
                }
            })
        }
        if (ownProfileHandle == null) {
            ownProfileHandle = sdk.subscribeToOwnProfile(object : ProfileListener {
                override fun onUpdate(profile: UserProfile) {
                    // Where the homeserver doesn't sync profiles, all that ever comes is one empty profile: not what the
                    // account is called. [refreshOwnProfile] asks for the real one.
                    if (profile.displayName == null && profile.avatarUrl == null) return
                    keepOwnProfile(sdk, OwnProfile(profile.displayName, profile.avatarUrl))
                }
            })
        }
        repositoryScope.launch {
            try {
                joinedSpaces.follow(sdk)
            } catch (error: Exception) {
                android.util.Log.w(TAG, "Spaces could not be followed", error)
            }
        }
        // Together, not one after another: own profile, chat settings and Trash each wait on the homeserver, and
        // none of these reads needs another's answer (see refreshListStateTogether). The Trash purge still waits
        // for the Trash read it purges from.
        repositoryScope.launch {
            refreshListStateTogether(
                listOf(
                    ListStateRead("Own profile could not be read") { refreshOwnProfile() },
                    ListStateRead("Blocked users could not be read") { refreshIgnoredUsers() },
                    ListStateRead("Starred messages could not be read") { refreshStarred() },
                    ListStateRead("Chat settings could not be read") { refreshChatSettings() },
                    ListStateRead("Trash could not be read") {
                        refreshTrash()
                        purgeTrash()
                    },
                ),
            ) { couldNotBeRead, error -> android.util.Log.w(TAG, couldNotBeRead, error) }
        }
    }

    /** Whether this session's sync service has been started (by the app or a background worker). */
    val isSyncStarted: Boolean get() = syncStarted

    private suspend fun ensureSyncService(sdk: Client): org.matrix.rustcomponents.sdk.SyncService =
        syncService ?: sdk.syncService().finish().also { syncService = it }

    /**
     * Notification client sharing this process's sync service (`NotificationProcessSetup.SingleProcess`): while
     * sync runs it waits for that sync's room keys; when it doesn't (cold push, background fetch), the SDK runs the
     * encryption sync itself before decrypting.
     */
    private suspend fun requireNotificationClient(): NotificationClient = notificationClientLock.withLock {
        notificationClient ?: run {
            val sdk = requireClient()
            val service = syncLock.withLock { ensureSyncService(sdk) }
            sdk.notificationClient(NotificationProcessSetup.SingleProcess(service)).also { notificationClient = it }
        }
    }

    /** Fetches and decrypts one event for a notification (push or an event sync delivered still encrypted). */
    internal suspend fun fetchNotification(roomId: String, eventId: String): NotificationItem? = withContext(Dispatchers.IO) {
        when (val status = requireNotificationClient().getNotification(roomId, eventId)) {
            is NotificationStatus.Event -> status.item
            else -> null
        }
    }

    /**
     * The ring [eventId] in a 1:1 conversation, asked for by itself: one request, if its room key is here already. Null for
     * anything else, and whenever this can't tell; [fetchNotification] can.
     */
    internal suspend fun readRing(roomId: String, eventId: String): ParsedNotification.IncomingCall? = withContext(Dispatchers.IO) {
        try {
            requireClient().getRoom(roomId)?.use inRoom@{ room ->
                if (!room.isDirect()) return@inRoom null
                room.loadOrFetchEvent(eventId).use inEvent@{ event ->
                    val ring = (event.content() as? TimelineEventContent.MessageLike)?.content as? MessageLikeEventContent.RtcNotification
                    if (ring?.notificationType != RtcNotificationType.RING) return@inEvent null
                    val callerId = event.senderId()
                    val caller = room.heroes().firstOrNull { it.userId == callerId }
                val callerName = caller?.displayName?.takeIf { it.isNotBlank() } ?: return@inEvent null
                    ParsedNotification.IncomingCall(
                        roomId = roomId,
                        eventId = eventId,
                        callerId = callerId,
                        callerName = callerName,
                        callerAvatarUrl = caller.avatarUrl ?: room.avatarUrl() ?: _joinedRooms.value.firstOrNull { it.id == room.id() }?.avatarUrl,
                        roomName = room.displayName()?.takeIf { it.isNotBlank() } ?: callerName,
                        ring = true,
                        video = ring.callIntent == RtcCallIntent.VIDEO,
                        expiresAtMillis = ring.expirationTs.toLong(),
                        sentAtMillis = event.timestamp().toLong(),
                    )
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w(TAG, "$eventId could not be read by itself", error)
            null
        }
    }

    /**
     * The message [eventId] asked for by itself: one request, where [fetchNotification] syncs first and can take many
     * seconds. A push already says the server's rules let it notify, but the server can't apply the finer ones to what it
     * can't read, so this answers only where every message of the conversation notifies. Null for anything else, for a
     * message whose room key isn't here yet, and whenever this can't tell; [fetchNotification] can.
     */
    internal suspend fun readMessage(roomId: String, eventId: String): ParsedNotification.Message? = withContext(Dispatchers.IO) {
        try {
            val sdk = requireClient()
            // Also in the push history: what is read the slower way is what a late notification waited for.
            fun declined(why: String): ParsedNotification.Message? = null.also {
                logPerfStep("alone: $why")
                dev.send.matrix.notifications.PushLog.add(appContext, "not read by itself: $why")
            }
            sdk.getRoom(roomId)?.use inRoom@{ room ->
                val mode = requireNotificationSettings()
                    .getRoomNotificationSettings(roomId, room.isEncrypted(), room.activeMembersCount() <= 2uL).mode
                logPerfStep("alone: mode read")
                if (mode != RoomNotificationMode.ALL_MESSAGES) return@inRoom declined("not every message notifies")
                if (!roomMarks.current().allowNotification(roomId, mention = false)) return@inRoom declined("labels")
                room.loadOrFetchEvent(eventId).use inEvent@{ event ->
                    logPerfStep("alone: event read")
                    val content = (event.content() as? TimelineEventContent.MessageLike)?.content ?: return@inEvent declined("not a message")
                    if (content is MessageLikeEventContent.RoomEncrypted) return@inEvent declined("no key for it yet")
                    val body = notificationText(content) ?: return@inEvent declined("nothing to say")
                    val senderId = event.senderId()
                    if (senderId in sdk.ignoredUsers()) return@inEvent declined("ignored sender")
                    // A name that isn't at hand can mean loading every member; the sync is quicker than waiting long for that.
                    val heroName = room.heroes().firstOrNull { it.userId == senderId }?.displayName
                    val found = if (!heroName.isNullOrBlank()) Result.success(heroName) else {
                        withTimeoutOrNull(SENDER_NAME_TIMEOUT_MS) { Result.success(room.memberDisplayName(senderId)) }
                    } ?: return@inEvent declined("no name in time")
                    // Someone without a name goes by their ID, as the notification client shows them.
                    val senderName = found.getOrNull()?.takeIf { it.isNotBlank() } ?: senderId
                    val senderPicture = room.heroes().firstOrNull { it.userId == senderId }?.avatarUrl
                        ?: withTimeoutOrNull(SENDER_NAME_TIMEOUT_MS) { runCatching { room.memberAvatarUrl(senderId) }.getOrNull() }
                    logPerfStep("alone: named")
                    ParsedNotification.Message(
                        roomId = roomId,
                        eventId = eventId,
                        senderId = senderId,
                        senderName = senderName,
                        roomName = room.displayName()?.takeIf { it.isNotBlank() } ?: senderName,
                        isGroup = !room.isDirect(),
                        body = body,
                        timestampMillis = event.timestamp().toLong(),
                        threadRoot = event.threadRootEventId(),
                        senderAvatarUrl = senderPicture,
                    )
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            logPerfStep("alone: failed")
            android.util.Log.w(TAG, "$eventId could not be read by itself", error)
            null
        }
    }

    /** With read receipts off, reading is told only to this account's own devices, so that unread counts still clear. */
    /** Moves the "read up to here" marker, which other apps go by; the receipt counts even where this fails. */
    private suspend fun readUpToHere(move: suspend () -> Unit) {
        try {
            move()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w(TAG, "The read marker could not be moved", error)
        }
    }

    /** Asked on every publish of the list while Send is on screen; see [ReadNotificationGate]. */
    private val readNotificationGate = ReadNotificationGate()

    /**
     * Takes away the message notifications whose newest message was read since, on this or another device. A snoozed
     * conversation's return isn't one of them ([MessageNotifier.shown]).
     */
    internal suspend fun clearReadNotifications() = withContext(Dispatchers.IO) {
        if (!readNotificationGate.shouldCheck(_joinedRooms.value, System.currentTimeMillis())) {
            // Nothing newly read in the list: wait out the gate's bound, in case what was read is what the
            // list can't show and no further publish comes to ask again. A publish meanwhile cancels this
            // and asks for itself; leaving the screen cancels it too.
            delay(readNotificationGate.recheckInMillis(System.currentTimeMillis()))
            if (!readNotificationGate.shouldCheck(_joinedRooms.value, System.currentTimeMillis())) return@withContext
        }
        for (shown in MessageNotifier.shown(accountContext)) {
            if (hasReadSince(shown.roomId, shown.newestMillis, shown.threadRoot)) MessageNotifier.cancelThread(accountContext, shown.roomId, shown.threadRoot)
        }
    }

    private fun readReceipt(): ReceiptType = if (SendSettings.get(appContext).readReceipts.value) ReceiptType.READ else ReceiptType.READ_PRIVATE

    internal fun ownUserId(): String? = client?.let { sdk -> clientUserId.of(sdk) { runCatching { sdk.userId() }.getOrNull() } }

    /** True when this account's read receipt in [roomId], or there in the thread [threadRoot], was sent at or after [timestampMillis] (read on any device). */
    internal suspend fun hasReadSince(roomId: String, timestampMillis: Long, threadRoot: String? = null): Boolean = withContext(Dispatchers.IO) {
        val sdk = client ?: return@withContext false
        try {
            sdk.getRoom(roomId)?.use { room ->
                val userId = sdk.userId()
                listOf(ReceiptType.READ, ReceiptType.READ_PRIVATE).any { type ->
                    listOf(ReceiptThread.Unthreaded, threadRoot?.let { ReceiptThread.Thread(it) } ?: ReceiptThread.Main).any { thread ->
                        val readAt = room.loadUserReceipt(type, thread, userId)?.receipt?.timestamp?.toLong()
                        readAt != null && readAt >= timestampMillis
                    }
                }
            } ?: false
        } catch (error: Exception) {
            android.util.Log.w(TAG, "Read receipt for $roomId unavailable", error)
            false
        }
    }

    private suspend fun requireNotificationSettings(): NotificationSettings = notificationSettingsLock.withLock {
        notificationSettings ?: requireClient().getNotificationSettings().also { settings ->
            settings.setDelegate(object : NotificationSettingsDelegate {
                // Push rules changed (here or on another device).
                override fun settingsDidChange() {
                    if (notificationSettings === settings) refreshMutedRooms()
                }
            })
            notificationSettings = settings
        }
    }

    /** Muted-room refreshes coalesced to one running plus one trailing ([CoalescedRefresh]). */
    private val mutedRefresh = CoalescedRefresh()

    /**
     * Re-reads which conversations are muted. Every push-rule change and every marks change asks for
     * this, and each read is a list of the rooms with rules of their own plus an FFI call a room to
     * ask its mode — modelled at 200 such rooms, a burst of twenty changes queued twenty full reads
     * (4,020 calls) on the repository thread, nineteen of them already stale when they ran.
     * Coalesced, the burst is at most two reads (402 calls) and the trailing one still sees the
     * last change. What is shown doesn't wait any longer: the first read starts at once, as before.
     */
    private fun refreshMutedRooms() {
        if (!mutedRefresh.request()) return
        repositoryScope.launch {
            do {
                try {
                    val settings = requireNotificationSettings()
                    val muted = settings.getRoomsWithUserDefinedRules(true).filterTo(mutableSetOf()) { roomId ->
                        runCatching { settings.getUserDefinedRoomNotificationMode(roomId) }.getOrNull() == RoomNotificationMode.MUTE
                    }
                    if (notificationSettings === settings) _mutedRoomIds.value = muted + roomMarks.current().mutedRooms(now())
                } catch (cancelled: CancellationException) {
                    // Leave the coalescer idle, or no later refresh would ever run.
                    do {
                        val owed = mutedRefresh.finish()
                    } while (owed)
                    throw cancelled
                } catch (error: Exception) {
                    android.util.Log.w(TAG, "Muted conversations could not be read", error)
                }
            } while (mutedRefresh.finish())
        }
    }

    /** Whether the user muted [roomId]; checked again before posting, as push rules from sync may lag a change. */
    internal suspend fun isRoomMuted(roomId: String): Boolean = withContext(Dispatchers.IO) {
        if (roomMarks.current().mutedAt(roomId, now())) return@withContext true
        try {
            requireNotificationSettings().getUserDefinedRoomNotificationMode(roomId) == RoomNotificationMode.MUTE
        } catch (error: Exception) {
            android.util.Log.w(TAG, "Notification mode for $roomId unavailable", error)
            false
        }
    }

    /**
     * Mutes a conversation with a user-defined MUTE push rule (no push, no sync notification), or removes it so
     * the account's default mode for this kind of room applies again.
     */
    suspend fun setRoomMuted(roomId: String, muted: Boolean) = withContext(Dispatchers.IO) {
        val settings = requireNotificationSettings()
        if (muted) {
            settings.setRoomNotificationMode(roomId, RoomNotificationMode.MUTE)
            MessageNotifier.cancel(appContext, roomId)
        } else {
            val room = requireClient().getRoom(roomId) ?: error(str(R.string.conversation_is_unavailable))
            room.use { settings.unmuteRoom(roomId, it.isEncrypted(), it.activeMembersCount() <= 2uL) }
            roomMarks.unmute(roomId)
        }
        _mutedRoomIds.value = if (muted) _mutedRoomIds.value + roomId else _mutedRoomIds.value - roomId
    }

    /**
     * Sends a notification's inline reply as an encrypted text message (restoring the session first when the
     * process was cold) and returns once the homeserver has accepted it.
     */
    suspend fun sendNotificationReply(roomId: String, text: String, threadRoot: String? = null): Unit = sendScheduled(roomId, text, emptyList(), threadRoot)

    /**
     * Sends files and then a text, and returns once the homeserver has every event; with [threadRoot] into that thread.
     * Scheduled messages go through [ScheduledSender].
     */
    internal suspend fun sendScheduled(roomId: String, text: String, files: List<SharedFile>, threadRoot: String? = null): Unit = withContext(Dispatchers.IO) {
        check(restore()) { str(R.string.sign_in_to_a_matrix_account_first) }
        val expected = files.size + if (text.isBlank()) 0 else 1
        require(expected > 0)
        openRoom(roomId).use { room ->
            // Only this send's own events count; see [SendConfirmation].
            val confirmation = SendConfirmation(expected)
            val allSent = CompletableDeferred<Unit>()
            val handle = room.subscribeToSendQueueUpdates(object : SendQueueListener {
                override fun onUpdate(update: RoomSendQueueUpdate) {
                    when (update) {
                        is RoomSendQueueUpdate.NewLocalEvent -> confirmation.onQueued(update.transactionId)
                        is RoomSendQueueUpdate.SentEvent ->
                            if (confirmation.onSent(update.transactionId)) allSent.complete(Unit)
                        is RoomSendQueueUpdate.SendError ->
                            if (!update.isRecoverable && confirmation.isOurs(update.transactionId)) {
                                allSent.completeExceptionally(IllegalStateException(str(R.string.the_message_could_not_be_sent)))
                            }
                        is RoomSendQueueUpdate.CancelledLocalEvent ->
                            if (confirmation.isOurs(update.transactionId)) {
                                allSent.completeExceptionally(IllegalStateException(str(R.string.the_message_could_not_be_sent)))
                            }
                        else -> Unit
                    }
                }
            })
            // Subscribing replayed the echoes already queued; what is queued from here is this send's.
            confirmation.arm()
            try {
                (if (threadRoot == null) timeline(room) else threadTimeline(room, threadRoot)).use { timeline ->
                    for (shared in files) {
                        val workDir = (shared.file.parentFile ?: appContext.cacheDir).resolve("work").apply { mkdirs() }
                        try { sendFileAttachment(timeline, shared.file, shared.mimeType, workDir, roomId = room.id()) } finally { workDir.deleteRecursively() }
                    }
                    if (text.isNotBlank()) sendText(timeline, room, text)
                    withTimeout(REPLY_SEND_TIMEOUT_MS + files.size * ATTACHMENT_SEND_TIMEOUT_MS) { allSent.await() }
                }
            } finally {
                handle.close()
            }
        }
    }

    /**
     * Sends a read receipt from a notification: up to [eventId] (the newest notified event) when known, otherwise
     * for the room's latest event, threads included. With [threadRoot] only that thread is read, and with an [eventId] and
     * no thread only what is outside threads.
     * Restores the session first when the process was cold.
     */
    suspend fun markRoomRead(roomId: String, eventId: String?, threadRoot: String? = null) = withContext(Dispatchers.IO) {
        check(restore()) { str(R.string.sign_in_to_a_matrix_account_first) }
        requireClient().getRoom(roomId)?.use { room ->
            if (eventId != null) room.sendSingleReceipt(readReceipt(), threadRoot?.let { ReceiptThread.Thread(it) } ?: ReceiptThread.Main, eventId)
            else room.markAsRead(readReceipt())
            if (threadRoot == null) {
                readUpToHere { if (eventId != null) room.sendSingleReceipt(ReceiptType.FULLY_READ, ReceiptThread.Unthreaded, eventId) else room.markAsRead(ReceiptType.FULLY_READ) }
                if (room.roomInfo().isMarkedUnread) room.setUnreadFlag(false)
            }
        } ?: error(str(R.string.conversation_is_unavailable))
        if (threadRoot != null) threadReads.markRead(roomId, threadRoot, System.currentTimeMillis())
        refreshRoom(roomId)
    }

    /**
     * Registers this device's HTTP pusher: the homeserver posts event-ID-only payloads to [gatewayUrl] for [pushkey],
     * each with [defaultPayload] (JSON) beside it.
     */
    internal suspend fun setHttpPusher(pushkey: String, gatewayUrl: String, defaultPayload: String? = null) = withContext(Dispatchers.IO) {
        check(restore()) { str(R.string.sign_in_to_a_matrix_account_first) }
        requireClient().setPusher(
            identifiers = PusherIdentifiers(pushkey, PUSHER_APP_ID),
            kind = PusherKind.Http(HttpPusherData(gatewayUrl, PushFormat.EVENT_ID_ONLY, defaultPayload)),
            appDisplayName = "Samtal",
            deviceDisplayName = ownDeviceName,
            profileTag = null,
            lang = java.util.Locale.getDefault().toLanguageTag(),
            append = false,
        )
    }

    /** Whether the homeserver has this app's pusher of [pushkey]; null when it doesn't say. */
    internal suspend fun hasPusher(pushkey: String): Boolean? = withContext(Dispatchers.IO) {
        val (code, text) = clientApi("GET", "/_matrix/client/v3/pushers", null)
        if (code !in 200..299) return@withContext null
        val pushers = org.json.JSONObject(text).optJSONArray("pushers") ?: return@withContext null
        (0 until pushers.length()).map(pushers::getJSONObject).any { it.optString("pushkey") == pushkey && it.optString("app_id") == PUSHER_APP_ID }
    }

    internal suspend fun deletePusher(pushkey: String) = withContext(Dispatchers.IO) {
        requireClient().deletePusher(PusherIdentifiers(pushkey, PUSHER_APP_ID))
    }

    /**
     * Whether a session is live or saved. The saved check is the session's presence, not unsealing
     * it: this is asked per account whenever push registration is reconsidered, and unsealing was a
     * Keystore decrypt and a JSON parse for a yes/no. A saved session that no longer unseals (its
     * Keystore key invalidated) now counts as signed in until signing in again replaces it or
     * signing out clears it; [restore] still fails closed on it, so nothing is trusted for it.
     */
    internal val isSignedIn: Boolean get() = client != null || prefs().contains(KEY_SESSION)

    /** Subscribes to the SDK's recovery, key-backup and verification state and prepares the verification controller. */
    private fun startSecurity(sdk: Client) {
        val sdkEncryption = sdk.encryption()
        encryption = sdkEncryption
        _account.value = AccountInfo(sdk.userId(), sdk.deviceId())
        _recoveryState.value = sdkEncryption.recoveryState()
        _backupState.value = sdkEncryption.backupState()
        _verificationState.value = sdkEncryption.verificationState()
        synchronized(securityHandles) {
            securityHandles += sdkEncryption.recoveryStateListener(object : RecoveryStateListener {
                override fun onUpdate(status: RecoveryState) {
                    if (encryption === sdkEncryption) _recoveryState.value = status
                }
            })
            securityHandles += sdkEncryption.backupStateListener(object : BackupStateListener {
                override fun onUpdate(status: BackupState) {
                    if (encryption === sdkEncryption) _backupState.value = status
                }
            })
            securityHandles += sdkEncryption.verificationStateListener(object : VerificationStateListener {
                override fun onUpdate(status: VerificationState) {
                    if (encryption !== sdkEncryption) return
                    _verificationState.value = status
                    // Who can answer a verification request may have changed with it.
                    verificationHelpersCache.clear()
                    // Own-device changes drive this listener, so it is also when other sessions appear or get verified.
                    refreshSecurityStatus()
                }
            })
        }
        securityJob = repositoryScope.launch {
            // Cross-signing bootstrap (autoEnableCrossSigning) runs here after a first login.
            sdkEncryption.waitForE2eeInitializationTasks()
            // Through the coalesced refresh: if one is already running, its trailing run is the
            // one that sees the finished bootstrap.
            refreshSecurityStatus()
        }
    }

    private fun closeSecurityResources() {
        securityJob?.cancel()
        securityJob = null
        synchronized(securityHandles) {
            securityHandles.forEach { it.close() }
            securityHandles.clear()
        }
        verificationController?.let { controller ->
            controller.setDelegate(null)
            controller.close()
        }
        verificationController = null
        encryption?.close()
        encryption = null
        outgoingVerification = false
        _account.value = null
        _recoveryState.value = RecoveryState.UNKNOWN
        _backupState.value = BackupState.UNKNOWN
        _backupUploading.value = false
        dmIdentityCache.clear()
        roomDetailsCache.clear()
        bridgeIdentifierCache.clear()
        verificationHelpersCache.clear()
        _verificationState.value = VerificationState.UNKNOWN
        _hasDevicesToVerifyAgainst.value = false
        _verificationFlow.value = VerificationFlow.Idle
    }

    /**
     * Re-checks whether other sessions can verify this one and makes sure incoming verification
     * requests are handled. Coalesced ([securityRefresh]): the verification-state listener, a
     * finished verification and opening the security screen can all ask in one burst, and each
     * used to launch its own check on the repository's single thread. A burst now runs at most
     * twice, and the trailing run reads the current session, not the one captured by an ask that
     * arrived during the first.
     */
    fun refreshSecurityStatus() {
        if (encryption == null) return
        if (!securityRefresh.request()) return
        repositoryScope.launch {
            do {
                encryption?.let { updateSecurityStatus(it) }
            } while (securityRefresh.finish())
        }
    }

    private suspend fun updateSecurityStatus(sdkEncryption: Encryption) {
        // Whether other sessions could verify this one is only shown while it is unverified (the
        // security screen reads it in that branch alone), so a verified device does not pay the
        // SDK's device query on every cold start and state change. Becoming unverified fires the
        // verification-state listener, which refreshes and asks then.
        if (_verificationState.value != VerificationState.VERIFIED) {
            try {
                val hasDevices = sdkEncryption.hasDevicesToVerifyAgainst()
                if (encryption === sdkEncryption) _hasDevicesToVerifyAgainst.value = hasDevices
            } catch (error: Exception) {
                android.util.Log.w(TAG, "Could not list sessions to verify against", error)
            }
        }
        try {
            ensureVerificationController()
        } catch (error: Exception) {
            // The controller needs this account's cross-signing identity; it is retried on the next state change.
            android.util.Log.w(TAG, "Session verification is not available yet", error)
        }
    }

    private suspend fun ensureVerificationController(): SessionVerificationController = verificationControllerLock.withLock {
        verificationController ?: requireClient().getSessionVerificationController().also { controller ->
            controller.setDelegate(verificationDelegate)
            verificationController = controller
        }
    }

    internal fun requireEncryption(): Encryption = encryption ?: error(str(R.string.sign_in_to_a_matrix_account_first))

    /**
     * Creates key backup and secret storage (Encryption.enableRecovery) and returns the recovery key, which
     * Send never stores. It does not wait for existing room keys to upload: with thousands held locally that
     * held the key itself behind a spinner for minutes on a slow homeserver, and killing the app meanwhile
     * left a backup whose key nobody had ever seen. The upload carries on in the background
     * ([backupUploading] until it settles, and the reveal screen says so); signing out while it is still
     * going waits for it to settle rather than for the usual brief grace (see [logout]).
     */
    suspend fun enableRecovery(onProgress: (String) -> Unit): String = withContext(Dispatchers.IO) {
        val sdkEncryption = requireEncryption()
        val key = sdkEncryption.enableRecovery(
            waitForBackupsToUpload = false,
            key = null,
            progressListener = object : EnableRecoveryProgressListener {
                override fun onUpdate(status: EnableRecoveryProgress) {
                    val text = when (status) {
                        is EnableRecoveryProgress.Starting -> str(R.string.starting)
                        is EnableRecoveryProgress.CreatingBackup -> str(R.string.creating_key_backup)
                        is EnableRecoveryProgress.CreatingRecoveryKey -> str(R.string.creating_recovery_key)
                        is EnableRecoveryProgress.BackingUp -> str(R.string.backing_up_keys_of, status.backedUpCount, status.totalCount)
                        is EnableRecoveryProgress.RoomKeyUploadError -> str(R.string.some_keys_will_finish_backing_up_in)
                        is EnableRecoveryProgress.Done -> null
                    }
                    if (text != null) onProgress(text)
                }
            },
        )
        _backupUploading.value = true
        repositoryScope.launch {
            try {
                sdkEncryption.waitForBackupUploadSteadyState(null)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // The SDK retries the upload later; the notice simply stops claiming it is under way.
                android.util.Log.w(TAG, "Background key backup did not settle", error)
            } finally {
                if (encryption === sdkEncryption) _backupUploading.value = false
            }
        }
        key
    }

    /** A DM identity this device just accepted or verified: [roomDetails] must not serve the old answer. */
    internal fun forgetDmIdentity(userId: String) {
        dmIdentityCache.remove(userId)
        // The identity is part of the details kept, so those go too.
        roomDetailsCache.clear()
    }

    /** Unlocks secret storage with the recovery key: imports cross-signing keys (verifying this device) and the backup key. */
    suspend fun recover(recoveryKey: String) = withContext(Dispatchers.IO) {
        val key = recoveryKey.trim()
        require(key.isNotEmpty()) { str(R.string.enter_your_recovery_key) }
        requireEncryption().recover(key)
    }

    /** [recover] with a key given while signing in: only once the new device has set itself up. */
    internal suspend fun recoverAfterSignIn(recoveryKey: String) = withContext(Dispatchers.IO) {
        requireEncryption().waitForE2eeInitializationTasks()
        recover(recoveryKey)
    }

    /** This account's identity was replaced: the verification controller still holds the old one. */
    internal suspend fun onIdentityReset() {
        verificationControllerLock.withLock {
            verificationController?.run { setDelegate(null); close() }
            verificationController = null
        }
        refreshSecurityStatus()
    }

    /** Waits until every room key this device holds has been uploaded to key backup. */
    suspend fun waitForKeyBackup() = withContext(Dispatchers.IO) {
        requireEncryption().waitForBackupUploadSteadyState(null)
    }

    /** Asks this account's other sessions to verify this device with emoji (SAS). */
    suspend fun requestDeviceVerification(): Unit = requestVerification(null)

    /** The same again, for a device that wasn't open the first time. */
    suspend fun repeatDeviceVerification(): Unit = withContext(Dispatchers.IO) {
        if (_verificationFlow.value != VerificationFlow.Requesting) return@withContext
        verificationController?.let { cancelQuietly(it) }
        requestVerification(null)
    }

    /** Asks [userId] to compare emoji, which proves that their devices, and no one else's, are at the other end. */
    suspend fun requestUserVerification(userId: String): Unit = requestVerification(userId)

    private suspend fun requestVerification(userId: String?): Unit = withContext(Dispatchers.IO) {
        try {
            val controller = ensureVerificationController()
            outgoingVerification = true
            _verificationPeer.value = userId
            _verificationFlow.value = VerificationFlow.Requesting
            if (userId == null) controller.requestDeviceVerification() else controller.requestUserVerification(userId)
        } catch (error: Exception) {
            _verificationFlow.value = VerificationFlow.Failed(error.message)
        }
    }

    suspend fun acceptVerificationRequest(): Unit = withContext(Dispatchers.IO) {
        try {
            _verificationFlow.value = VerificationFlow.Accepted
            ensureVerificationController().acceptVerificationRequest()
        } catch (error: Exception) {
            _verificationFlow.value = VerificationFlow.Failed(error.message)
        }
    }

    /** Whom a request to verify this device reaches, for the screen that waits for an answer. */
    suspend fun verificationHelpers(): VerificationHelpers = withContext(Dispatchers.IO) {
        val sdk = requireClient()
        // Re-entering the waiting screen (cancel, ask again, another try) used to re-query every device
        // key of this account each time. The answer is only shown, never trusted, and it is dropped when
        // this device's verification state changes, which is when who can answer changes with it.
        val cacheKey = sdk.userId() + "/" + sdk.deviceId()
        verificationHelpersCache.get(cacheKey, now())?.let { return@withContext it }
        val query = org.json.JSONObject().put("device_keys", org.json.JSONObject().put(sdk.userId(), org.json.JSONArray()))
        val (code, text) = clientApi("POST", "/_matrix/client/v3/keys/query", query.toString())
        check(code in 200..299) { apiError(text) ?: str(R.string.your_devices_couldnt_be_loaded) }
        val response = org.json.JSONObject(text)
        // The device list is asked only for display names the keys lack: where every shown device
        // is named in its keys (the common case) that second request is not made at all. Where a
        // name is missing it is made after the keys, so that case pays a round trip the parallel
        // ask did not, to save the request in every other case.
        val names = if (!verificationHelpersNeedNames(response, sdk.userId(), sdk.deviceId())) {
            emptyMap()
        } else {
            try {
                loadDevices(sdk.deviceId()).mapNotNull { device -> device.name?.let { device.id to it } }.toMap()
            } catch (error: Exception) {
                android.util.Log.w(TAG, "Device names unavailable", error)
                emptyMap()
            }
        }
        parseVerificationHelpers(response, sdk.userId(), sdk.deviceId(), names)
            .also { verificationHelpersCache.put(cacheKey, it, now()) }
    }

    /** Reports whether the emoji (or numbers) shown on both devices match. */
    suspend fun confirmVerification(matches: Boolean): Unit = withContext(Dispatchers.IO) {
        try {
            val controller = ensureVerificationController()
            if (matches) {
                // Set first: the other side may finish before approveVerification returns.
                _verificationFlow.value = VerificationFlow.Confirming
                controller.approveVerification()
            } else {
                controller.declineVerification()
            }
        } catch (error: Exception) {
            _verificationFlow.value = VerificationFlow.Failed(error.message)
        }
    }

    /** Cancels (or declines) the current verification request on both devices. */
    suspend fun cancelVerification(): Unit = withContext(Dispatchers.IO) {
        _verificationFlow.value = VerificationFlow.Idle
        try {
            verificationController?.cancelVerification()
        } catch (error: Exception) {
            android.util.Log.w(TAG, "Verification could not be cancelled", error)
        }
    }

    /** Clears a finished, cancelled or failed verification from the UI. */
    fun dismissVerification() {
        if (!_verificationFlow.value.inProgress) _verificationFlow.value = VerificationFlow.Idle
    }

    /**
     * Signs out: waits briefly for pending key-backup uploads, logs the session out on the homeserver
     * (unless [serverSide] is false because the server is unreachable), stops sync, closes every SDK
     * resource and deletes the local SDK/crypto stores, media cache and session preferences.
     */
    suspend fun logout(serverSide: Boolean = true) = withContext(Dispatchers.IO) {
        val sdk = client
        if (sdk != null && serverSide) {
            // Pushers outlive the access token on some servers; remove this device's while the session still works.
            PushRegistration.removePusher(appContext, this@MatrixRepository)
            LiveLocationSharing.get(appContext).stopAll()
            if (_backupState.value == BackupState.ENABLED || _backupUploading.value) {
                try {
                    // Ordinarily a brief grace for the last keys. After a recovery setup whose upload is
                    // still going in the background there is no grace to give up on: this device may hold
                    // the only copies, and signing out wipes them, so wait for the upload to settle (it
                    // ends on a connection error too, rather than hanging on a dead server).
                    val timeoutMs = backupWaitTimeoutMs(_backupUploading.value)
                    if (timeoutMs == null) encryption?.waitForBackupUploadSteadyState(null)
                    else withTimeoutOrNull(timeoutMs) { encryption?.waitForBackupUploadSteadyState(null) }
                } catch (error: Exception) {
                    android.util.Log.w(TAG, "Key backup did not settle before sign-out", error)
                }
            }
            sdk.logout()
        }
        val accounts = AccountRegistry.get(appContext)
        // From here on an interrupted sign-out is finished on the next start.
        accounts.leaving(accountId)
        stopSync()
        // Signed out without the server: nothing more leaves this device all the same.
        LiveLocationSharing.get(appContext).run { shares.value.forEach { drop(it.roomId) } }
        closeSessionResources()
        wipeLocalSession()
        PushRegistration.onSignedOut(appContext)
        MessageNotifier.clearAll(appContext)
        // A share waiting for a recipient may be meant for another account.
        if (!accounts.state.value.several) ShareTarget.clearAll(appContext)
        StreetMaps.forget(appContext)
        NotificationRouter.onSignedOut(appContext)
        accounts.left(accountId)
    }

    private fun wipeLocalSession() {
        // Discovery answers were this account's sign-in; the next one asks its own server afresh.
        discoveryCache.clear()
        appContext.filesDir.resolve(STORE_DIR).deleteStore()
        mediaFiles.clear()
        // The decrypted previews decoded from those files go too: in RAM they outlived sign-out,
        // readable by whoever signed in next on this process.
        forgetDecodedPictures()
        // The signed-out account's packs must not be shown to the next one.
        imagePackCache.clear()
        // Messages scheduled by the signed-out account must not go out from the next one.
        ScheduledMessages.get(appContext).clear()
        MessageReminders.get(appContext).clear()
        SnoozeReturns.clear(appContext)
        QuietHoursStore.get(appContext).clear()
        NudgeStore.get(appContext).clearDismissed()
        AppLock.get(appContext).onSignedOut(accountId)
        SendSettings.get(appContext).forgetSender(accountId)
        // Saved session, store key and anything older builds kept here. Under the sealed lock, so a save or a
        // migration already under way finishes first and is cleared with the rest, and one starting after
        // finds no session to keep anything for ([saveSealed] asks again under the same lock).
        synchronized(sealedLock) {
            check(prefs().edit().clear().commit()) { str(R.string.the_signed_out_session_could_not_be) }
            // And each sealed value's own file, which went with the session.
            SEALED_NAMES.forEach { sealedPrefs(it).edit().clear().commit() }
            // What they were last kept as goes with them: remembered, it would skip the next sign-in's first
            // save of the same text into the file just emptied.
            sealedTexts.clear()
        }
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(storeKeyAlias(accountId))
        // After the entry is gone, so nothing sealing meanwhile can have put the deleted key back in the cache:
        // a later sign-in on this same instance loads (or makes) its own key rather than sealing with a dead one.
        wrappingKeyCache.clear()
    }

    /**
     * Forgets the cached wrapping key and what the sealed values were last kept as, for a wipe that did not go
     * through this instance ([wipeAccount]: a sign-in given up, a sign-out finished on the next start). The files
     * and the Keystore entry are already gone by then; this is only so neither cache outlives them.
     */
    internal fun forgetSealedCaches() {
        wrappingKeyCache.clear()
        sealedTexts.clear()
    }

    private fun prefs() = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Saves the SDK session (tokens, user, device, homeserver) sealed with the Keystore key for cold starts. */
    private fun persistSession(session: Session) {
        val json = org.json.JSONObject()
            .put("accessToken", session.accessToken)
            .put("refreshToken", session.refreshToken)
            .put("userId", session.userId)
            .put("deviceId", session.deviceId)
            .put("homeserverUrl", session.homeserverUrl)
            .put("oauthData", session.oauthData)
            .put("slidingSyncVersion", session.slidingSyncVersion.name)
        check(prefs().edit().putString(KEY_SESSION, seal(json.toString().toByteArray())).commit()) {
            str(R.string.the_session_could_not_be_saved)
        }
    }

    private fun savedSession(): Session? {
        val sealed = prefs().getString(KEY_SESSION, null) ?: return null
        return try {
            val json = org.json.JSONObject(String(unseal(sealed)))
            fun optional(name: String) = if (json.isNull(name)) null else json.getString(name)
            Session(
                accessToken = json.getString("accessToken"),
                refreshToken = optional("refreshToken"),
                userId = json.getString("userId"),
                deviceId = json.getString("deviceId"),
                homeserverUrl = json.getString("homeserverUrl"),
                oauthData = optional("oauthData"),
                slidingSyncVersion = SlidingSyncVersion.valueOf(json.getString("slidingSyncVersion")),
            )
        } catch (error: Exception) {
            // E.g. the Keystore key was invalidated; the session can't be recovered, so sign in again.
            android.util.Log.w(TAG, "Saved session is unreadable", error)
            null
        }
    }

    /** The conversations on screen and how many ask for each (the app, a bubble); guarded by itself. */
    private val followedRooms = LinkedHashMap<String, Int>()
    private val followedRoomsLock = Mutex()

    /**
     * Has the homeserver tell all about [roomId] while it is on screen, until [unfollowRoom]: the list alone brings no
     * pinned messages.
     */
    internal fun followRoom(roomId: String) {
        synchronized(followedRooms) { followedRooms[roomId] = (followedRooms[roomId] ?: 0) + 1 }
        sendFollowedRooms()
    }

    internal fun unfollowRoom(roomId: String) {
        synchronized(followedRooms) {
            val left = (followedRooms[roomId] ?: return) - 1
            if (left > 0) followedRooms[roomId] = left else followedRooms.remove(roomId)
        }
        sendFollowedRooms()
    }

    /** The rows of the conversation list on screen, and those of them with nothing to show yet; guarded by [followedRooms]. */
    private var shownRooms = emptyList<String>()
    private var emptyRows = emptyList<String>()
    /** With the classic sync, all conversations without a time: following one has the SDK work out its latest message. */
    private var silentRooms = emptyList<String>()
    /** Rooms already backfilled once, eldest first out past [BACKFILLED_KEPT] so a huge account's list cannot grow it forever. */
    private val backfilled = LinkedHashSet<String>()
    private var backfill: Job? = null

    /**
     * The rows [roomIds] are on screen: where one has nothing to show, has the homeserver send its newest messages, and
     * if that doesn't help loads a little history, once, without the conversation being opened. The other rows are left
     * alone: the homeserver would send again what is known, such as the ring of a call that is over.
     */
    internal fun showRooms(roomIds: List<String>) {
        val empty = roomsToBackfill(roomIds, _joinedRooms.value, emptySet())
        val asks = synchronized(followedRooms) {
            // The same rows again still want a look where a change since may have left one of them stale.
            if (roomIds == shownRooms && roomIds.none { it in newestSuspect }) return
            shownRooms = roomIds
            (empty != emptyRows).also { emptyRows = empty }
        }
        if (asks) sendFollowedRooms()
        backfill?.cancel()
        if (roomIds.isEmpty()) return
        backfill = repositoryScope.launch(Dispatchers.IO) {
            // The subscription often brings the message by itself.
            delay(PREVIEW_WAIT_MS)
            for (id in roomsToBackfill(roomIds, _joinedRooms.value, synchronized(backfilled) { backfilled.toSet() })) {
                try {
                    client?.getRoom(id)?.use { room -> room.timeline().use { it.paginateBackwards(PREVIEW_EVENTS) } }
                    synchronized(backfilled) {
                        backfilled += id
                        while (backfilled.size > BACKFILLED_KEPT) backfilled.remove(backfilled.first())
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    android.util.Log.w(TAG, "No preview could be loaded", error)
                }
            }
            if (classicSync == null) return@launch
            // What was loaded just now, what couldn't be decrypted before, and what a change may have left stale.
            val undated = _joinedRooms.value.filter { it.lastTimestampMillis == null }.mapTo(HashSet()) { it.id }
            val unclear = roomIds.filterTo(HashSet()) { it in undated || it in newestSuspect || newestRead[it]?.encrypted == true }
            if (unclear.isNotEmpty()) {
                readNewest(unclear)
                refreshRooms(unclear)
            }
        }
    }

    // ---- Newest messages the SDK doesn't tell ----------------------------------------------------------------------

    /** Newest messages read from this phone's store, by room; see [readNewest]. */
    private val newestRead = java.util.concurrent.ConcurrentHashMap<String, NewestMessage>()

    /**
     * Conversations a classic sync changed without their summary explaining it, while the SDK may not be working
     * out latest messages: their newest message was not read then (see [newestCheck]), and is read when the
     * row is shown instead, so a message of one's own from elsewhere is not left stale where it can be seen.
     * Kept across a dropped connection and its restart, like [latestEventsLost]; only a read that finishes,
     * a summary that explains the change, or signing out takes one out.
     */
    private val newestSuspect = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Bumped on sign-out, so a read still in flight then doesn't put its suspects back for the next session. */
    @Volatile private var newestSuspectEpoch = 0

    /**
     * The SDK may no longer work out latest messages: it stops for the rest of the session when more than 500
     * conversations change at once, as they do in the first classic sync of a large account. That alone no longer
     * has every changed conversation's timeline read again; see [refreshSynced].
     */
    @Volatile private var latestEventsLost = false
    @Volatile private var newestSearch: Job? = null

    /**
     * Gives the conversations without a time theirs. The SDK works out the latest message of a conversation only when
     * something new arrives in it or it is followed, so one that had none when the app was last closed would stay so.
     */
    private suspend fun findNewestMessages() {
        fun undated() = synchronized(roomEntries) { roomEntries.filter { it.lastTimestampMillis == null }.map { it.id } }
        val tried = HashSet<String>()
        // Again a little later: a large account's list takes a while to fill.
        for (wait in NEWEST_SEARCHES_MS) {
            delay(wait)
            // Until what the list is being filled with is all there.
            roomEntriesLock.withLock { }
            // Some at a time: each brings a change, and too many at once is what makes the SDK stop. It goes on with those no longer followed.
            if (!latestEventsLost) for (silent in undated().filterNot { it in tried }.chunked(LATEST_EVENTS_AT_ONCE)) {
                synchronized(followedRooms) { silentRooms = silent }
                sendFollowedRooms()
                delay(PREVIEW_WAIT_MS)
            }
            while (true) {
                val next = undated().filterNot { it in tried }.take(SYNCED_AT_ONCE).toSet()
                if (next.isEmpty()) break
                tried += next
                readNewest(next)
                refreshRooms(next).join()
            }
        }
    }

    /** Reads the newest message of each of [roomIds] from what is stored here, without asking the server; [toMatrixRoom] shows it. */
    private suspend fun readNewest(roomIds: Collection<String>) = kotlinx.coroutines.coroutineScope {
        // Only a read that finishes settles a suspect conversation: one that timed out or failed is kept in
        // mind and tried again when its row is shown, not forgotten with its snippet still stale. Suspects
        // are taken out before reading and put back if unsettled, so a change that lands while a read is
        // in flight and marks the conversation suspect again is not settled by that older read.
        val epoch = newestSuspectEpoch
        val suspects = roomIds.filterTo(HashSet()) { newestSuspect.remove(it) }
        val settled = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        try {
            for (some in roomIds.chunked(NEWEST_AT_ONCE)) {
                some.map { id ->
                    launch {
                        try {
                            // Wrapped, so a timeout (null) is told from the store having nothing to show.
                            val read = withTimeoutOrNull(NEWEST_READ_MS) { Result.success(newestStored(id)) }
                            if (read != null) {
                                val newest = read.getOrNull()
                                if (newest != null) newestRead[id] = newest else newestRead -= id
                                settled += id
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            android.util.Log.w(TAG, "The newest message of a conversation could not be read", error)
                        }
                    }
                }.forEach { it.join() }
            }
        } finally {
            if (epoch == newestSuspectEpoch) newestSuspect += suspects - settled
        }
    }

    internal suspend fun newestStored(roomId: String): NewestMessage? = client?.getRoom(roomId)?.use { newestStored(it) }

    private suspend fun newestStored(room: Room): NewestMessage? {
        val configuration = TimelineConfiguration(
            TimelineFocus.Live(hideThreadedEvents = false), TimelineFilter.All, "newest-", DateDividerMode.MONTHLY, TimelineReadReceiptTracking.DISABLED, reportUtds = false,
        )
        return room.timelineWithConfiguration(configuration).use { timeline ->
            // The first call brings all there is.
            val stored = CompletableDeferred<List<TimelineDiff>>()
            val handle = timeline.addListener(object : TimelineListener {
                override fun onUpdate(diffs: List<TimelineDiff>) { stored.complete(diffs) }
            })
            handle.use {
                stored.await().flatMap(::timelineDiffItems).asReversed().firstNotNullOfOrNull { item -> item.asEvent()?.let(::newestMessage) }
            }
        }
    }

    /** [event] as the list would show it; null for what says nothing there, such as a change of the room's settings. */
    private fun newestMessage(event: org.matrix.rustcomponents.sdk.EventTimelineItem): NewestMessage? {
        val content = event.content
        val kind = (content as? TimelineItemContent.MsgLike)?.content?.kind
        if (kind is MsgLikeKind.Redacted) return null
        val text = describeFormatted(content, event.isOwn) ?: return null
        return NewestMessage(text, event.timestamp.toLong(), event.isOwn, encrypted = kind is MsgLikeKind.UnableToDecrypt)
    }

    private fun sendFollowedRooms() {
        repositoryScope.launch {
            // One at a time, so that the last change is also the last one sent.
            followedRoomsLock.withLock {
                val service = roomListService ?: return@withLock
                try {
                    service.setRoomSubscriptions(synchronized(followedRooms) { (followedRooms.keys + emptyRows + silentRooms).distinct() })
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    // Sync ended meanwhile; the next one asks again.
                    android.util.Log.w(TAG, "The open conversation could not be followed", error)
                }
            }
        }
    }

    private suspend fun startRoomList(sync: org.matrix.rustcomponents.sdk.SyncService) {
        val service = sync.roomListService()
        roomListService = service
        if (synchronized(followedRooms) { followedRooms.isNotEmpty() || emptyRows.isNotEmpty() }) sendFollowedRooms()
        roomListStateHandle = service.state(
            object : org.matrix.rustcomponents.sdk.RoomListServiceStateListener {
                override fun onUpdate(state: org.matrix.rustcomponents.sdk.RoomListServiceState) {
                    if (classicSync == null) {
                        _roomListServiceState.value = state
                        refreshListLoad()
                    }
                }
            },
        )
        val list = service.allRooms()
        roomList = list
        val generation = synchronized(roomEntries) { roomListGeneration }
        val began = android.os.SystemClock.elapsedRealtime()
        listFirstMs = null
        listFilledMs = null
        // A list already here (sync restarting) is not loading again; only a first list is.
        synchronized(roomEntries) {
            listBeganMs = began
            if (roomEntries.isEmpty()) {
                listPublished = false
                listSettled = false
            }
        }
        refreshListLoad()
        roomListLimit = ROOM_LIST_PAGE
        val result = list.entriesWithDynamicAdapters(
            // Further pages come once the server has said how many conversations there are, which the classic sync never does.
            if (classicSync != null) UInt.MAX_VALUE else ROOM_LIST_PAGE.toUInt(),
            object : org.matrix.rustcomponents.sdk.RoomListEntriesListener {
                override fun onUpdate(updates: List<RoomListEntriesUpdate>) {
                    val queuedMs = android.os.SystemClock.elapsedRealtime()
                    repositoryScope.launch {
                        // How long the diff waited for the repository scope's one thread: a long wait is
                        // something else (a conversion, a member fetch, the classic sync) holding it.
                        val waitedMs = android.os.SystemClock.elapsedRealtime() - queuedMs
                        if (waitedMs >= 100) {
                            android.util.Log.i(TAG, "10WH serial: room list diff waitedMs=$waitedMs updates=${updates.size} thread=${Thread.currentThread().name}")
                        }
                        // toMatrixRoom suspends: the lock keeps a later batch from starting on a stale list, and the
                        // batch works on a copy so a sign-out meanwhile can't be overwritten by a late result.
                        roomEntriesLock.withLock {
                            val current = synchronized(roomEntries) {
                                if (generation != roomListGeneration) return@withLock
                                roomEntries.toMutableList()
                            }
                            // A large account's list takes a while: what is ready is shown meanwhile, the newest first.
                            fun showSoFar() = synchronized(roomEntries) {
                                if (generation != roomListGeneration || current.size <= roomEntries.size) return
                                roomEntries.clear()
                                roomEntries.addAll(current)
                                listPublished = true
                                publishRooms(current)
                                if (listFirstMs == null) listFirstMs = android.os.SystemClock.elapsedRealtime() - began
                            }
                            val probe = ConversionProbe()
                            current.applyUpdates(updates, ::showSoFar, conversionDispatcher) { probed(probe) { listedRoom(it) } }
                            probe.summary("room list")?.let { android.util.Log.i(TAG, it) }
                            synchronized(roomEntries) {
                                if (generation != roomListGeneration) return@withLock
                                roomEntries.clear()
                                roomEntries.addAll(current)
                                listPublished = true
                                publishRooms(current)
                                if (listFilledMs == null && current.isNotEmpty()) listFilledMs = android.os.SystemClock.elapsedRealtime() - began
                            }
                            if (current.size >= ROOM_LIST_PAGE) askForMoreRooms(current.size)
                        }
                    }
                }
            },
        )
        roomEntriesResult = result
        val controller = result.controller()
        roomEntriesController = controller
        controller.setFilter(RoomListEntriesDynamicFilterKind.All(listOf(RoomListEntriesDynamicFilterKind.Joined, RoomListEntriesDynamicFilterKind.NonSpace, RoomListEntriesDynamicFilterKind.DeduplicateVersions)))
        roomEntriesHandle = result.entriesStream()
        // More pages are only handed out once the server has said how many conversations there are, however long that takes.
        val loading = list.loadingState(object : org.matrix.rustcomponents.sdk.RoomListLoadingStateListener {
            override fun onUpdate(state: org.matrix.rustcomponents.sdk.RoomListLoadingState) = onRoomsLoading(state, generation)
        })
        roomsLoadingHandle = loading.stateStream
        onRoomsLoading(loading.state, generation)
        startMessageRequests(list, generation)
    }

    private var moreRooms: Job? = null

    /** How many conversations the list may hold so far. */
    @Volatile private var roomListLimit = ROOM_LIST_PAGE

    /** How long it took from the start of the list to its first conversations, and to all that were on the phone. */
    @Volatile private var listFirstMs: Long? = null
    @Volatile private var listFilledMs: Long? = null

    /**
     * The SDK hands out no more than the pages asked for: the newest conversations first, then the rest, or filters and
     * search would miss what is further down. All the pages are asked for at once ([roomListTarget]): one at a time, a
     * large account's list was shown and laid out anew for every page of it, though the conversations were already on
     * the phone. The SDK may learn of more only after it has told of the newest: hence once more, a little later.
     */
    private fun askForMoreRooms(shown: Int) {
        // The classic sync's list already holds every conversation there is; asking it for pages is noise.
        if (classicSync != null) return
        fun ask() {
            val target = roomListTarget(shown, roomsOnServer, ROOM_LIST_PAGE)
            val pages = roomListPagesToAsk(target, roomListLimit, ROOM_LIST_PAGE)
            val controller = roomEntriesController ?: return
            // Only pages actually asked for count towards the limit: one that failed (or no controller
            // yet) left counted would stop the list short of its target for good, nothing asking again.
            var asked = 0
            while (asked < pages && runCatching { controller.addOnePage() }.isSuccess) asked++
            roomListLimit = minOf(target.toLong(), roomListLimit.toLong() + asked.toLong() * ROOM_LIST_PAGE).toInt()
        }
        ask()
        moreRooms?.cancel()
        moreRooms = repositoryScope.launch {
            delay(MORE_ROOMS_MS)
            ask()
        }
    }

    private fun onRoomsLoading(state: org.matrix.rustcomponents.sdk.RoomListLoadingState, generation: Int) {
        val count = (state as? org.matrix.rustcomponents.sdk.RoomListLoadingState.Loaded)?.maximumNumberOfRooms
            ?.coerceAtMost(Int.MAX_VALUE.toUInt())?.toInt() ?: return
        repositoryScope.launch {
            if (synchronized(roomEntries) { generation != roomListGeneration }) return@launch
            roomsOnServer = count
            refreshListLoad()
            askForMoreRooms(synchronized(roomEntries) { roomEntries.size })
        }
    }

    // ---- Message requests ------------------------------------------------------------------

    /** Follows the invitations: a list of their own, because the conversation list holds joined rooms only. */
    private suspend fun startMessageRequests(list: org.matrix.rustcomponents.sdk.RoomList, generation: Int) {
        val lock = Mutex()
        val entries = mutableListOf<MessageRequest>()
        val result = list.entriesWithDynamicAdapters(
            REQUESTS_SHOWN,
            object : org.matrix.rustcomponents.sdk.RoomListEntriesListener {
                override fun onUpdate(updates: List<RoomListEntriesUpdate>) {
                    repositoryScope.launch {
                        lock.withLock {
                            val probe = ConversionProbe()
                            entries.applyUpdates(updates, dispatcher = conversionDispatcher) { probed(probe) { toMessageRequest(it) } }
                            probe.summary("requests")?.let { android.util.Log.i(TAG, it) }
                            synchronized(roomEntries) {
                                if (generation == roomListGeneration) publishRequests(entries.toList())
                            }
                        }
                    }
                }
            },
        )
        requestEntriesResult = result
        requestEntriesController = result.controller().also {
            it.setFilter(RoomListEntriesDynamicFilterKind.All(listOf(RoomListEntriesDynamicFilterKind.Invite, RoomListEntriesDynamicFilterKind.NonSpace)))
        }
        requestEntriesHandle = result.entriesStream()
    }

    private suspend fun toMessageRequest(room: Room): MessageRequest {
        val info = try {
            room.roomInfo()
        } catch (error: Exception) {
            android.util.Log.w(TAG, "Invitation ${room.id()} unavailable", error)
            null
        }
        val inviter = info?.inviter
        val inviterName = inviter?.displayName?.takeIf { it.isNotBlank() } ?: inviter?.userId ?: str(R.string.someone)
        val direct = room.isDirect()
        return MessageRequest(
            roomId = room.id(),
            name = if (direct) inviterName else room.displayName().orEmpty().ifBlank { str(R.string.a_group) },
            direct = direct,
            encrypted = info?.encryptionState != uniffi.matrix_sdk_base.EncryptionState.NOT_ENCRYPTED,
            inviterId = inviter?.userId,
            inviterName = inviterName,
            inviterAvatarUrl = inviter?.avatarUrl,
            memberCount = info?.joinedMembersCount?.toInt() ?: 0,
        )
    }

    /** Caller holds the [roomEntries] monitor. Requests being answered are left out until sync drops them. */
    private fun publishRequests(entries: List<MessageRequest>) {
        requestEntries = entries
        val ids = entries.mapTo(HashSet()) { it.roomId }
        answeredRequests.retainAll(ids)
        val shown = entries.filter { it.roomId !in answeredRequests }
        // Answered here or on another device, or withdrawn.
        (_messageRequests.value.map { it.roomId } - ids).forEach { NotificationRouter.onRequestGone(appContext, it) }
        _messageRequests.value = shown
    }

    private suspend fun answerRequest(roomId: String, answer: suspend (Room) -> Unit) = withContext(Dispatchers.IO) {
        check(restore()) { str(R.string.sign_in_to_a_matrix_account_first) }
        synchronized(roomEntries) {
            answeredRequests += roomId
            publishRequests(requestEntries)
        }
        try {
            val room = requireClient().getRoom(roomId) ?: error(str(R.string.this_invitation_is_no_longer_there))
            room.use { answer(it) }
            NotificationRouter.onRequestGone(appContext, roomId)
        } catch (error: Throwable) {
            synchronized(roomEntries) {
                answeredRequests -= roomId
                publishRequests(requestEntries)
            }
            throw error
        }
    }

    /** Joins the conversation [roomId] invites to; the inviter sees that. */
    suspend fun acceptRequest(roomId: String) = answerRequest(roomId) { room ->
        // Accepted on another device a moment ago: nothing left to do.
        if (room.membership() != Membership.JOINED) room.join()
    }

    /** Turns the invitation down; for an invitation the SDK's leave() also forgets the conversation. */
    suspend fun declineRequest(roomId: String) = answerRequest(roomId) { room ->
        check(room.membership() != Membership.JOINED) { str(R.string.you_already_accepted_this_invitation) }
        room.leave()
    }

    /** Turns the invitation down and blocks [inviterId], also when the homeserver doesn't take a [report]. */
    suspend fun blockRequest(roomId: String, inviterId: String, report: Boolean) {
        if (report) reportSpam(roomId, inviterId) else blockUser(inviterId)
        declineRequest(roomId)
    }

    private suspend fun toMatrixRoom(room: Room): MatrixRoom {
        // Asked once: every room.id() is an FFI call handing a new string back, and this ran up to seven of them.
        val roomId = room.id()
        val info = try {
            room.roomInfo()
        } catch (error: Exception) {
            android.util.Log.w(TAG, "Room info unavailable for $roomId", error)
            null
        }
        val bridge = roomMarks.current().bridge(roomId)
        val sdkName = room.displayName().orEmpty().ifBlank { roomId }
        val contact = contactOf(room, roomId, info, bridge, sdkName)
        val matrixDirect = room.isDirect()
        val direct = matrixDirect || contact?.direct == true
        val latest = room.latestEvent()
        val counted = info?.numUnreadMessages?.toLong() ?: 0L
        val onServer = info?.notificationCount?.toLong() ?: 0L
        // The server goes on counting what a receipt for the conversation doesn't cover, such as replies in threads, which
        // are followed apart ([hasUnreadThread]). Its count says nothing once the newest message is read.
        val stale = counted == 0L && onServer > 0L && latest is LatestEventValue.Remote && hasReadSince(roomId, latest.timestamp.toLong())
        val unread = if (stale) 0L else maxOf(counted, onServer)
        val told = summarize(latest)
        val read = newestRead[roomId]?.takeIf { latest !is LatestEventValue.Local && it.timeMillis > (told.second ?: Long.MIN_VALUE) }
        val snippet = if (read != null) read.text else told.first
        val timestamp = read?.timeMillis ?: told.second
        val person = if (direct && contact == null) info?.heroes?.singleOrNull { it.userId != bridge?.botId } else null
        val matrixRoom = MatrixRoom(
            id = roomId,
            name = titleOf(sdkName, info, bridge, contact),
            // Not isEncrypted(), which asks the server: one conversation after another, that would hold up the whole list.
            encrypted = when (info?.encryptionState) {
                uniffi.matrix_sdk_base.EncryptionState.ENCRYPTED -> true
                uniffi.matrix_sdk_base.EncryptionState.NOT_ENCRYPTED -> false
                else -> askedEncryption.of(roomId, "") != null
            },
            direct = direct,
            directByBridge = direct && !matrixDirect,
            bridgedAccount = beeperAccount,
            lastMessage = snippet?.text,
            lastMessageSpans = snippet?.spans.orEmpty(),
            lastMessageFailed = (latest as? LatestEventValue.Local)?.state == uniffi.matrix_sdk_ui.LatestEventValueLocalState.CANNOT_BE_SENT,
            lastMessageOwn = if (read != null) read.own else latest is LatestEventValue.Local || (latest as? LatestEventValue.Remote)?.isOwn == true,
            lastMessageSending = latest is LatestEventValue.Local,
            lastTimestampMillis = timestamp,
            unreadCount = unread.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
            callActive = info?.hasRoomCall == true,
            callParticipants = info?.activeRoomCallParticipants.orEmpty(),
            callVideo = when (val consensus = info?.activeRoomCallConsensusIntent) {
                is RtcCallIntentConsensus.Full -> consensus.v1 == RtcCallIntent.VIDEO
                is RtcCallIntentConsensus.Partial -> consensus.intent == RtcCallIntent.VIDEO
                else -> false
            },
            pinned = info?.isFavourite == true,
            archived = info?.isLowPriority == true,
            markedUnread = info?.isMarkedUnread == true || hasUnreadThread(room, roomId, latest),
            dmUserId = if (direct) contact?.userId ?: person?.userId else null,
            avatarUrl = contactPictureOf(contact) ?: info?.avatarUrl ?: contact?.avatarUrl ?: person?.avatarUrl ?: person?.let { memberPictures.of(roomId, it.userId) },
            movedTo = info?.successorRoom?.roomId,
            people = info?.joinedMembersCount?.toInt() ?: 0,
            invited = info?.invitedMembersCount?.toInt() ?: 0,
            movedFrom = runCatching { room.predecessorRoom()?.roomId }.getOrNull(),
        )
        synchronized(locallyCreatedRooms) { locallyCreatedRooms.remove(matrixRoom.id) }
        return matrixRoom
    }

    /**
     * What the list calls the bridged conversation [roomId], and whether it is one with a single person; the SDK's own
     * name counts the bridge's accounts ("Maya, and 2 others"). Null for any other room, which the SDK names right.
     */
    internal suspend fun listedAs(roomId: String): Pair<String, Boolean>? = withContext(Dispatchers.IO) {
        try {
            val bridge = roomMarks.current().bridge(roomId) ?: return@withContext null
            client?.getRoom(roomId)?.use { room ->
                val info = room.roomInfo()
                val sdkName = room.displayName().orEmpty().ifBlank { roomId }
                val contact = contactOf(room, roomId, info, bridge, sdkName)
                titleOf(sdkName, info, bridge, contact) to (room.isDirect() || contact?.direct == true)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w(TAG, "No name for $roomId", error)
            null
        }
    }

    /** The picture the list shows for [roomId] (`mxc://` or a contact's), also before the list has been read. */
    internal suspend fun pictureOf(roomId: String): String? = withContext(Dispatchers.IO) {
        _joinedRooms.value.firstOrNull { it.id == roomId }?.avatarUrl ?: try {
            client?.getRoom(roomId)?.use { room ->
                val info = room.roomInfo()
                val bridge = roomMarks.current().bridge(roomId)
                val contact = contactOf(room, roomId, info, bridge, room.displayName().orEmpty().ifBlank { roomId })
                contactPictureOf(contact) ?: info.avatarUrl ?: contact?.avatarUrl
                    ?: if (room.isDirect()) info.heroes.singleOrNull()?.avatarUrl else null
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w(TAG, "No picture for $roomId", error)
            null
        }
    }

    /** The one person a bridged conversation is with, as it is shown. */
    private class Contact(val userId: String, val title: String, val avatarUrl: String?, val direct: Boolean)

    /** Bridges give a conversation with one person their picture, too; the one in the phone's contacts comes first. */
    private fun contactPictureOf(contact: Contact?): String? = contact?.let { BridgedContacts.of(it.userId)?.photo }

    /** [bridgedContact] of a room, with a name and a picture for them; [sdkName] is what the SDK calls the room. */
    private suspend fun contactOf(room: Room, roomId: String, info: org.matrix.rustcomponents.sdk.RoomInfo?, bridge: BridgedNetwork?, sdkName: String): Contact? {
        if (info == null || bridge == null) return null
        val found = bridgedPerson(info, bridge) ?: return null
        val hero = info.heroes.first { it.userId == found.userId }
        val known = BridgedContacts.of(hero.userId)
        // A summary often names people by their ID alone; who is in the room is kept here, without asking the server.
        // Reading twenty members to find them is only worth it while it can still settle the name or the picture:
        // once the server has been asked for one of those, it was asked because this reading found nothing for it,
        // and what the server answered (peeked below, in the title and the picture) is what is shown. Reading
        // them again on every conversion of such a conversation, for the rest of the session, settled nothing.
        // Peeked before any reading of the members: what the server already answered stands in for it.
        val peekedName = memberNames.peek(roomId, hero.userId)
        val peekedPicture = memberPictures.peek(roomId, hero.userId)
        val nameWanted = known == null && hero.displayName.isNullOrBlank() && !memberNames.asked(roomId, hero.userId)
        val pictureWanted = known?.photo == null && hero.avatarUrl == null && !memberPictures.asked(roomId, hero.userId)
        val member = if (nameWanted || pictureWanted) {
            try {
                room.membersNoSync().use { it.nextChunk(CONTACT_MEMBERS) }.orEmpty().firstOrNull { it.userId == hero.userId }
            } catch (error: Exception) {
                android.util.Log.w(TAG, "Members of $roomId unavailable", error)
                null
            }
        } else {
            null
        }
        val title = known?.name ?: contactTitle(hero.userId, hero.displayName, member?.displayName, sdkName, bridge.title)
            ?: peekedName
            // Only for one who would otherwise be shown by their ID: this asks the server, and the name comes later.
            ?: memberNames.of(roomId, hero.userId)
            ?: hero.userId
        return Contact(hero.userId, title, known?.photo ?: hero.avatarUrl ?: member?.avatarUrl ?: peekedPicture ?: memberPictures.of(roomId, hero.userId) ?: bridge.picture, saysDirect(bridge, hero.userId, beeperAccount))
    }

    private fun bridgedPerson(info: org.matrix.rustcomponents.sdk.RoomInfo, bridge: BridgedNetwork): NamedMember? = bridgedContact(
        info.heroes.map { NamedMember(it.userId, it.displayName) },
        (info.joinedMembersCount + info.invitedMembersCount - info.activeServiceMembersCount.coerceAtMost(info.joinedMembersCount)).toInt(),
        bridge,
        info.serviceMembers,
    )

    /** What a room is called: the SDK's [name], unless the room has none of its own and is bridged. */
    private fun titleOf(name: String, info: org.matrix.rustcomponents.sdk.RoomInfo?, bridge: BridgedNetwork?, contact: Contact?): String {
        if (info == null || bridge == null) return name
        // Some bridges name a conversation after the person in it: with their number, as long as they know no more.
        if (contact != null && info.rawName?.let(::phoneNumber)?.let { it == contactAddress(contact.userId) } == true) return BridgedContacts.of(contact.userId)?.name ?: contact.title
        if (!info.rawName.isNullOrBlank() || !info.canonicalAlias.isNullOrBlank()) return name
        if (contact != null) return contact.title
        return nameWithoutBot(
            name,
            hasOwnName = false,
            members = info.heroes.map { NamedMember(it.userId, BridgedContacts.name(it.userId, it.displayName)) },
            others = (info.joinedMembersCount + info.invitedMembersCount).toInt() - 2,
            botId = bridge.botId,
        )
    }

    /** Snippet + timestamp for the conversation list, Messages-style ("You: …" for own messages). */
    private fun summarize(latest: LatestEventValue): Pair<FormattedText?, Long?> = when (latest) {
        is LatestEventValue.Remote -> describeFormatted(latest.content, latest.isOwn) to latest.timestamp.toLong()
        is LatestEventValue.Local -> describeFormatted(latest.content, own = true) to latest.timestamp.toLong()
        // An invitation says nothing about when it was sent.
        is LatestEventValue.RemoteInvite -> FormattedText(str(R.string.invitation)) to null
        else -> null to null
    }

    internal fun describe(content: TimelineItemContent, own: Boolean): String? = describeFormatted(content, own)?.text

    private fun describeFormatted(content: TimelineItemContent, own: Boolean): FormattedText? {
        val written = ((content as? TimelineItemContent.MsgLike)?.content?.kind as? MsgLikeKind.Message)?.content?.msgType?.preview(own)
            ?: return describePlain(content, own)?.let { FormattedText(it) }
        if (!own) return written
        val whole = str(R.string.you_2, written.text)
        val shift = whole.length - written.text.length
        return FormattedText(whole, written.spans.map { it.copy(start = it.start + shift, end = it.end + shift) })
    }

    private fun describePlain(content: TimelineItemContent, own: Boolean): String? {
        if (content is TimelineItemContent.RtcNotification) {
            val kind = if (content.callIntent == CALL_INTENT_VIDEO) str(R.string.video_call) else str(R.string.voice_call)
            return when {
                content.activeMembers.isNotEmpty() -> if (content.callIntent == CALL_INTENT_VIDEO) str(R.string.video_call_in_progress) else str(R.string.voice_call_in_progress)
                content.declinedBy.isNotEmpty() -> str(R.string.call_declined)
                own -> str(R.string.you_2, kind)
                else -> kind
            }
        }
        unshownLine(content)?.let { return if (own) str(R.string.you_2, it) else it }
        val msgLike = content as? TimelineItemContent.MsgLike ?: return null
        val body = when (val kind = msgLike.content.kind) {
            is MsgLikeKind.Message -> messageSummary(kind.content.msgType)
            is MsgLikeKind.Sticker -> str(R.string.sticker)
            is MsgLikeKind.LiveLocation -> str(R.string.live_location)
            is MsgLikeKind.Poll -> pollSummary(kind.question)
            is MsgLikeKind.UnableToDecrypt -> str(R.string.encrypted_message)
            is MsgLikeKind.Redacted -> str(R.string.message_deleted)
            else -> null
        } ?: return null
        return if (own) str(R.string.you_2, body) else body
    }

    /** Conversations a classic sync's answer named, and when each was last converted for the list; see [SyncedRefreshGate]. */
    private val syncedGate = SyncedRefreshGate()
    /** The drain of [syncedGate], guarded by it. */
    private var syncedRefresh: Job? = null

    /**
     * [toMatrixRoom] for the conversation list, remembered by [syncedGate] from when the conversion
     * started: one that started before an answer settled may have read the state before the latest
     * message was worked out, however late it finished. Only conversions that go into the list count;
     * one made for a single conversation's own screen ([conversation]) leaves the list as it was, and
     * must not let the drain skip a conversation whose diff was dropped. A conversion that fails
     * remembers nothing.
     */
    private suspend fun listedRoom(room: Room): MatrixRoom {
        val startedAtMs = now()
        return toMatrixRoom(room).also { syncedGate.converted(it.id, startedAtMs) }
    }

    /**
     * Reads the conversations of a classic sync's answer again. The SDK's list drops its notice of a change when many
     * come at once ("Lag when receiving room info notable update"), and would show such a conversation as it was.
     * One the list already converted after the answer settled is not converted a second time, where the
     * newest-message check below still covers it; see [SyncedRefreshGate].
     */
    private fun refreshSynced(roomIds: List<String>) = synchronized(syncedGate) {
        syncedGate.queue(roomIds, now() + SYNCED_SETTLE_MS)
        if (syncedGate.isEmpty() || syncedRefresh != null) return@synchronized
        syncedRefresh = repositoryScope.launch {
            // The latest message of each is worked out after the answer is in.
            delay(SYNCED_SETTLE_MS)
            // One index and one paint schedule for the whole drain: a burst is dozens of chunks, and
            // neither finding a chunk's conversations nor painting them may cost a walk over every
            // conversation of the account each time. See [RoomIndex] and [SyncedPublishCoalescer].
            val index = synchronized(roomEntries) { RoomIndex(roomEntries) }
            val paints = SyncedPublishCoalescer()
            // What the drain did, logged at its end: whether the double conversion is the settle's
            // doing is measured here before the settle is touched. See [DrainProbe].
            val probe = DrainProbe()
            val drainBeganMs = android.os.SystemClock.elapsedRealtime()
            try {
                while (true) {
                    val onScreen = synchronized(followedRooms) { shownRooms.toSet() }
                    val chunk = synchronized(roomEntries) {
                        synchronized(syncedGate) {
                            syncedGate.take(
                                SYNCED_AT_ONCE,
                                listed = { index.room(roomEntries, it) != null },
                                // Skipping is covered only where the check below, run as unchanged, cannot
                                // let a stale snippet stand unmarked: with the latest events lost it marks
                                // the conversation suspect for when its row is shown, and with no time at
                                // all it reads the newest message now. Where neither holds, an answer is
                                // small enough that reading it again is cheap, and it is read as before.
                                // A row on screen is read again either way, so what is being looked at
                                // is never left to the suspect read.
                                maySkip = { id ->
                                    id !in onScreen &&
                                        (latestEventsLost || index.room(roomEntries, id)?.lastTimestampMillis == null)
                                },
                            ).also { if (it.roomIds.isEmpty()) syncedRefresh = null }
                        }
                    }
                    val next = chunk.roomIds
                    if (next.isEmpty()) break
                    // The summaries first: they say which conversations, if any, still need a timeline read for
                    // their newest message. Reading every changed one, as a lost latest-events queue once made
                    // this do for the rest of the session, is a timeline per typing notice and receipt.
                    // A skipped conversation is checked as unchanged (its shown and refreshed selves are
                    // the same, unless a diff landed meanwhile), so suspect marking is as it was.
                    fun listed(ids: Collection<String>) = synchronized(roomEntries) {
                        ids.mapNotNull { id -> index.room(roomEntries, id)?.let { id to it } }.toMap()
                    }
                    val shown = listed(next)
                    if (chunk.convert.isNotEmpty()) refreshRooms(chunk.convert, publish = false, index = index).join()
                    val refreshed = listed(next)
                    val toRead = mutableSetOf<String>()
                    for (id in next) {
                        val now = refreshed[id] ?: continue
                        val before = shown[id]
                        // The SDK's own newest message has passed the one read here: that one is no longer kept.
                        if (now.lastTimestampMillis != null && newestRead[id]?.let { now.lastTimestampMillis > it.timeMillis } == true) newestRead -= id
                        when (newestCheck(
                            before?.lastTimestampMillis, before?.unreadCount, before?.lastMessage,
                            now.lastTimestampMillis, now.unreadCount, now.lastMessage,
                            latestEventsLost, storeRead = newestRead.containsKey(id),
                        )) {
                            NewestCheck.NOW -> toRead += id
                            // Unexplained, but not worth a timeline until the row is shown; see [newestSuspect].
                            NewestCheck.WHEN_SHOWN -> newestSuspect += id
                            NewestCheck.NONE -> newestSuspect -= id
                        }
                    }
                    if (toRead.isNotEmpty()) {
                        readNewest(toRead)
                        refreshRooms(toRead, publish = false, index = index).join()
                    }
                    // Judged on what the chunk finally holds, timeline reads included: a read that gives
                    // back the snippet already shown is no change, and paints nothing.
                    val settled = if (toRead.isEmpty()) refreshed else listed(next)
                    val changed = settled.any { (id, now) -> now != shown[id] }
                    val painted = paints.onChunk(changed, drained = syncedGate.isEmpty())
                    probe.onChunk(chunk, timelinesRead = toRead.size, painted = painted)
                    if (painted) {
                        synchronized(roomEntries) { publishRooms(roomEntries.toList()) }
                    }
                }
            } finally {
                // However the drain ends, a change it already made is not left unpainted.
                if (paints.finish()) {
                    probe.onPaint()
                    synchronized(roomEntries) { publishRooms(roomEntries.toList()) }
                }
                probe.summary(
                    wallMs = android.os.SystemClock.elapsedRealtime() - drainBeganMs,
                    settleMs = SYNCED_SETTLE_MS,
                )?.let { android.util.Log.i(TAG, it) }
            }
        }
    }

    /** [convert] timed into [probe]; see [ConversionProbe]. The answer and any failure pass through as they were. */
    private suspend fun <T> probed(probe: ConversionProbe, convert: suspend () -> T): T {
        val startedMs = android.os.SystemClock.elapsedRealtime()
        val startedThread = Thread.currentThread().name
        try {
            return convert()
        } finally {
            probe.record(startedThread, Thread.currentThread().name, startedMs, android.os.SystemClock.elapsedRealtime())
        }
    }

    /**
     * A member fetch timed, logged only when it is slow: these ask the server from the repository scope's
     * one thread, eight at a time in name, so a slow one either blocks that thread or suspends off it.
     * A finishing thread different from the starting one is a fetch that suspended and resumed elsewhere.
     * No room or user is named.
     */
    private suspend fun <T> timedMemberFetch(kind: String, fetch: suspend () -> T): T {
        val startedMs = android.os.SystemClock.elapsedRealtime()
        val startedThread = Thread.currentThread().name
        try {
            return fetch()
        } finally {
            val tookMs = android.os.SystemClock.elapsedRealtime() - startedMs
            if (tookMs >= 100) {
                val finishedThread = Thread.currentThread().name
                val thread = if (finishedThread == startedThread) startedThread else "$startedThread->$finishedThread"
                android.util.Log.i(TAG, "10WH serial: member $kind tookMs=$tookMs thread=$thread")
            }
        }
    }

    /** The other person's own picture, asked of the server where the room's summary and the store have none. */
    private val memberPictures = MemberDetails(repositoryScope, { roomId, userId ->
        timedMemberFetch("picture") { client?.getRoom(roomId)?.use { it.memberAvatarUrl(userId) } }
    }, arrived = ::refreshSoon)

    /** The same for their name. */
    private val memberNames = MemberDetails(repositoryScope, { roomId, userId ->
        timedMemberFetch("name") { client?.getRoom(roomId)?.use { it.memberDisplayName(userId) }?.takeIf { it.isNotBlank() } }
    }, arrived = ::refreshSoon)

    /** Something for the encrypted ones of the rooms that sync didn't say it of. */
    private val askedEncryption = MemberDetails(repositoryScope, { roomId, _ ->
        timedMemberFetch("encryption") { client?.getRoom(roomId)?.use { room -> "encrypted".takeIf { room.isEncrypted() } } }
    }, arrived = ::refreshSoon)

    private val refreshWanted = LinkedHashSet<String>()
    private val refreshCadence = RefreshSoonCadence()

    /**
     * [refreshRoom], together with others that ask for it at about the same time. How long they gather adapts
     * to whether they keep coming; see [RefreshSoonCadence].
     */
    private fun refreshSoon(roomId: String) = synchronized(refreshWanted) {
        refreshWanted += roomId
        if (refreshWanted.size > 1) return@synchronized
        val windowMs = refreshCadence.windowMs(now())
        repositoryScope.launch {
            delay(windowMs)
            val gathered = synchronized(refreshWanted) { refreshWanted.toSet().also { refreshWanted.clear() } }
            refreshCadence.flushed(now(), gathered.size)
            refreshRooms(gathered)
        }
    }

    /**
     * Re-reads one room's summary (e.g. after a read receipt) without waiting for the next list diff. The summary is
     * read under [roomEntriesLock], like list diffs are: read outside it, a summary taken just before sync applied
     * the receipt could be published after (and over) the diff carrying the cleared count, leaving the badge stuck.
     */
    private fun refreshRoom(roomId: String) { refreshRooms(setOf(roomId)) }

    /**
     * [refreshRoom] for many at once: the list is put together once, not once for every room of a large account.
     * Without [publish] the caller puts the list together itself, once it has done whatever else the batch needs.
     * A caller draining many batches passes its [index], so putting a batch back is a lookup a room rather
     * than a walk over the whole list; either way, a room that reads as it already did changes nothing and
     * paints nothing.
     */
    private fun refreshRooms(roomIds: Set<String>, publish: Boolean = true, index: RoomIndex? = null): Job {
        return repositoryScope.launch {
            roomEntriesLock.withLock {
                val updated = HashMap<String, MatrixRoom>()
                val probe = ConversionProbe()
                roomIds.toList().convertInSteps(convert = { roomId ->
                    probed(probe) {
                        try {
                            client?.getRoom(roomId)?.use { listedRoom(it) }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            android.util.Log.w(TAG, "Could not refresh $roomId", error)
                            null
                        }
                    }
                }, dispatcher = conversionDispatcher) { rooms, _ -> for (room in rooms) if (room != null) updated[room.id] = room }
                probe.summary("refresh")?.let { android.util.Log.i(TAG, it) }
                synchronized(roomEntries) {
                    var changed = false
                    if (index != null) {
                        for (room in updated.values) if (index.replace(roomEntries, room)) changed = true
                    } else {
                        for (place in roomEntries.indices) {
                            val room = updated[roomEntries[place].id] ?: continue
                            if (room != roomEntries[place]) {
                                roomEntries[place] = room
                                changed = true
                            }
                        }
                    }
                    if (changed && publish) publishRooms(roomEntries.toList())
                }
            }
        }
    }

    private fun mergeLocallyCreatedRooms(rooms: List<MatrixRoom>): List<MatrixRoom> {
        synchronized(locallyCreatedRooms) {
            val deduped = LinkedHashMap<String, MatrixRoom>(rooms.size)
            for (room in rooms) deduped[room.id] = room
            for (local in locallyCreatedRooms.values) deduped.putIfAbsent(local.id, local)
            return deduped.values.toList()
        }
    }

    /**
     * Publishes the conversation list (caller holds the [roomEntries] monitor) with the local changes sync hasn't
     * echoed back yet: tags and unread state set here, conversations being deleted. A pending change is dropped
     * once the room shows it, or after [PENDING_ROOM_FLAGS_MS] when sync never does (a newer change elsewhere won).
     */
    private fun publishRooms(rooms: List<MatrixRoom>) {
        val marks = roomMarks.current()
        val classic = classicSync != null
        // Nothing pending over the list and the very conversations last published, under the same
        // marks: the list shown is already this one, and putting it together again is several walks
        // over every conversation (dedupe, marks, replaced scan, sort) for no change. See
        // [PublishedRoomsCache]. The load state is still re-read, as its other inputs may have moved.
        if (pendingRemovals.isEmpty() && pendingRoomFlags.isEmpty() &&
            synchronized(locallyCreatedRooms) { locallyCreatedRooms.isEmpty() } &&
            publishedRooms.isNoOp(rooms, marks, classic)
        ) {
            refreshListLoad()
            return
        }
        val merged = mergeLocallyCreatedRooms(rooms)
        if (pendingRemovals.isNotEmpty()) pendingRemovals.retainAll(merged.mapTo(HashSet(merged.size)) { it.id })
        val at = now()
        pendingRoomFlags.values.removeAll { at - it.sinceMillis > PENDING_ROOM_FLAGS_MS }
        _joinedRooms.value = merged.mapNotNull { listed ->
            if (listed.id in pendingRemovals) return@mapNotNull null
            val room = marks.applyTo(listed)
            val pending = pendingRoomFlags[room.id] ?: return@mapNotNull room
            val shown = pending.applyTo(room)
            if (shown == room) pendingRoomFlags.remove(room.id)
            shown
        }.let(::withReplaced).let { if (classic) newestFirst(it) else it }
        // Only a publish nothing was pending over may stand for the next one; a pending removal or
        // flag, or a locally created conversation merged in, colours the output in ways the cache
        // does not model, so those publishes are forgotten rather than remembered wrong.
        if (pendingRemovals.isEmpty() && pendingRoomFlags.isEmpty() &&
            synchronized(locallyCreatedRooms) { locallyCreatedRooms.isEmpty() }
        ) {
            publishedRooms.remember(rooms, marks, classic)
        } else {
            publishedRooms.clear()
        }
        refreshListLoad()
    }

    /**
     * Re-reads [listLoad] from what is known now. Called wherever one of its inputs moves: a publish
     * of the list, the homeserver's count, the sync state, the spaces. While more is expected and the
     * list has stopped growing for [LIST_SETTLE_MS], it settles to ready rather than claiming forever
     * that more is coming (a space the list never counts would do that). Transitions are logged with
     * how long the list took to get there, the perceived-speed counterpart of listFirstMs/listFilledMs.
     */
    private fun refreshListLoad() {
        val loaded: Int
        val next: ConversationListLoad
        synchronized(roomEntries) {
            loaded = roomEntries.size
            val state = _roomListServiceState.value
            next = conversationListLoad(
                published = listPublished,
                loaded = loaded,
                roomsOnServer = roomsOnServer,
                spaces = joinedSpaces.spaces.value.size,
                pageSize = ROOM_LIST_PAGE,
                running = state == org.matrix.rustcomponents.sdk.RoomListServiceState.RUNNING,
                failed = state == org.matrix.rustcomponents.sdk.RoomListServiceState.ERROR ||
                    state == org.matrix.rustcomponents.sdk.RoomListServiceState.TERMINATED,
                settled = listSettled,
            )
            if (next != _listLoad.value) {
                _listLoad.value = next
                val afterMs = if (listBeganMs == 0L) -1 else android.os.SystemClock.elapsedRealtime() - listBeganMs
                android.util.Log.i(TAG, "10WH perceived: list state=$next loaded=$loaded server=${roomsOnServer ?: -1} afterMs=$afterMs")
            }
            // Partial settles once growth stops; Loading while sync runs settles much later, so a
            // room list that never hands anything over cannot leave skeleton rows up for good.
            val settleMs = when {
                next == ConversationListLoad.Partial -> LIST_SETTLE_MS
                next == ConversationListLoad.Loading &&
                    state == org.matrix.rustcomponents.sdk.RoomListServiceState.RUNNING -> LIST_LOADING_SETTLE_MS
                else -> {
                    listSettleJob?.cancel()
                    listSettleJob = null
                    listSettleForLoaded = -1
                    return
                }
            }
            if (listSettleJob?.isActive == true && listSettleForLoaded == loaded) return
            listSettleJob?.cancel()
            listSettleForLoaded = loaded
            val generation = roomListGeneration
            listSettleJob = repositoryScope.launch {
                delay(settleMs)
                synchronized(roomEntries) {
                    if (generation == roomListGeneration && roomEntries.size == loaded) {
                        listPublished = true
                        listSettled = true
                    } else {
                        return@launch
                    }
                }
                refreshListLoad()
            }
        }
    }

    /** Shows [change] on [roomIds] at once, runs [action] on each room, and takes the change back if one fails. */
    private suspend fun updateRooms(
        roomIds: List<String>,
        change: (PendingRoomFlags) -> PendingRoomFlags,
        action: suspend (Room) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val sdk = requireClient()
        synchronized(roomEntries) {
            for (id in roomIds) pendingRoomFlags[id] = change(pendingRoomFlags[id] ?: PendingRoomFlags())
            publishRooms(roomEntries.toList())
        }
        try {
            for (id in roomIds) {
                val room = sdk.getRoom(id) ?: error(str(R.string.conversation_is_unavailable))
                room.use { action(it) }
            }
        } catch (error: Throwable) {
            synchronized(roomEntries) {
                roomIds.forEach { pendingRoomFlags.remove(it) }
                publishRooms(roomEntries.toList())
            }
            throw error
        }
    }

    /**
     * Archives conversations (the `m.lowpriority` tag) out of the main list, or brings them back. New messages
     * keep an archived conversation archived; its notifications follow its push rules as before. The SDK drops
     * the `m.favourite` tag when it sets `m.lowpriority`, so archiving unpins.
     *
     * On Beeper it is Beeper's own archive instead, where there is one: a newer message brings the conversation back,
     * with the pin it had; see [RoomMarkStore.setArchived].
     */
    suspend fun setArchived(roomIds: List<String>, archived: Boolean) =
        updateRooms(roomIds, { it.copy(archived = archived, pinned = if (archived) false else it.pinned, sinceMillis = now()) }) { room ->
            roomMarks.setArchived(
                room.id(), archived, latest = _joinedRooms.value.find { it.id == room.id() }?.lastTimestampMillis,
                lowPriority = { room.roomInfo().isLowPriority }, setLowPriority = { room.setIsLowPriority(it, null) },
            )
        }

    /** Pins conversations to the top of the list (the `m.favourite` tag, which replaces `m.lowpriority`), or unpins them. */
    suspend fun setPinned(roomIds: List<String>, pinned: Boolean) {
        // Read before the change is shown: a pinned conversation no longer counts as archived.
        val archived = _joinedRooms.value.filter { it.archived }.mapTo(HashSet()) { it.id }
        updateRooms(roomIds, { it.copy(pinned = pinned, archived = if (pinned) false else it.archived, sinceMillis = now()) }) { room ->
            if (pinned && room.id() in archived) roomMarks.setDone(room.id(), false, latest = null)
            room.setIsFavourite(pinned, null)
        }
    }

    /** Marks conversations unread (`m.marked_unread`), or read: flag cleared and a read receipt on the newest event. */
    suspend fun setMarkedUnread(roomIds: List<String>, unread: Boolean) =
        updateRooms(roomIds, { it.copy(unread = unread, sinceMillis = now()) }) { room ->
            room.setUnreadFlag(unread)
            if (!unread) {
                room.markAsRead(readReceipt())
                readUpToHere { room.markAsRead(ReceiptType.FULLY_READ) }
                val id = room.id()
                threadReads.markAllRead(id, System.currentTimeMillis())
                AccountRegistry.get(appContext).state.value.accounts.forEach { MessageNotifier.cancel(AccountContext(appContext, it.id), id) }
            }
        }

    /** [setRoomMuted] for several conversations. */
    suspend fun setRoomsMuted(roomIds: List<String>, muted: Boolean) {
        for (id in roomIds) setRoomMuted(id, muted)
    }

    /** Deletes conversations from this account: leaves each room and forgets it, so it is gone from every device's list. */
    suspend fun deleteConversations(roomIds: List<String>) = withContext(Dispatchers.IO) {
        val sdk = requireClient()
        synchronized(roomEntries) {
            pendingRemovals += roomIds
            publishRooms(roomEntries.toList())
        }
        try {
            for (id in roomIds) {
                val room = sdk.getRoom(id) ?: continue
                room.use {
                    if (it.membership() != Membership.LEFT && it.membership() != Membership.BANNED) it.leave()
                    it.forget()
                }
                synchronized(locallyCreatedRooms) { locallyCreatedRooms.remove(id) }
                MessageNotifier.cancel(appContext, id)
            }
        } catch (error: Throwable) {
            synchronized(roomEntries) {
                pendingRemovals -= roomIds.toSet()
                publishRooms(roomEntries.toList())
            }
            throw error
        }
    }

    /** Blocks [userId] (adds them to `m.ignored_user_list`): their messages stop reaching this account. */
    suspend fun blockUser(userId: String) = withContext(Dispatchers.IO) {
        val sdk = requireClient()
        _ignoredUsers.value = _ignoredUsers.value + userId
        try {
            sdk.ignoreUser(userId)
        } catch (error: Throwable) {
            _ignoredUsers.value = _ignoredUsers.value - userId
            throw error
        }
    }

    /**
     * Messages' Report spam on a DM: the room is reported to the homeserver (MSC4151 `reportRoom`) and the other
     * person is blocked. A homeserver without room reporting still gets the block.
     */
    suspend fun reportSpam(roomId: String, userId: String) = withContext(Dispatchers.IO) {
        val sdk = requireClient()
        sdk.getRoom(roomId)?.use { room ->
            runCatching { room.reportRoom("Spam") }.onFailure { android.util.Log.w(TAG, "Room report for $roomId not accepted", it) }
        }
        blockUser(userId)
    }

    suspend fun unblockUser(userId: String) = withContext(Dispatchers.IO) {
        val sdk = requireClient()
        _ignoredUsers.value = _ignoredUsers.value - userId
        try {
            sdk.unignoreUser(userId)
        } catch (error: Throwable) {
            _ignoredUsers.value = _ignoredUsers.value + userId
            throw error
        }
    }

    /** Re-reads the blocked users the client holds for this account and returns them. */
    internal suspend fun refreshIgnoredUsers(): Set<String> = withContext(Dispatchers.IO) {
        val sdk = requireClient()
        val ignored = sdk.ignoredUsers().toSet()
        if (client === sdk) _ignoredUsers.value = ignored
        ignored
    }

    /**
     * Global account data as the server holds it. The SDK's copy (`Client.accountData`) is the store's, which only
     * learns of a write once sync echoes it back, so a value written a moment ago would be missing; the
     * client-server API answers with the written content at once. The SDK's copy is the fallback offline.
     */
    private suspend fun accountDataJson(type: String): org.json.JSONObject? {
        val client = requireClient()
        val fromServer = serverAccountDataJson(type)
        if (fromServer.isSuccess) return fromServer.getOrNull()
        return client.accountData(type)?.let { json -> runCatching { org.json.JSONObject(json) }.getOrNull() }
    }

    private suspend fun serverAccountDataJson(type: String): Result<org.json.JSONObject?> {
        val client = requireClient()
        return runCatching {
            val (code, body) = clientApi("GET", "/_matrix/client/v3/user/${encodePath(client.userId())}/account_data/${encodePath(type)}", null)
            when {
                code in 200..299 -> org.json.JSONObject(body)
                code == 404 -> null
                else -> error("HTTP $code")
            }
        }
    }

    // ---- Contact names for other devices (account data dev.send.contact_names, ContactNames.kt) --------------------

    private val _sharingContactNames = MutableStateFlow(false)
    private var contactNamesJob: Job? = null
    /** One write at a time, and none after sharing was turned off. */
    private val contactNamesLock = Mutex()

    private fun contactNamesState(): org.json.JSONObject? =
        loadSealed(KEY_CONTACT_NAMES)?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }?.takeIf { it.has("key") }

    internal val contactNames: ContactNamesSharing = object : ContactNamesSharing {
        override val on: StateFlow<Boolean>
            get() {
                repositoryScope.launch { _sharingContactNames.value = contactNamesState() != null }
                return _sharingContactNames.asStateFlow()
            }

        override suspend fun turnOn(recoveryKeyOrPassphrase: String) = contactNamesAlone {
            fun failed(text: Int): Nothing = error(str(text))
            suspend fun stored(type: String) = serverAccountDataJson(type).getOrThrow() ?: failed(R.string.contact_names_no_backup)
            val keyId = stored("m.secret_storage.default_key").optString("key")
            val info = stored("m.secret_storage.key.$keyId")
            val secret = stored(BACKUP_SECRET).optJSONObject("encrypted")?.optJSONObject(keyId) ?: failed(R.string.contact_names_no_backup)
            val key = secretStorageKey(recoveryKeyOrPassphrase, info) ?: failed(R.string.contact_names_wrong_key)
            val backup = decryptSecret(key, BACKUP_SECRET, secret) ?: failed(R.string.contact_names_wrong_key)
            saveSealed(
                KEY_CONTACT_NAMES,
                org.json.JSONObject()
                    .put("key", java.util.Base64.getEncoder().encodeToString(contactNamesKey(java.util.Base64.getDecoder().decode(backup))))
                    // Which backup that key was: a new one leaves the other devices unable to read what this one writes.
                    .put("backup", secret.optString("ciphertext"))
                    .toString(),
            )
            _sharingContactNames.value = true
            writeContactNames()
        }

        override suspend fun turnOff() = contactNamesAlone {
            // Account data can't be deleted; an empty one says there is nothing.
            requireClient().setAccountData(CONTACT_NAMES_TYPE, "{}")
            saveSealed(KEY_CONTACT_NAMES, "{}")
            _sharingContactNames.value = false
        }
    }

    private suspend fun contactNamesAlone(work: suspend () -> Unit) = withContext(Dispatchers.IO) { contactNamesLock.withLock { work() } }

    private fun shareContactNamesSoon() {
        repositoryScope.launch {
            contactNamesJob?.cancel()
            contactNamesJob = launch {
                delay(CONTACT_NAMES_AFTER_MS)
                try {
                    contactNamesAlone { writeContactNames() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    android.util.Log.w(TAG, "Contact names not shared: ${error.javaClass.simpleName}")
                }
            }
        }
    }

    /** Writes the names for the people in the iMessage chats, if they differ from what was written last. */
    private suspend fun writeContactNames() {
        val sdk = client ?: return
        val state = contactNamesState() ?: return
        // Without the permission, or before they are read, what was shared stays as it is.
        val contacts = BridgedContacts.all(appContext) ?: return
        val stored = serverAccountDataJson(BACKUP_SECRET).getOrThrow()?.optJSONObject("encrypted") ?: return
        if (stored.keys().asSequence().none { stored.optJSONObject(it)?.optString("ciphertext") == state.getString("backup") }) {
            saveSealed(KEY_CONTACT_NAMES, "{}")
            _sharingContactNames.value = false
            return
        }
        val rooms = _joinedRooms.value.filter { it.bridge?.id?.contains("imessage") == true }
        val people = HashSet<String>()
        for (listed in rooms) {
            sdk.getRoom(listed.id)?.use { room ->
                room.roomInfo().heroes.forEach { people += it.userId }
                // What is kept here, without asking the server about each chat.
                runCatching { room.membersNoSync().use { it.nextChunk(PEOPLE_PER_ROOM) }.orEmpty().forEach { people += it.userId } }
            }
            yield()
        }
        val names = sharedNames(people, contacts)
        val mark = java.security.MessageDigest.getInstance("SHA-256").digest(names.toString().toByteArray()).joinToString("") { "%02x".format(it) }
        if (mark == state.optString("sent")) return
        val key = java.util.Base64.getDecoder().decode(state.getString("key"))
        sdk.setAccountData(CONTACT_NAMES_TYPE, sealContactNames(key, sdk.userId(), names).toString())
        saveSealed(KEY_CONTACT_NAMES, state.put("sent", mark).toString())
    }

    // ---- Chat themes, timed mutes and snoozes (account data dev.send.chats) ----------------------------------------

    /** Re-reads [chatSettings] from the server; offline, what this process last knew or the store's copy stands. */
    suspend fun refreshChatSettings(): Map<String, ChatSettings> = withContext(Dispatchers.IO) {
        val sdk = requireClient()
        chatSettingsLock.withLock {
            readChatSettings().also {
                if (client === sdk) {
                    showChatSettings(it)
                    chatSettingsReadAt = sdk to android.os.SystemClock.elapsedRealtime()
                }
            }
        }
    }

    private suspend fun readChatSettings(): Map<String, ChatSettings> =
        serverAccountDataJson(CHAT_SETTINGS_EVENT_TYPE).fold(
            onSuccess = { parseChatSettings(it) },
            onFailure = { _chatSettings.value ?: parseChatSettings(requireClient().accountData(CHAT_SETTINGS_EVENT_TYPE)) },
        )

    private fun showChatSettings(settings: Map<String, ChatSettings>) {
        _chatSettings.value = settings
        SnoozeReturns.schedule(appContext, settings)
    }

    /** Changes what is kept for [roomIds], on top of the server's copy: another device may have changed it meanwhile. */
    private suspend fun updateChatSettings(roomIds: Collection<String>, change: (roomId: String, ChatSettings) -> ChatSettings) = withContext(Dispatchers.IO) {
        val sdk = requireClient()
        fun changed(from: Map<String, ChatSettings>) =
            (from + roomIds.associateWith { change(it, from[it] ?: ChatSettings()) }).filterValues { it != ChatSettings() }
        chatSettingsLock.withLock {
            // Shown at once; taken back if the server refuses it.
            val before = _chatSettings.value
            if (before != null) _chatSettings.value = changed(before)
            try {
                val next = changed(readChatSettings())
                sdk.setAccountData(CHAT_SETTINGS_EVENT_TYPE, chatSettingsJson(next))
                if (client === sdk) showChatSettings(next)
            } catch (failure: Throwable) {
                if (client === sdk) _chatSettings.value = before
                throw failure
            }
        }
    }

    internal val wallpaperPhotos = WallpaperPhotos(appContext)

    internal suspend fun setChatLook(roomId: String, look: ChatLook) {
        updateChatSettings(listOf(roomId)) { _, chat -> chat.copy(theme = look.theme.name.takeIf { look.theme != ChatTheme.Default }, wallpaper = look.wallpaper) }
        _chatSettings.value?.let { all -> wallpaperPhotos.keepOnly(all.values.mapNotNull { it.wallpaper }) }
    }

    internal suspend fun setTranslateOffer(roomId: String, offer: TranslateOffer) = updateChatSettings(listOf(roomId)) { _, chat -> chat.copy(translate = offer) }

    /** "Mute for…": silences message notifications of [roomIds] until [untilMillis]; null ends that. */
    internal suspend fun setMutedUntil(roomIds: List<String>, untilMillis: Long?) {
        updateChatSettings(roomIds) { _, chat -> chat.copy(mutedUntilMillis = untilMillis) }
        if (untilMillis != null) roomIds.forEach { MessageNotifier.cancel(appContext, it) }
    }

    /** Takes [roomIds] out of the list for as long as [choice] says; null brings them back now. */
    internal suspend fun snooze(roomIds: List<String>, choice: SnoozeFor?) {
        check(restore()) { str(R.string.sign_in_to_a_matrix_account_first) }
        val snoozes = if (choice == null) emptyMap() else roomIds.associateWith { snoozeOf(conversation(it), choice) }
        updateChatSettings(roomIds) { id, chat -> chat.copy(snooze = snoozes[id]) }
        if (choice != null) roomIds.forEach { MessageNotifier.cancel(appContext, it) }
    }

    /** Notes for every device what became of snoozes that ran out ([ended], from those they were), unless they were changed since. */
    internal suspend fun endSnoozes(ended: Map<String, Pair<Snooze, Snooze?>>) =
        updateChatSettings(ended.keys) { id, chat -> if (chat.snooze == ended.getValue(id).first) chat.copy(snooze = ended.getValue(id).second) else chat }

    /** One conversation as the list shows it, also while there is no list; null when this account isn't in it. */
    internal suspend fun conversation(roomId: String): MatrixRoom? = withContext(Dispatchers.IO) {
        requireClient().getRoom(roomId)?.use { room -> if (room.membership() == Membership.JOINED) roomMarks.shown(toMatrixRoom(room)) else null }
    }

    /**
     * Follows what other devices change, while Send is on screen: sync brings it into the store without saying so.
     * The account on screen is read every [CHAT_SETTINGS_FOLLOW_MS], as before. An account that isn't on screen
     * backs off while nothing changes ([chatSettingsFollowDelay]): its themes, mutes and snoozes only feed the
     * list of all accounts and its notifications, and a notification re-reads them itself when they are stale
     * ([isHeldBack]), so a quiet account needn't be re-read six times a minute alongside every other one.
     * Switching to it starts this again on screen, reading at once.
     */
    internal suspend fun followChatSettings(onScreen: Boolean = true) {
        var wait = CHAT_SETTINGS_FOLLOW_MS
        while (true) {
            val changed = catchUpChatSettings()
            wait = chatSettingsFollowDelay(wait, changed = changed, onScreen = onScreen)
            delay(wait)
        }
    }

    /** Whether what is shown changed. */
    private suspend fun catchUpChatSettings(): Boolean = withContext(Dispatchers.IO) {
        try {
            // Compared with what is shown, not with what was stored last: another device may undo what this one just did.
            val stored = (client ?: return@withContext false).accountData(CHAT_SETTINGS_EVENT_TYPE)
            if (_chatSettings.value == parseChatSettings(stored)) return@withContext false
            refreshChatSettings()
            true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w(TAG, "Chat settings could not be read", error)
            // A failure starts the wait over, as in RoomMarks.follow: the next reading may be the one that works.
            true
        }
    }

    /** Whether [roomId]'s messages don't notify for now: muted for a time, or snoozed whatever arrives. */
    internal suspend fun isHeldBack(roomId: String): Boolean {
        if (!chatSettingsAreFresh()) catchUpChatSettings()
        val now = System.currentTimeMillis()
        return _chatSettings.value?.get(roomId)?.let { it.mutedAt(now) || it.snooze?.holdsBackAt(now) == true } == true
    }

    private fun chatSettingsAreFresh(): Boolean = chatSettingsReadAt?.let { (sdk, at) ->
        sdk === client && android.os.SystemClock.elapsedRealtime() - at < CHAT_SETTINGS_FRESH_MS
    } == true

    /**
     * Has [isHeldBack] ready before it is asked. A new process has read no settings yet, so the first notification would
     * wait for the server after its event was fetched; this asks while the event is on its way.
     */
    internal suspend fun readAheadForNotification() {
        if (!chatSettingsAreFresh()) catchUpChatSettings()
    }

    // ---- Trash: Messages' Delete moves a conversation to Trash for 30 days (account data dev.send.trash) ----

    /** Re-reads the Trash from the server (falling back to the store's copy) into [trashed]. */
    suspend fun refreshTrash(): Map<String, TrashEntry> = withContext(Dispatchers.IO) {
        val sdk = requireClient()
        val stored = parseTrash(accountDataJson(TRASH_EVENT_TYPE))
        trashLock.withLock { if (client === sdk) _trashed.value = stored }
        stored
    }

    /**
     * Moves conversations to the Trash: still joined, so nothing is lost until "Delete forever" or 30 days pass,
     * but hidden from every list and muted (the mute that was there before is remembered for Restore).
     */
    suspend fun trashConversations(roomIds: List<String>) = withContext(Dispatchers.IO) {
        val sdk = requireClient()
        trashLock.withLock {
            val now = System.currentTimeMillis()
            val next = _trashed.value + roomIds.associateWith { id ->
                _trashed.value[id] ?: TrashEntry(trashedAtMillis = now, wasMuted = id in _mutedRoomIds.value)
            }
            sdk.setAccountData(TRASH_EVENT_TYPE, trashJson(next))
            _trashed.value = next
        }
        for (id in roomIds) {
            if (id !in _mutedRoomIds.value) runCatching { setRoomMuted(id, true) }
            MessageNotifier.cancel(appContext, id)
        }
    }

    /** Puts conversations back from the Trash (and unmutes the ones the Trash muted). */
    suspend fun restoreFromTrash(roomIds: List<String>) = withContext(Dispatchers.IO) {
        val sdk = requireClient()
        val entries = trashLock.withLock {
            val current = _trashed.value
            val next = current - roomIds.toSet()
            sdk.setAccountData(TRASH_EVENT_TYPE, trashJson(next))
            _trashed.value = next
            roomIds.mapNotNull { id -> current[id]?.let { id to it } }
        }
        for ((id, entry) in entries) {
            if (!entry.wasMuted) runCatching { setRoomMuted(id, false) }
        }
    }

    /** Deletes conversations for good: leaves and forgets them, and drops their Trash entries. */
    suspend fun deleteForever(roomIds: List<String>) = withContext(Dispatchers.IO) {
        deleteConversations(roomIds)
        val sdk = requireClient()
        trashLock.withLock {
            val next = _trashed.value - roomIds.toSet()
            if (next != _trashed.value) {
                sdk.setAccountData(TRASH_EVENT_TYPE, trashJson(next))
                _trashed.value = next
            }
        }
    }

    /** Deletes for good whatever has been in the Trash for [TRASH_RETENTION_MS] (Messages: 30 days). */
    suspend fun purgeTrash() {
        val cutoff = System.currentTimeMillis() - TRASH_RETENTION_MS
        val expired = _trashed.value.filterValues { it.trashedAtMillis <= cutoff }.keys.toList()
        if (expired.isNotEmpty()) deleteForever(expired)
    }

    private fun parseTrash(json: org.json.JSONObject?): Map<String, TrashEntry> {
        val rooms = json?.optJSONObject("rooms") ?: return emptyMap()
        return rooms.keys().asSequence().mapNotNull { id ->
            val entry = rooms.optJSONObject(id) ?: return@mapNotNull null
            val at = entry.optLong("trashed_at", 0L).takeIf { it > 0L } ?: return@mapNotNull null
            id to TrashEntry(trashedAtMillis = at, wasMuted = entry.optBoolean("was_muted", false))
        }.toMap()
    }

    private fun trashJson(entries: Map<String, TrashEntry>): String {
        val rooms = org.json.JSONObject()
        entries.forEach { (id, entry) ->
            rooms.put(id, org.json.JSONObject().put("trashed_at", entry.trashedAtMillis).put("was_muted", entry.wasMuted))
        }
        return org.json.JSONObject().put("rooms", rooms).toString()
    }

    /**
     * Re-reads the starred messages from the store (where sync keeps the account data current) and returns what
     * the store holds. A write from this device that sync hasn't brought back yet stays shown for [STARRED_ECHO_MS].
     */
    suspend fun refreshStarred(): Map<String, List<String>> = withContext(Dispatchers.IO) {
        val sdk = requireClient()
        val stored = parseStarred(sdk.accountData(STARRED_EVENT_TYPE))
        starredLock.withLock {
            val written = starredWrite
            if (written == null || written.first == stored || now() - written.second >= STARRED_ECHO_MS) {
                starredWrite = null
                if (client === sdk) _starredEvents.value = stored
            }
        }
        stored
    }

    /** Stars or unstars [eventId] in [roomId], in account data so every session of this account sees it. */
    suspend fun setStarred(roomId: String, eventId: String, starred: Boolean) = withContext(Dispatchers.IO) {
        val sdk = requireClient()
        starredLock.withLock {
            val current = _starredEvents.value
            val ids = current[roomId].orEmpty() - eventId
            val next = if (starred) current + (roomId to ids + eventId) else if (ids.isEmpty()) current - roomId else current + (roomId to ids)
            sdk.setAccountData(STARRED_EVENT_TYPE, starredJson(next))
            starredWrite = next to now()
            _starredEvents.value = next
        }
    }

    /** The starred messages of [roomId], most recently starred first, from the loaded timeline or fetched by ID. */
    suspend fun starredMessages(roomId: String): List<StarredMessage> = withContext(Dispatchers.IO) {
        refreshStarred()
        val ids = _starredEvents.value[roomId].orEmpty().asReversed()
        if (ids.isEmpty()) return@withContext emptyList()
        val ownUserId = ownUserId()
        val loaded = _messages.value.associateBy { it.id }
        val room = requireClient().getRoom(roomId) ?: error(str(R.string.conversation_is_unavailable))
        room.use {
            ids.map { id ->
                loaded[id]?.let { message ->
                    StarredMessage(id, message.senderName ?: message.sender, message.own, messagePreviewText(message), message.timestampMillis)
                } ?: try {
                    room.loadOrFetchEvent(id).use { event ->
                        val content = (event.content() as? TimelineEventContent.MessageLike)?.content
                        StarredMessage(
                            eventId = id,
                            sender = BridgedContacts.name(event.senderId(), event.senderId()).orEmpty(),
                            own = event.senderId() == ownUserId,
                            text = (content as? MessageLikeEventContent.RoomMessage)?.let { messageSummary(it.messageType) }
                                ?: (content as? MessageLikeEventContent.Poll)?.let { pollSummary(it.question) },
                            timestampMillis = event.timestamp().toLong(),
                        )
                    }
                } catch (error: Exception) {
                    android.util.Log.w(TAG, "Starred event $id unavailable", error)
                    StarredMessage(id, sender = "", own = false, text = null, timestampMillis = null)
                }
            }
        }
    }

    suspend fun isDirectRoom(room: Room): Boolean = withContext(Dispatchers.IO) {
        if (room.isDirect()) return@withContext true
        val bridge = roomMarks.current().bridge(room.id()) ?: return@withContext false
        val found = runCatching { room.roomInfo() }.getOrNull()?.let { bridgedPerson(it, bridge) }
        found != null && saysDirect(bridge, found.userId, beeperAccount)
    }
    suspend fun createEncryptedDirectRoom(matrixUserId: String): String = withContext(Dispatchers.IO) {
        val recipient = requireMatrixUserId(matrixUserId)
        val displayName = recipient.substringAfter('@').substringBefore(':')
        createEncryptedRoom(name = null, invite = listOf(recipient), direct = true, localName = displayName)
    }

    /** Creates a private, end-to-end encrypted (non-DM) room and invites every member. */
    suspend fun createEncryptedGroup(name: String, userIds: List<String>): String = withContext(Dispatchers.IO) {
        val members = userIds.map(::requireMatrixUserId).distinct()
        require(members.isNotEmpty()) { str(R.string.add_at_least_one_person_to_the) }
        val groupName = name.trim().ifBlank { null }
        val localName = groupName ?: members.joinToString(", ") { it.substringAfter('@').substringBefore(':') }
        createEncryptedRoom(name = groupName, invite = members, direct = false, localName = localName)
    }

    private fun requireMatrixUserId(value: String): String {
        val userId = value.trim()
        require(isMatrixUserId(userId)) { str(R.string.enter_a_matrix_user_id_such_as) }
        return userId
    }

    /**
     * DMs use `trusted_private_chat`, so both people have the creator's power level: either can ring the other
     * (a MatrixRTC ring mentions the room, which push rules only honour from senders allowed to notify the room)
     * and publish call memberships. Groups keep `private_chat` but let every member publish a call membership.
     */
    private suspend fun createEncryptedRoom(name: String?, invite: List<String>, direct: Boolean, localName: String): String {
        val roomId = requireClient().createRoom(
            CreateRoomParameters(
                name = name,
                topic = null,
                isEncrypted = true,
                isDirect = direct,
                visibility = RoomVisibility.Private,
                preset = if (direct) RoomPreset.TRUSTED_PRIVATE_CHAT else RoomPreset.PRIVATE_CHAT,
                invite = invite,
                avatar = null,
                powerLevelContentOverride = if (direct) null else GROUP_POWER_LEVELS,
                joinRuleOverride = null,
                historyVisibilityOverride = null,
                canonicalAlias = null,
                isSpace = false,
            ),
        )
        val createdRoom = MatrixRoom(roomId, localName, encrypted = true, direct = direct)
        synchronized(locallyCreatedRooms) {
            if (_joinedRooms.value.none { it.id == roomId }) locallyCreatedRooms[roomId] = createdRoom
            _joinedRooms.value = mergeLocallyCreatedRooms(_joinedRooms.value)
        }
        return roomId
    }

    /**
     * Goes along to the room that took the place of [oldRoomId], which was closed: joins it if this account isn't there
     * yet, with what was set for the old one, and returns its ID. Only when asked to: whoever may close a room chooses
     * where it points. Where the old one was encrypted and the new one isn't, that is an error, and the draft stays.
     */
    suspend fun followMove(oldRoomId: String): String = withContext(Dispatchers.IO) {
        val sdk = requireClient()
        val old = sdk.getRoom(oldRoomId) ?: error(str(R.string.conversation_is_unavailable))
        val (newRoomId, private) = old.use { (it.successorRoom()?.roomId ?: error(str(R.string.this_conversation_doesnt_say_where_it_went))) to it.isEncrypted() }
        fun joined() = sdk.getRoom(newRoomId)?.use { it.membership() == Membership.JOINED } == true
        if (!joined()) {
            val lock = AppLock.get(appContext)
            val newKey = accountKey(accountId, newRoomId)
            val locks = accountKey(accountId, oldRoomId) in lock.rules.value.lockedRooms && newKey !in lock.rules.value.lockedRooms
            // Before anything of it can show.
            if (locks) lock.setConversationLocked(newKey, true)
            try {
                if (_messageRequests.value.any { it.roomId == newRoomId }) acceptRequest(newRoomId)
                else sdk.joinRoomByIdOrAlias(newRoomId, serversToAsk(oldRoomId, newRoomId)).close()
            } catch (failure: Throwable) {
                if (locks) lock.setConversationLocked(newKey, false)
                if (failure is Exception && "M_FORBIDDEN" in failure.toString()) error(str(R.string.you_need_an_invitation_to_the_new))
                throw failure
            }
            carryOver(oldRoomId, newRoomId)
        }
        val stillPrivate = !private || (sdk.getRoom(newRoomId) ?: error(str(R.string.the_new_conversation_isnt_here_yet_try))).use { it.isEncrypted() }
        check(stillPrivate) { str(R.string.the_new_conversation_isnt_encrypted_so_it) }
        loadDrafts()
        val draft = drafts.value[oldRoomId].orEmpty()
        if (draft.isNotBlank() && drafts.value[newRoomId].isNullOrBlank()) {
            setDraft(newRoomId, draft)
            setDraft(oldRoomId, "")
        }
        newRoomId
    }

    private suspend fun serversToAsk(oldRoomId: String, newRoomId: String): List<String> {
        val people = try {
            requireClient().getRoom(oldRoomId)?.use { room -> room.membersNoSync().use { it.nextChunk(500u) } }.orEmpty().map { it.userId }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w(TAG, "Members of $oldRoomId unavailable", error)
            emptyList()
        }
        return serversOf(listOf(newRoomId, oldRoomId), people)
    }

    /** Pin, labels, mute, colours and wallpaper of [from] for [to] as well. What fails is left out: the conversation is there. */
    private suspend fun carryOver(from: String, to: String) {
        suspend fun carry(what: String, action: suspend () -> Unit) {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.w(TAG, "The $what of $from didn't come along", error)
            }
        }
        carry("mute") { if (isRoomMuted(from)) setRoomMuted(to, true) }
        carry("labels") { roomMarks.current().labels[from]?.takeIf { it.isNotEmpty() }?.let { roomMarks.setLabels(listOf(to), it, emptySet()) } }
        // The list's own entries too: the pin of a conversation done on Beeper doesn't show in what is published.
        val entries = synchronized(roomEntries) { roomEntries.toList() }
        carry("pin") { if ((_joinedRooms.value + entries).any { it.id == from && it.pinned }) setPinned(listOf(to), true) }
        carry("look") {
            val chat = _chatSettings.value?.get(from)?.copy(snooze = null)
            if (chat != null && chat != ChatSettings()) updateChatSettings(listOf(to)) { _, kept -> chat.copy(snooze = kept.snooze) }
        }
    }

    suspend fun openRoom(roomId: String): Room = withContext(Dispatchers.IO) {
        val room = requireClient().getRoom(roomId) ?: error(str(R.string.conversation_is_unavailable))
        room
    }

    /** The room's live timeline, without the replies in threads; it tracks everyone's read receipts (so own messages can show "Read"). */
    suspend fun timeline(room: Room): Timeline = withContext(Dispatchers.IO) {
        room.timelineWithConfiguration(timelineConfiguration(TimelineFocus.Live(hideThreadedEvents = true))).also { timelineRooms[it] = room.id() }
    }

    /** The timeline of the thread under [rootId]: what is sent through it goes into the thread. */
    internal suspend fun threadTimeline(room: Room, rootId: String): Timeline {
        return room.timelineWithConfiguration(timelineConfiguration(TimelineFocus.Thread(rootId))).also { timelineRooms[it] = room.id() }
    }

    /** The threads of [room]; the caller closes them. */
    internal suspend fun openRoomThreads(room: Room): RoomThreads = withContext(Dispatchers.IO) { RoomThreads(room) { describe(it, own = false) } }

    /** The thread [eventId] is a reply in; null for a message of the conversation itself, or one that can't be loaded. */
    internal suspend fun threadRootOf(room: Room, eventId: String): String? = withContext(Dispatchers.IO) {
        try {
            room.loadOrFetchEvent(eventId).use { it.threadRootEventId() }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w(TAG, "Event $eventId unavailable", error)
            null
        }
    }

    /** When this account last read the thread under [rootId], on any device; 0 when it never did. */
    internal suspend fun threadReadAt(room: Room, rootId: String): Long = threadReadAt(room, listOf(rootId))[rootId] ?: 0L

    /**
     * As [threadReadAt] for every thread in [rootIds] at once: the receipts without a thread cover them all, so they
     * are asked once here instead of once per thread, and the whole list is one trip to the store.
     */
    internal suspend fun threadReadAt(room: Room, rootIds: Collection<String>): Map<String, Long> = withContext(Dispatchers.IO) {
        val ownUserId = ownUserId() ?: return@withContext rootIds.associateWith { 0L }
        suspend fun receipt(type: ReceiptType, thread: ReceiptThread): Long =
            runCatching { room.loadUserReceipt(type, thread, ownUserId)?.receipt?.timestamp?.toLong() }.getOrNull() ?: 0L
        val types = listOf(ReceiptType.READ, ReceiptType.READ_PRIVATE)
        // One without a thread, from an app that doesn't know threads, covers them all.
        val unthreaded = types.maxOf { receipt(it, ReceiptThread.Unthreaded) }
        val readHere = threadReads.read.value
        rootIds.associateWith { rootId ->
            maxOf(unthreaded, types.maxOf { receipt(it, ReceiptThread.Thread(rootId)) }, readHere[rootId] ?: 0L)
        }
    }

    private suspend fun hasUnreadThread(room: Room, roomId: String, latest: LatestEventValue): Boolean {
        val root = (latest as? LatestEventValue.Remote)?.let { (it.content as? TimelineItemContent.MsgLike)?.content?.threadRoot }
        if (root != null && (latest.isOwn || latest.timestamp.toLong() > threadReadAt(room, root))) threadReads.note(roomId, root, latest.timestamp.toLong(), latest.isOwn)
        return threadReads.anyUnread(roomId) { threadReadAt(room, it) }
    }

    /** Somebody's unread reply in a thread, which a newer message may already hide from the conversation list. */
    internal fun noteThreadReply(roomId: String, rootId: String, timestampMillis: Long) {
        threadReads.note(roomId, rootId, timestampMillis, own = false)
        refreshRoom(roomId)
    }

    /** Tells the homeserver that the open thread was read, up to [upToMillis]; the rest of the conversation stays as it is. */
    internal suspend fun markThreadRead(timeline: Timeline, roomId: String, rootId: String, upToMillis: Long) = withContext(Dispatchers.IO) {
        timeline.markAsRead(readReceipt())
        threadRead(roomId, rootId, upToMillis)
    }

    /** As above for a thread that isn't open. */
    internal suspend fun markThreadRead(room: Room, thread: ConversationThread) = withContext(Dispatchers.IO) {
        val latest = thread.thread.latest ?: return@withContext
        room.sendSingleReceipt(readReceipt(), ReceiptThread.Thread(thread.rootId), latest.eventId ?: return@withContext)
        threadRead(room.id(), thread.rootId, latest.timestampMillis)
    }

    private fun threadRead(roomId: String, rootId: String, upToMillis: Long) {
        threadReads.markRead(roomId, rootId, upToMillis)
        MessageNotifier.cancelInAllAccounts(appContext, roomId, rootId)
        refreshRoom(roomId)
    }

    /** Opens a timeline beside the one [messages] follows, such as the pinned messages; the caller closes it. */
    internal suspend fun openSideTimeline(room: Room, focus: TimelineFocus): SideTimeline = withContext(Dispatchers.IO) {
        val timeline = room.timelineWithConfiguration(timelineConfiguration(focus)).also { timelineRooms[it] = room.id() }
        SideTimeline(
            timeline,
            // The snapshot's own user ID, read once for the update: asking the SDK for it per item is an
            // FFI call per row of a thread, which is what converting only what changed is meant to save.
            convert = { item, context -> item.asEvent()?.let { toMessage(item, it, context.ownUserId, timeline) } },
            // As in [publishMessagesLocked]: a change in any of these is a change in every row.
            context = {
                SideTimelineContext(
                    ownUserId(),
                    trustedBot(timeline),
                    BridgedContacts.byAddress.value,
                    AppText.context.resources.configuration.locales.toLanguageTags(),
                )
            },
        ).also { it.follow() }
    }

    /** Whether [timeline] is the one [messages] follows (one window re-claims its conversation on resume). */
    fun isObserving(timeline: Timeline): Boolean = observedTimeline === timeline

    suspend fun observeTimeline(timeline: Timeline) = withContext(Dispatchers.IO) {
        timelineHandle?.close()
        // Under the mirror's monitor, which conversion holds while it reads the call rows: a late diff from
        // the timeline being left must not convert into the map while it is cleared.
        synchronized(timelineMirror) {
            timelineMirror.clear()
            replyDetailsRequested.clear()
        }
        observedTimeline = timeline
        roomMarks.current()
        observedBot = trustedBot(timeline)
        // What the first diff converts with, so it isn't converted twice; a change after this is caught when
        // the messages are put out ([publishMessagesLocked]).
        synchronized(timelineMirror) {
            convertedOwnUserId = ownUserId()
            convertedBot = observedBot
            convertedContacts = BridgedContacts.byAddress.value
            convertedLocales = AppText.context.resources.configuration.locales.toLanguageTags()
            conversionContextKnown = true
        }
        _messages.value = emptyList()
        timelineHandle = timeline.addListener(object : org.matrix.rustcomponents.sdk.TimelineListener {
            override fun onUpdate(diffs: List<org.matrix.rustcomponents.sdk.TimelineDiff>) {
                // Locked against [resend], which looks for its message from another thread. Not after the lock:
                // [rebuildMessages] could put an older list in its place.
                synchronized(timelineMirror) {
                    timelineMirror.apply(diffs)
                    publishMessagesLocked()
                }
            }
        })
    }

    /** Which room each open timeline is of; the SDK doesn't say. */
    private val timelineRooms = java.util.Collections.synchronizedMap(java.util.WeakHashMap<Timeline, String>())
    /** The bot whose messages were believed in the list as it is now. */
    @Volatile private var observedBot: String? = null

    /** Without a lock: the marks can change on one thread while messages come in on another. */
    private fun trustedBot(timeline: Timeline?): String? = timeline?.let(timelineRooms::get)?.let { roomMarks.marks.value.bridge(it)?.trustedBot }

    /** Which bridge a room belongs to can come in after its messages. */
    private fun rebuildMessages(always: Boolean = false) {
        if (trustedBot(observedTimeline) == observedBot && !always) return
        synchronized(timelineMirror) { publishMessagesLocked(forceFull = always) }
    }

    /**
     * Puts the mirrored messages out, converting the whole list again first where something every message
     * depends on has changed since they were converted: this account, the room's trusted bridge bot, the phone's
     * contacts behind bridged people, or the language their texts are in. The caller holds the [timelineMirror]
     * monitor, so an older list can't be put out over a newer one.
     */
    private fun publishMessagesLocked(forceFull: Boolean = false) {
        val ownUserId = ownUserId()
        val bot = trustedBot(observedTimeline)
        val contacts = BridgedContacts.byAddress.value
        val locales = AppText.context.resources.configuration.locales.toLanguageTags()
        if (forceFull || !conversionContextKnown || ownUserId != convertedOwnUserId || bot != convertedBot ||
            contacts !== convertedContacts || locales != convertedLocales
        ) {
            convertedOwnUserId = ownUserId
            convertedBot = bot
            convertedContacts = contacts
            convertedLocales = locales
            conversionContextKnown = true
            timelineMirror.reconvertAll()
        } else {
            timelineMirror.convertPending()
        }
        observedBot = bot
        val messages = ArrayList<MatrixMessage>(timelineMirror.slots.size)
        for (slot in timelineMirror.slots) slot.message?.let(messages::add)
        _messages.value = messages
    }

    /**
     * The parts of an event only its JSON holds, by event ID and bounded ([LatestJsonCache]): reopening
     * a conversation or a timeline reset brings new item objects for the same events, and these are
     * reused instead of every event's JSON being read and parsed again.
     */
    private val latestJson = LatestJsonCache()

    private fun extrasOf(event: org.matrix.rustcomponents.sdk.EventTimelineItem, fingerprint: EditFingerprint): MessageExtras =
        try {
            latestJson.extras((event.eventOrTransactionId as? EventOrTransactionId.EventId)?.eventId, fingerprint) {
                event.lazyProvider.latestJson()
            }
        } catch (error: Exception) {
            // Not kept: the next conversion tries again, rather than a transient failure standing.
            android.util.Log.w(TAG, "A message's extras are unreadable", error)
            MessageExtras.NONE
        }

    /**
     * Follows who else is typing in [room] (`subscribeToTypingNotifications`) into [typingUsers] until another
     * conversation is observed or the session closes.
     */
    suspend fun observeTyping(room: Room) = withContext(Dispatchers.IO) {
        typingHandle?.close()
        _typingUsers.value = emptyList()
        val ownUserId = ownUserId()
        var handle: TaskHandle? = null
        // Names the SDK gave for this room's typists, asked once each: every typing change otherwise re-asks
        // `memberDisplayName` (an FFI call into the store) for everyone already typing. A contact's name is
        // still checked first each time, as the phone's contacts may only be read after somebody starts typing.
        val sdkNames = HashMap<String, String>()
        var lastOthers: List<String>? = null
        var lastContacts: Map<String, AddressContact>? = null
        handle = room.subscribeToTypingNotifications(object : org.matrix.rustcomponents.sdk.TypingNotificationsListener {
            override fun call(typingUserIds: List<String>) {
                val others = typingUserIds.filter { it != ownUserId }
                val contacts = BridgedContacts.byAddress.value
                synchronized(sdkNames) {
                    if (others == lastOthers && contacts === lastContacts) return
                    lastOthers = others
                    lastContacts = contacts
                }
                repositoryScope.launch {
                    val names = others.map { userId ->
                        try {
                            BridgedContacts.name(userId, null)
                                ?: synchronized(sdkNames) { sdkNames[userId] }
                                ?: room.memberDisplayName(userId)?.takeIf { it.isNotBlank() }
                                    ?.also { synchronized(sdkNames) { sdkNames[userId] = it } }
                                ?: userId
                        } catch (error: Exception) {
                            userId
                        }
                    }
                    if (typingHandle === handle) _typingUsers.value = names
                }
            }
        })
        typingHandle = handle
    }

    /**
     * Tells the room this account is (or stopped) typing, in order on the repository scope so the UI never waits on
     * the network for it. Asked on every keystroke, so repeats are dropped here ([TypingNotices]) rather than
     * handed to the SDK each time; failures are only logged (a missed notice lapses on its own).
     */
    fun setTyping(room: Room, typing: Boolean) {
        if (typing && !SendSettings.get(appContext).typingIndicators.value) return
        if (!typingNotices.shouldSend(room, typing)) return
        repositoryScope.launch {
            try {
                room.typingNotice(typing)
            } catch (error: Exception) {
                android.util.Log.w(TAG, "Typing notice could not be sent", error)
            }
        }
    }

    /** One timeline item as shown: its message, or nothing where the item shows no row. */
    private class ConvertedItem(
        var message: MatrixMessage?,
        /** When a call notification rang; its row is worked out from its neighbours by [refreshCallRows]. */
        val ringMillis: Long? = null,
        val ringItem: org.matrix.rustcomponents.sdk.TimelineItem? = null,
        val ringEvent: org.matrix.rustcomponents.sdk.EventTimelineItem? = null,
        /** A call-membership change, which shows no row but settles the call rows around it. */
        val callChange: CallMemberChange? = null,
    ) {
        /** Coming or going, this can change a call row that itself didn't change. */
        val callRelevant: Boolean get() = ringMillis != null || callChange != null
    }

    /**
     * What one timeline item shows as. A call row is left to [refreshCallRows], which sees its neighbours; the
     * rest stands on the item itself and what [publishMessagesLocked] watches for changes.
     */
    private fun convertTimelineItem(item: org.matrix.rustcomponents.sdk.TimelineItem): ConvertedItem {
        val event = item.asEvent() ?: return ConvertedItem(null)
        return when (val content = event.content) {
            is TimelineItemContent.State -> ConvertedItem(
                null,
                callChange = if ((content.content as? OtherState.Custom)?.eventType in CALL_MEMBER_EVENT_TYPES) {
                    callMemberChangeOf(event)
                } else {
                    null
                },
            )
            is TimelineItemContent.RtcNotification -> ConvertedItem(
                null,
                ringMillis = event.timestamp.toLong(),
                ringItem = item,
                ringEvent = event,
            )
            else -> ConvertedItem(
                toMessage(item, event, convertedOwnUserId)
                    ?.copy(thread = threadUnder(event, convertedOwnUserId) { describe(it, own = false) }),
            )
        }
    }

    /**
     * Puts every call row right again. A row's outcome comes from the room's call memberships
     * (`org.matrix.msc3401.call.member` state in the timeline) between its notification and the next one, and the
     * memberships before it, so a membership or a ring coming or going anywhere can change rows that themselves
     * didn't change. Call rows are few, and the rest of the conversation is not converted again for them.
     */
    private fun refreshCallRows(slots: MutableList<ConvertedItem>) {
        val changes = slots.mapNotNull { it.callChange }
        var nextRingMillis: Long? = null
        for (index in slots.indices.reversed()) {
            val slot = slots[index]
            val ringMillis = slot.ringMillis ?: continue
            slot.message = callMessage(slot.ringItem!!, slot.ringEvent!!, nextRingMillis, convertedOwnUserId, changes)
            nextRingMillis = ringMillis
        }
    }

    /** A call-membership change, its JSON read once per event and kept with the rest ([latestJson]). */
    private fun callMemberChangeOf(event: org.matrix.rustcomponents.sdk.EventTimelineItem): CallMemberChange? {
        val eventId = (event.eventOrTransactionId as? EventOrTransactionId.EventId)?.eventId ?: return null
        return try {
            latestJson.callChange(eventId) { event.lazyProvider.latestJson() }
        } catch (error: Exception) {
            android.util.Log.w(TAG, "Call membership $eventId unreadable", error)
            null
        }
    }

    private fun callMessage(
        item: org.matrix.rustcomponents.sdk.TimelineItem,
        event: org.matrix.rustcomponents.sdk.EventTimelineItem,
        nextRingMillis: Long?,
        ownUserId: String?,
        changes: List<CallMemberChange>,
    ): MatrixMessage? {
        val content = event.content as? TimelineItemContent.RtcNotification ?: return null
        val id = (event.eventOrTransactionId as? EventOrTransactionId.EventId)?.eventId ?: return null
        val timestamp = event.timestamp.toLong()
        val (answered, duration) = callOutcome(timestamp, nextRingMillis, event.sender, ownUserId, changes)
        return MatrixMessage(
            id = id,
            sender = event.sender,
            text = "",
            own = event.isOwn,
            timestampMillis = timestamp,
            reactions = emptyList(),
            call = CallEvent(
                video = content.callIntent == CALL_INTENT_VIDEO,
                outgoing = event.isOwn,
                ongoing = content.activeMembers.isNotEmpty(),
                joined = content.isJoined,
                declined = content.declinedBy.isNotEmpty(),
                answered = answered,
                durationMillis = duration,
            ),
            key = item.uniqueId().id,
        )
    }

    private fun toMessage(item: org.matrix.rustcomponents.sdk.TimelineItem, event: org.matrix.rustcomponents.sdk.EventTimelineItem, ownUserId: String?, from: Timeline? = observedTimeline): MatrixMessage? {
        if (event.content is TimelineItemContent.FailedToParseMessageLike) {
            // One JSON read for the media and the extras together; neither is kept, as such an event
            // shows nothing an edit would change to fingerprint it by ([LatestJsonCache]).
            val bridge = fromBridge(event.sender, trustedBot(from))
            val json = try {
                event.lazyProvider.latestJson()
            } catch (error: Exception) {
                android.util.Log.w(TAG, "A message the SDK can't read is unreadable here too", error)
                null
            }
            val media = json?.let(::parseBeeperMedia)
            if (media != null) {
                val formatted = formattedMessage(media.caption, media.captionHtml, event.isOwn)
                val shown = messageFrame(item, event, ownUserId).copy(
                    text = formatted?.text ?: media.caption, spans = formatted?.spans.orEmpty(), links = formatted?.links.orEmpty(), typed = media.caption.takeIf { formatted != null },
                    attachment = media.attachment, edited = media.edited,
                )
                val extras = if (extrasWorthReading(event.isOwn, bridge, shown.text, shown.links)) {
                    parseMessageExtras(checkNotNull(json)).believed(event.isOwn || bridge)
                } else {
                    MessageExtras.NONE
                }
                return withExtras(shown, extras)
            }
        }
        unshownLine(event.content)?.let { line -> return messageFrame(item, event, ownUserId).copy(unshown = line) }
        val content = event.content as? TimelineItemContent.MsgLike ?: return null
        val kind = content.content.kind
        if (kind is MsgLikeKind.Poll) return messageFrame(item, event, ownUserId).copy(text = kind.question, poll = kind.toPoll(), edited = kind.hasBeenEdited)
        if (kind !is MsgLikeKind.Message && kind !is MsgLikeKind.UnableToDecrypt && kind !is MsgLikeKind.Redacted && kind !is MsgLikeKind.Sticker && kind !is MsgLikeKind.LiveLocation) return null
        val key = item.uniqueId().id
        val id = when (val identifier = event.eventOrTransactionId) {
            is EventOrTransactionId.EventId -> identifier.eventId
            is EventOrTransactionId.TransactionId -> identifier.transactionId
            else -> return null
        }
        val status = when (event.localSendState) {
            is EventSendState.NotSentYet -> DeliveryStatus.Sending
            is EventSendState.SendingFailed -> DeliveryStatus.Failed
            else -> DeliveryStatus.Sent
        }
        val senderName = BridgedContacts.name(event.sender, (event.senderProfile as? ProfileDetails.Ready)?.displayName?.takeIf { it.isNotBlank() })
        val senderAvatarUrl = BridgedContacts.picture(event.sender, (event.senderProfile as? ProfileDetails.Ready)?.avatarUrl)
        val readBy = readByOf(event.readReceipts, ownUserId, event.sender) { it.timestamp?.toLong() }
        if (kind is MsgLikeKind.Redacted) {
            return MatrixMessage(
                id = id,
                sender = event.sender,
                text = "",
                own = event.isOwn,
                timestampMillis = event.timestamp.toLong(),
                reactions = emptyList(),
                status = status,
                senderName = senderName,
                senderAvatarUrl = senderAvatarUrl,
                deleted = true,
                readBy = readBy,
                key = key,
            )
        }
        val (reactions, reactionSenders) = reactionsOf(event)
        if (kind is MsgLikeKind.UnableToDecrypt) {
            // Kept in the timeline as a placeholder; the SDK swaps in the decrypted event once the key arrives.
            return MatrixMessage(
                id = id,
                sender = event.sender,
                text = "",
                own = event.isOwn,
                timestampMillis = event.timestamp.toLong(),
                reactions = reactions,
                reactionSenders = reactionSenders,
                status = status,
                decryptionFailure = decryptionFailureOf(kind.msg),
                senderName = senderName,
                senderAvatarUrl = senderAvatarUrl,
                readBy = readBy,
                key = key,
            )
        }
        if (kind is MsgLikeKind.Sticker) {
            // Stickers (m.sticker) show as an image without a bubble; the body is their description.
            return MatrixMessage(
                id = id,
                sender = event.sender,
                text = "",
                own = event.isOwn,
                timestampMillis = event.timestamp.toLong(),
                reactions = reactions,
                reactionSenders = reactionSenders,
                attachment = MatrixAttachment(
                    kind = AttachmentKind.Sticker,
                    filename = kind.body.ifBlank { str(R.string.sticker) },
                    mimetype = kind.info.mimetype,
                    sizeBytes = kind.info.size?.toLong(),
                    durationMillis = null,
                    width = kind.info.width?.toInt(),
                    height = kind.info.height?.toInt(),
                    sourceJson = kind.source.toJson(),
                    thumbnailSourceJson = kind.info.thumbnailSource?.toJson(),
                ),
                status = status,
                senderName = senderName,
                senderAvatarUrl = senderAvatarUrl,
                replyTo = content.content.inReplyTo?.let { replyQuoteOf(it, (event.eventOrTransactionId as? EventOrTransactionId.EventId)?.eventId, ownUserId, from) },
                editable = false,
                readBy = readBy,
                key = key,
            )
        }
        if (kind is MsgLikeKind.LiveLocation) {
            val live = kind.content
            return MatrixMessage(
                id = id,
                sender = event.sender,
                text = str(R.string.live_location),
                own = event.isOwn,
                timestampMillis = event.timestamp.toLong(),
                reactions = reactions,
                reactionSenders = reactionSenders,
                location = live.locations.maxByOrNull { it.ts }?.let { parseGeoUri(it.geoUri) },
                live = LiveLocationMessage(endsMillis = (live.ts + live.timeoutMs).toLong(), stopped = !live.isLive),
                status = status,
                senderName = senderName,
                senderAvatarUrl = senderAvatarUrl,
                readBy = readBy,
                key = key,
            )
        }
        val message = (kind as MsgLikeKind.Message).content
        val attachment = attachmentOf(message.msgType)
        val location = (message.msgType as? MessageType.Location)?.content?.let { parseGeoUri(it.geoUri) }
        val text = when (val type = message.msgType) {
            is MessageType.Image -> type.content.caption.orEmpty()
            is MessageType.Video -> type.content.caption.orEmpty()
            is MessageType.Audio -> type.content.caption.orEmpty()
            is MessageType.File -> type.content.caption.orEmpty()
            else -> message.body
        }
        val html = when (val type = message.msgType) {
            is MessageType.Text -> type.content.formatted?.body
            is MessageType.Image -> type.content.formattedCaption?.body
            is MessageType.Video -> type.content.formattedCaption?.body
            else -> null
        }
        val formatted = message.msgType.written()?.let { (_, html) -> formattedMessage(text, html, event.isOwn) }
        val bridge = fromBridge(event.sender, trustedBot(from))
        val extras = if (extrasWorthReading(event.isOwn, bridge, formatted?.text ?: text, formatted?.links.orEmpty())) {
            extrasOf(event, EditFingerprint(message.isEdited, message.body, html, attachment?.sourceJson))
                .let { if (it == MessageExtras.NONE) it else it.believed(event.isOwn || bridge) }
        } else {
            MessageExtras.NONE
        }
        val shown = MatrixMessage(
            id = id,
            sender = event.sender,
            text = formatted?.text ?: text,
            spans = formatted?.spans.orEmpty(),
            links = formatted?.links.orEmpty(),
            typed = text.takeIf { formatted != null },
            own = event.isOwn,
            timestampMillis = event.timestamp.toLong(),
            reactions = reactions,
            reactionSenders = reactionSenders,
            attachment = attachment,
            mentions = mentionedNames(html),
            mentionsMe = ownUserId != null && mentionsPerson(html, message.body, ownUserId),
            location = location,
            unshown = unshownAlbumLine(message.msgType),
            status = status,
            senderName = senderName,
            senderAvatarUrl = senderAvatarUrl,
            replyTo = content.content.inReplyTo?.let { replyQuoteOf(it, (event.eventOrTransactionId as? EventOrTransactionId.EventId)?.eventId, ownUserId, from) },
            edited = message.isEdited,
            editable = event.isEditable,
            readBy = readBy,
            key = key,
        )
        return withExtras(shown, extras)
    }

    /** The quoted message of a reply; asks the SDK to fetch it (once) when it isn't in the local timeline yet. */
    private fun replyQuoteOf(details: org.matrix.rustcomponents.sdk.InReplyToDetails, replyEventId: String?, ownUserId: String?, timeline: Timeline?): ReplyQuote {
        val quotedId = details.eventId()
        return when (val quoted = details.event()) {
            is EmbeddedEventDetails.Ready -> ReplyQuote(
                eventId = quotedId,
                sender = BridgedContacts.name(quoted.sender, (quoted.senderProfile as? ProfileDetails.Ready)?.displayName?.takeIf { it.isNotBlank() }) ?: quoted.sender,
                own = quoted.sender == ownUserId,
                // Three lines of quote; a quoted photo's caption or file name is not a preview
                // [describe] capped, so the cap is kept here too.
                text = describe(quoted.content, own = false)?.take(PREVIEW_TEXT_CHARS),
            )
            is EmbeddedEventDetails.Unavailable -> {
                if (replyEventId != null && timeline != null && replyDetailsRequested.add(replyEventId)) {
                    repositoryScope.launch {
                        try {
                            timeline.fetchDetailsForEvent(replyEventId)
                        } catch (error: Exception) {
                            android.util.Log.w(TAG, "Reply details for $replyEventId unavailable", error)
                        }
                    }
                }
                ReplyQuote(quotedId, sender = null, own = false, text = null)
            }
            else -> ReplyQuote(quotedId, sender = null, own = false, text = null)
        }
    }

    private fun decryptionFailureOf(message: EncryptedMessage): DecryptionFailure =
        when ((message as? EncryptedMessage.MegolmV1AesSha2)?.cause) {
            UtdCause.SENT_BEFORE_WE_JOINED -> DecryptionFailure.SentBeforeJoined
            UtdCause.VERIFICATION_VIOLATION -> DecryptionFailure.SenderIdentityChanged
            UtdCause.UNSIGNED_DEVICE, UtdCause.UNKNOWN_DEVICE -> DecryptionFailure.InsecureSenderDevice
            UtdCause.HISTORICAL_MESSAGE_AND_BACKUP_IS_DISABLED -> DecryptionFailure.BackupDisabled
            UtdCause.HISTORICAL_MESSAGE_AND_DEVICE_IS_UNVERIFIED -> DecryptionFailure.UnverifiedDevice
            UtdCause.WITHHELD_FOR_UNVERIFIED_OR_INSECURE_DEVICE -> DecryptionFailure.WithheldForUnverified
            UtdCause.WITHHELD_BY_SENDER -> DecryptionFailure.WithheldBySender
            UtdCause.UNKNOWN, UtdCause.MALFORMED, null -> DecryptionFailure.MissingKey
        }

    internal fun attachmentOf(type: MessageType): MatrixAttachment? = when (type) {
        is MessageType.Image -> type.content.let { image ->
            MatrixAttachment(
                kind = AttachmentKind.Image,
                filename = image.filename,
                mimetype = image.info?.mimetype,
                sizeBytes = image.info?.size?.toLong(),
                durationMillis = null,
                width = image.info?.width?.toInt(),
                height = image.info?.height?.toInt(),
                sourceJson = image.source.toJson(),
                thumbnailSourceJson = image.info?.thumbnailSource?.toJson(),
            )
        }
        is MessageType.Video -> type.content.let { video ->
            MatrixAttachment(
                kind = AttachmentKind.Video,
                filename = video.filename,
                mimetype = video.info?.mimetype,
                sizeBytes = video.info?.size?.toLong(),
                durationMillis = video.info?.duration?.toMillis(),
                width = video.info?.width?.toInt(),
                height = video.info?.height?.toInt(),
                sourceJson = video.source.toJson(),
                thumbnailSourceJson = video.info?.thumbnailSource?.toJson(),
            )
        }
        is MessageType.Audio -> type.content.let { audio ->
            MatrixAttachment(
                kind = if (audio.voice != null) AttachmentKind.Voice else AttachmentKind.Audio,
                filename = audio.filename,
                mimetype = audio.info?.mimetype,
                sizeBytes = audio.info?.size?.toLong(),
                durationMillis = (audio.info?.duration ?: audio.audio?.duration)?.toMillis(),
                width = null,
                height = null,
                sourceJson = audio.source.toJson(),
                thumbnailSourceJson = null,
                // MSC3246 waveform samples are 0..1024.
                waveform = audio.audio?.waveform.orEmpty().map { (it.toInt() / 1024f).coerceIn(0f, 1f) },
            )
        }
        is MessageType.File -> type.content.let { file ->
            MatrixAttachment(
                kind = AttachmentKind.File,
                filename = file.filename,
                mimetype = file.info?.mimetype,
                sizeBytes = file.info?.size?.toLong(),
                durationMillis = null,
                width = null,
                height = null,
                sourceJson = file.source.toJson(),
                thumbnailSourceJson = file.info?.thumbnailSource?.toJson(),
            )
        }
        else -> null
    }

    /** Sends [text]; with [replyToEventId] it goes out as a reply (`m.in_reply_to`) to that event. Everyone in [mentions] is notified by name. */
    suspend fun sendText(
        timeline: Timeline,
        room: Room,
        text: String,
        replyToEventId: String? = null,
        mentions: List<RoomPerson> = emptyList(),
    ) = withContext(Dispatchers.IO) {
        require(text.isNotBlank())
        requireShortEnough(room.id(), text)
        val formatted = if (mentions.isEmpty()) null else FormattedBody(MessageFormat.Html, mentionHtml(text, mentions))
        val plain = timeline.createMessageContent(MessageType.Text(TextMessageContent(text, formatted)))
            ?: error(str(R.string.the_matrix_sdk_could_not_create_a))
        val content = if (mentions.isEmpty()) plain else plain.withMentions(Mentions(mentions.map { it.userId }, false))
        if (replyToEventId != null) timeline.sendReply(content, replyToEventId) else timeline.send(content)
    }

    private fun requireShortEnough(roomId: String, text: String) {
        val max = roomMarks.current().features(roomId)?.maxTextLength ?: return
        check(text.codePointCount(0, text.length) <= max) { str(R.string.message_too_long_here, max) }
    }

    private fun requireCarried(features: RoomFeatures, kind: String, mimeType: String, size: Long) {
        when (val check = features.checkFile(kind, mimeType, size)) {
            FileCheck.Ok -> Unit
            FileCheck.Unsupported -> error(str(R.string.file_type_not_supported_here))
            is FileCheck.TooLarge -> error(str(R.string.file_too_large_here, android.text.format.Formatter.formatShortFileSize(appContext, check.maxSize)))
        }
    }

    /** Replaces the text of own message [messageId] (`m.replace`); local echoes are edited in the send queue. */
    suspend fun editText(timeline: Timeline, room: Room, messageId: String, text: String) = withContext(Dispatchers.IO) {
        require(text.isNotBlank())
        requireShortEnough(room.id(), text)
        val content = timeline.createMessageContent(MessageType.Text(TextMessageContent(text, null)))
            ?: error(str(R.string.the_matrix_sdk_could_not_create_a))
        timeline.edit(eventOrTransactionId(messageId), EditedContent.RoomMessage(content))
    }

    /** Deletes [messageId] for everyone (redaction); an unsent local echo is just dropped from the send queue. */
    suspend fun redact(timeline: Timeline, room: Room, messageId: String) = withContext(Dispatchers.IO) {
        val id = eventOrTransactionId(messageId)
        // The timeline only deletes what it holds, and it lets go of older messages after a gap in the sync.
        val loaded = id !is EventOrTransactionId.EventId || try {
            timeline.getEventTimelineItemByEventId(id.eventId).destroy()
            true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        if (loaded) timeline.redactEvent(id, null) else room.redact(messageId, null)
    }

    /**
     * Sends a copy of [eventId]'s content (text, or media re-using the original encrypted upload) to the encrypted
     * room [targetRoomId], without the reply relation.
     */
    suspend fun forward(source: Timeline, eventId: String, targetRoomId: String) = withContext(Dispatchers.IO) {
        val item = source.getEventTimelineItemByEventId(eventId)
        val target = openRoom(targetRoomId)
        when (val kind = (item.content as? TimelineItemContent.MsgLike)?.content?.kind) {
            is MsgLikeKind.Message -> target.timeline().send(contentWithoutRelationFromMessage(kind.content))
            // A sticker's image is already on the server (unencrypted, as pack images are); the event is re-sent as is.
            is MsgLikeKind.Sticker -> target.sendRaw(
                STICKER_EVENT_TYPE,
                stickerContent(kind.body, kind.source.url(), kind.info.mimetype, kind.info.width?.toInt(), kind.info.height?.toInt(), kind.info.size?.toLong()).toString(),
            )
            else -> error(str(R.string.this_message_cant_be_forwarded))
        }
        Unit
    }

    // ---- Stickers and GIFs: MSC2545 image packs (im.ponies.*), sent as m.sticker / m.image with the pack's mxc URL ----

    /** Packs as last fetched per room, so re-opening the panel isn't another round trip per pack. */
    private val imagePackCache = ImagePackCache()

    /** Pack fetches already running, by room: two panels opening together share the one fetch. */
    private val imagePackRequests = InFlight<String?, List<ImagePack>>()

    /**
     * Every image pack available in [roomId]: the user's own pack (`im.ponies.user_emotes`), the room's packs
     * (`im.ponies.room_emotes` state, the default key and any key the user enabled) and the packs enabled from
     * other rooms (`im.ponies.emote_rooms`). Room state isn't in the sliding-sync window, so packs are read with
     * the client-server API. The user's pack comes first, named "Your stickers" when it has no name. Answered
     * from [imagePackCache] while it is fresh; a fetch reads the two account-data values together and the room
     * packs a few at a time, instead of every read waiting for the one before it.
     */
    suspend fun imagePacks(roomId: String?): List<ImagePack> {
        imagePackCache.get(roomId)?.let { return it }
        return imagePackRequests.get(roomId) { imagePackCache.get(roomId) ?: fetchImagePacks(roomId) }
    }

    private suspend fun fetchImagePacks(roomId: String?): List<ImagePack> = withContext(Dispatchers.IO) {
        val generation = imagePackCache.currentGeneration()
        val client = requireClient()
        coroutineScope {
            val userPack = async { accountDataJson(USER_EMOTES_TYPE) }
            val enabledRooms = async { accountDataJson(EMOTE_ROOMS_TYPE) }
            val enabled = enabledRooms.await()?.optJSONObject("rooms")
            val wanted = linkedMapOf<String, MutableSet<String>>()
            if (roomId != null) wanted.getOrPut(roomId) { linkedSetOf() }.add("")
            enabled?.keys()?.forEach { enabledRoom ->
                val keys = enabled.optJSONObject(enabledRoom) ?: return@forEach
                val set = wanted.getOrPut(enabledRoom) { linkedSetOf() }
                keys.keys().forEach { set.add(it) }
            }
            // Room packs together, a few at a time; awaitAll keeps the wanted order, so the list (and which
            // copy of a pack seen twice wins) is the one the sequential reads produced.
            val few = Semaphore(IMAGE_PACK_REQUESTS_AT_ONCE)
            val roomPacks = wanted.flatMap { (packRoom, keys) ->
                val roomName = client.getRoom(packRoom)?.use { it.displayName() }.orEmpty()
                keys.map { key ->
                    async {
                        few.withPermit {
                            val (code, body) = clientApi("GET", "/_matrix/client/v3/rooms/${encodePath(packRoom)}/state/$ROOM_EMOTES_TYPE/${encodePath(key)}", null)
                            if (code !in 200..299) null
                            else runCatching { org.json.JSONObject(body) }.getOrNull()
                                ?.let { parseImagePack("$packRoom/$key", roomName.ifBlank { str(R.string.room_pack) }, it, ::mediaSourceJson) }
                        }
                    }
                }
            }
            val packs = mutableListOf<ImagePack>()
            val seen = HashSet<String>()
            fun add(pack: ImagePack?) {
                if (pack != null && pack.images.isNotEmpty() && seen.add(pack.id)) packs += pack
            }
            add(userPack.await()?.let { parseImagePack(USER_PACK_ID, str(R.string.your_stickers), it, ::mediaSourceJson) })
            roomPacks.awaitAll().forEach { add(it) }
            imagePackCache.put(roomId, packs, generation)
            packs
        }
    }

    private fun mediaSourceJson(url: String): String? = runCatching { MediaSource.fromUrl(url).use { it.toJson() } }.getOrNull()

    /** Sends [image] as an `m.sticker` (its body is the description); the pack's image is referenced, not re-uploaded. */
    suspend fun sendSticker(room: Room, image: PackImage, relation: org.json.JSONObject? = null) = withContext(Dispatchers.IO) {
        roomMarks.current().features(room.id())?.let { requireCarried(it, FEATURE_STICKER, image.mimetype.orEmpty(), image.sizeBytes?.toLong() ?: 0) }
        room.sendRaw(STICKER_EVENT_TYPE, stickerContent(image.body, image.url, image.mimetype, image.width, image.height, image.sizeBytes).putOpt("m.relates_to", relation).toString())
        Unit
    }

    /** Sends an animated pack image as an `m.image` (Messages sends GIFs as pictures), referencing the pack's image. */
    suspend fun sendGif(room: Room, image: PackImage, relation: org.json.JSONObject? = null) = withContext(Dispatchers.IO) {
        roomMarks.current().features(room.id())?.let { requireCarried(it, it.attachmentKind(image.mimetype.orEmpty()), image.mimetype.orEmpty(), image.sizeBytes?.toLong() ?: 0) }
        val content = stickerContent(image.body, image.url, image.mimetype, image.width, image.height, image.sizeBytes)
            .put("msgtype", "m.image")
            .put("filename", image.body.ifBlank { image.shortcode } + if (image.mimetype == "image/gif") ".gif" else "")
            .putOpt("m.relates_to", relation)
        room.sendRaw("m.room.message", content.toString())
        Unit
    }

    /**
     * Adds a picture from the device to the user's own image pack (`im.ponies.user_emotes`): uploaded to the
     * homeserver's media repository (pack images are plain `mxc://` URLs, so other rooms can show them) and
     * recorded with its size, as a sticker and, for animated pictures, a GIF. Returns the new pack entry.
     */
    suspend fun addToUserPack(uri: Uri): PackImage = withContext(Dispatchers.IO) {
        val client = requireClient()
        val workDir = appContext.cacheDir.resolve("outgoing/${java.util.UUID.randomUUID()}").apply { mkdirs() }
        try {
            val copied = copyToCache(appContext, uri, workDir)
            // A file picked without a provider type (tests, some file managers) is typed by its extension.
            val guessed = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(copied.file.extension.lowercase())
            val picked = if (copied.mimeType.startsWith("image/")) copied else copied.copy(mimeType = guessed ?: copied.mimeType)
            check(picked.mimeType.startsWith("image/")) { str(R.string.only_pictures_can_be_added_as_stickers) }
            check(picked.file.length() <= MAX_STICKER_BYTES) { str(R.string.stickers_can_be_up_to_mb, MAX_STICKER_BYTES / 1_000_000) }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(picked.file.absolutePath, bounds)
            val width = bounds.outWidth.takeIf { it > 0 }
            val height = bounds.outHeight.takeIf { it > 0 }
            val animated = picked.mimeType == "image/gif" || isAnimatedImage(picked.file)
            val url = client.uploadMedia(picked.mimeType, picked.file.readBytes(), null)
            val pack = accountDataJson(USER_EMOTES_TYPE) ?: org.json.JSONObject()
            val images = pack.optJSONObject("images") ?: org.json.JSONObject().also { pack.put("images", it) }
            val base = picked.file.nameWithoutExtension.lowercase().replace(Regex("[^a-z0-9_]+"), "_").trim('_').ifBlank { "sticker" }
            var shortcode = base
            var n = 2
            while (images.has(shortcode)) shortcode = "${base}_${n++}"
            val info = org.json.JSONObject().put("mimetype", picked.mimeType).put("size", picked.file.length())
            width?.let { info.put("w", it) }
            height?.let { info.put("h", it) }
            val body = picked.file.nameWithoutExtension.ifBlank { shortcode }
            val entry = org.json.JSONObject().put("url", url).put("body", body).put("info", info).put("usage", org.json.JSONArray().put("sticker"))
            if (animated && picked.mimeType != "image/gif") entry.put("animated", true)
            images.put(shortcode, entry)
            if (pack.optJSONObject("pack") == null) {
                pack.put("pack", org.json.JSONObject().put("display_name", "Your stickers").put("usage", org.json.JSONArray().put("sticker")))
            }
            client.setAccountData(USER_EMOTES_TYPE, pack.toString())
            imagePackCache.clear()
            PackImage(
                shortcode = shortcode,
                body = body,
                url = url,
                sourceJson = MediaSource.fromUrl(url).use { it.toJson() },
                mimetype = picked.mimeType,
                width = width,
                height = height,
                sizeBytes = picked.file.length(),
                animated = animated,
                sticker = true,
            )
        } finally {
            workDir.deleteRecursively()
        }
    }

    /** Removes an image the user added from their pack (the picture stays on the server for messages that used it). */
    suspend fun removeFromUserPack(shortcode: String) = withContext(Dispatchers.IO) {
        val client = requireClient()
        val pack = accountDataJson(USER_EMOTES_TYPE) ?: return@withContext
        val images = pack.optJSONObject("images") ?: return@withContext
        if (!images.has(shortcode)) return@withContext
        images.remove(shortcode)
        client.setAccountData(USER_EMOTES_TYPE, pack.toString())
        imagePackCache.clear()
    }

    private fun isAnimatedImage(file: File): Boolean = runCatching {
        val source = android.graphics.ImageDecoder.createSource(file)
        android.graphics.ImageDecoder.decodeDrawable(source) { decoder, _, _ -> decoder.setTargetSize(1, 1) } is android.graphics.drawable.AnimatedImageDrawable
    }.getOrDefault(false)

    /**
     * Paginates back until [eventId] is in the open timeline (a reply's original, a search hit), at most
     * [maxPages] pages; false when the start of the room was reached without finding it.
     */
    suspend fun paginateUntil(timeline: Timeline, eventId: String, maxPages: Int = 40): Boolean = withContext(Dispatchers.IO) {
        repeat(maxPages) {
            if (_messages.value.any { it.id == eventId }) return@withContext true
            if (timeline.paginateBackwards(50u.toUShort())) return@withContext _messages.value.any { it.id == eventId }
        }
        _messages.value.any { it.id == eventId }
    }

    /** Searches the text of every conversation's messages; the caller closes it. */
    internal suspend fun openMessageSearch(): MessageSearch = withContext(Dispatchers.IO) { SdkMessageSearch.open(requireClient()) }

    /** The photos, files and links of a conversation; the caller closes it. */
    internal suspend fun openSharedContent(roomId: String): SharedContent = withContext(Dispatchers.IO) { SdkSharedContent.open(openRoom(roomId), ::attachmentOf) }

    private val linkPreviews = android.util.LruCache<String, java.util.Optional<LinkPreview>>(64)

    /** Previews being fetched, by URL: every visible message with the same link shares the one request. */
    private val linkPreviewRequests = InFlight<String, LinkPreview?>()

    /**
     * OpenGraph preview of [url] from the homeserver (`/media/preview_url` through `Client.getUrlPreview`), with
     * its image downloaded at the size the card shows; null when the server has no preview (previews disabled,
     * unreachable page, no title). Asked for once per URL at a time ([linkPreviewRequests]), however many
     * messages on screen carry it, and kept in [linkPreviews] from then on.
     */
    suspend fun linkPreview(url: String): LinkPreview? {
        linkPreviews.get(url)?.let { return it.orElse(null) }
        if (!previewsMayDownload(appContext)) return null
        return linkPreviewRequests.get(url) { fetchLinkPreview(url) }
    }

    private suspend fun fetchLinkPreview(url: String): LinkPreview? = withContext(Dispatchers.IO) {
        linkPreviews.get(url)?.let { return@withContext it.orElse(null) }
        val preview = try {
            val json = org.json.JSONObject(requireClient().getUrlPreview(url, null))
            fun field(name: String) = json.optString(name).trim().takeIf { it.isNotEmpty() }
            val title = field("og:title")
            val description = field("og:description")
            if (title == null && description == null) {
                null
            } else {
                val image = field("og:image")?.takeIf { it.startsWith("mxc://") }?.let { mxc ->
                    try {
                        // The card is 280dp wide and decodes at 560px: the homeserver's thumbnail, not the
                        // page's own picture at whatever size it was published (often 1200px and up).
                        mediaPreviewFile(MediaSource.fromUrl(mxc).use { it.toJson() }, "link-preview")
                    } catch (error: Exception) {
                        null
                    }
                }
                LinkPreview(url = url, title = title, description = description, siteName = field("og:site_name"), image = image)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.i(TAG, "No preview for $url: ${error.message}")
            null
        }
        linkPreviews.put(url, java.util.Optional.ofNullable(preview))
        preview
    }

    private fun eventOrTransactionId(id: String): EventOrTransactionId =
        if (id.startsWith("$")) EventOrTransactionId.EventId(id) else EventOrTransactionId.TransactionId(id)

    /**
     * Copies a picked document/photo into the cache (the SDK uploads from a file path), then sends it as
     * m.image / m.video (with a generated thumbnail) or m.file depending on its MIME type.
     */
    suspend fun sendAttachment(timeline: Timeline, room: Room, uri: Uri) = withContext(Dispatchers.IO) {
        // A per-send directory keeps the original file name, which the SDK uses as the event body.
        val workDir = appContext.cacheDir.resolve("outgoing/${java.util.UUID.randomUUID()}").apply { mkdirs() }
        try {
            val picked = copyToCache(appContext, uri, workDir)
            sendFileAttachment(timeline, picked.file, picked.mimeType, workDir, roomId = room.id())
        } finally {
            workDir.deleteRecursively()
        }
    }

    /**
     * Sends a file the composer staged (a cache copy from [copyToCache]) and deletes it afterwards. [caption] goes
     * out as part of it, with the people it mentions and as a reply to [replyToEventId].
     */
    internal suspend fun sendStaged(
        timeline: Timeline,
        room: Room,
        shared: SharedFile,
        caption: String? = null,
        mentions: List<RoomPerson> = emptyList(),
        replyToEventId: String? = null,
    ) = withContext(Dispatchers.IO) {
        val workDir = (shared.file.parentFile ?: appContext.cacheDir).resolve("work").apply { mkdirs() }
        try {
            sendFileAttachment(timeline, shared.file, shared.mimeType, workDir, caption, mentions, replyToEventId, room.id())
        } finally {
            workDir.deleteRecursively()
            shared.file.delete()
            shared.file.parentFile?.takeIf { it.list()?.isEmpty() == true }?.delete()
        }
    }

    /**
     * Sends a share the user confirmed: its text, then each staged copy through the attachment path (m.image /
     * m.video with a thumbnail, or m.file). The caller deletes the staged copies.
     */
    internal suspend fun sendShared(timeline: Timeline, room: Room, text: String?, files: List<SharedFile>) = withContext(Dispatchers.IO) {
        if (!text.isNullOrBlank()) sendText(timeline, room, text)
        // A few at a time, as the composer already sends its tray: one after another, each
        // file's decode, thumbnail and upload waited for the last file's upload to finish, so
        // a share of twenty photos paid twenty preparations end to end on top of the bytes.
        // Every file is attempted; the first failure, in the share's own order, is the one told.
        val sends = asyncBounded(files, SHARED_SENDS_AT_ONCE) { shared ->
            try {
                // Thumbnails go beside the copy, not over a shared file that happens to be called thumbnail.jpg,
                // and each send has a work directory of its own now that several run together.
                val workDir = (shared.file.parentFile ?: appContext.cacheDir)
                    .resolve("work-${java.util.UUID.randomUUID()}").apply { mkdirs() }
                try {
                    sendFileAttachment(timeline, shared.file, shared.mimeType, workDir, roomId = room.id())
                } finally {
                    workDir.deleteRecursively()
                }
                Result.success(Unit)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Result.failure(failure)
            }
        }
        // All awaited before any failure is thrown, so leaving this scope cannot cancel a
        // send still running beside the one that failed.
        sends.map { it.await() }.forEach { it.getOrThrow() }
    }

    /** Sends an already-materialised file; [workDir] receives any generated thumbnail. */
    internal suspend fun sendFileAttachment(
        timeline: Timeline,
        original: File,
        originalType: String,
        workDir: File,
        caption: String? = null,
        mentions: List<RoomPerson> = emptyList(),
        replyToEventId: String? = null,
        /** The room it goes to, to hold it to what its network takes. */
        roomId: String? = null,
    ) {
        val optimized = if (SendSettings.get(appContext).photoQuality.value == PhotoQuality.Optimized) optimizedPhoto(original, originalType, workDir.resolve("photo")) else null
        val file = optimized ?: original
        val mimetype = if (optimized != null) "image/jpeg" else originalType
        val size = file.length().toULong()
        if (roomId != null) roomMarks.current().features(roomId)?.let { requireCarried(it, it.attachmentKind(mimetype), mimetype, file.length()) }
        val params = UploadParameters(
            source = UploadSource.File(file.absolutePath),
            caption = caption,
            formattedCaption = if (caption == null || mentions.isEmpty()) null else FormattedBody(MessageFormat.Html, mentionHtml(caption, mentions)),
            mentions = if (mentions.isEmpty()) null else Mentions(mentions.map { it.userId }, false),
            inReplyTo = replyToEventId,
            extraContentJson = null,
        )
        val handle = when {
            mimetype.startsWith("image/") -> {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                val width = bounds.outWidth.takeIf { it > 0 }
                val height = bounds.outHeight.takeIf { it > 0 }
                val thumbnail = if (width != null && height != null && maxOf(width, height) > THUMBNAIL_PX) {
                    // Sampling alone lands anywhere in [THUMBNAIL_PX, 2·THUMBNAIL_PX) — a photo
                    // optimized to 2048 px sampled to a 1024 px thumbnail, some 64% more pixels
                    // (and, measured on a proxy encode, ~39% more thumbnail bytes) uploaded than
                    // the 800 px asked for. Scaled the rest of the way, as previews already are.
                    BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sampleSize(width, height, THUMBNAIL_PX) })
                        ?.let { sampled ->
                            val (thumbWidth, thumbHeight) = previewSize(sampled.width, sampled.height, THUMBNAIL_PX)
                            val exact = if (thumbWidth == sampled.width && thumbHeight == sampled.height) sampled
                            else Bitmap.createScaledBitmap(sampled, thumbWidth, thumbHeight, true).also { if (it !== sampled) sampled.recycle() }
                            writeThumbnail(exact, workDir)
                        }
                } else null
                timeline.sendImage(
                    params,
                    thumbnail?.first,
                    ImageInfo(height?.toULong(), width?.toULong(), mimetype, size, thumbnail?.second, null, null, null),
                )
            }
            mimetype.startsWith("video/") -> {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(file.absolutePath)
                    val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                    val rawWidth = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
                    val rawHeight = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                    val (width, height) = if (rotation % 180 != 0) rawHeight to rawWidth else rawWidth to rawHeight
                    val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                    val thumbnail = retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, THUMBNAIL_PX, THUMBNAIL_PX)
                        ?.let { writeThumbnail(it, workDir) }
                    timeline.sendVideo(
                        params,
                        thumbnail?.first,
                        VideoInfo(duration?.let(Duration::ofMillis), height?.toULong(), width?.toULong(), mimetype, size, thumbnail?.second, null, null),
                    )
                } finally {
                    retriever.release()
                }
            }
            else -> timeline.sendFile(params, FileInfo(mimetype, size, null, null))
        }
        handle.use { it.join() }
    }

    private fun writeThumbnail(bitmap: Bitmap, workDir: File): Pair<UploadSource, ThumbnailInfo> {
        val file = File(workDir, "thumbnail.jpg")
        try {
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it)) }
            return UploadSource.File(file.absolutePath) to
                ThumbnailInfo(bitmap.height.toULong(), bitmap.width.toULong(), "image/jpeg", file.length().toULong())
        } finally {
            bitmap.recycle()
        }
    }

    /** Shares a place as an encrypted `m.location` event (MSC3488: this device's own position). */
    internal suspend fun sendLocation(timeline: Timeline, room: Room, location: SharedLocation) = withContext(Dispatchers.IO) {
        timeline.sendLocation(
            body = "Location: ${location.geoUri}",
            geoUri = location.geoUri,
            description = null,
            zoomLevel = null,
            assetType = org.matrix.rustcomponents.sdk.AssetType.SENDER,
            repliedToEventId = null,
        )
    }

    // ---- Live location (MSC3489): a room state event says who shares and until when; the places are encrypted messages. ----

    /**
     * Whether this account may share its live location in [room]: groups made by other apps often leave that to admins,
     * and where messages aren't encrypted, every server there could follow along.
     */
    internal suspend fun canShareLiveLocation(room: Room): Boolean = withContext(Dispatchers.IO) {
        room.isEncrypted() && room.getPowerLevels().use { it.canOwnUserSendState(StateEventType.BeaconInfo) }
    }

    internal suspend fun startLiveLocation(roomId: String, duration: kotlin.time.Duration): Unit = withContext(Dispatchers.IO) {
        openRoom(roomId).use {
            check(it.isEncrypted()) { str(R.string.your_live_location_is_only_shared_where) }
            it.startLiveLocationShare(duration.inWholeMilliseconds.toULong())
        }
    }

    internal suspend fun sendLiveLocation(roomId: String, location: SharedLocation): Unit = withContext(Dispatchers.IO) {
        openRoom(roomId).use { it.sendLiveLocation(location.geoUri) }
    }

    internal suspend fun stopLiveLocation(roomId: String): Unit = withContext(Dispatchers.IO) {
        check(restore()) { str(R.string.sign_in_to_a_matrix_account_first) }
        openRoom(roomId).use { it.stopLiveLocationShare() }
    }

    /** Calls [onEnded] with the room of each live location this account ends, on whichever device. */
    internal fun onOwnLiveLocationEnded(onEnded: (String) -> Unit): AutoCloseable =
        requireClient().subscribeToOwnBeaconInfoUpdates(object : BeaconInfoListener {
            override fun onUpdate(update: BeaconInfoUpdate) {
                if (!update.live) onEnded(update.roomId)
            }
        })

    /** Who shares their live location in [room], as it changes. */
    internal fun liveShares(room: Room): Flow<List<LiveShare>> = callbackFlow {
        val observer = room.liveLocationsObserver()
        val shares = mutableListOf<LiveLocationShare>()
        val batches = Channel<List<LiveLocationShareUpdate>>(Channel.UNLIMITED)
        val handle = observer.subscribe(object : LiveLocationsListener {
            override fun onUpdate(updates: List<LiveLocationShareUpdate>) {
                batches.trySend(updates)
            }
        })
        val names = mutableMapOf<String, String>()
        launch {
            for (batch in batches) {
                batch.forEach(shares::applyUpdate)
                trySend(shares.map { share ->
                    val name = names.getOrPut(share.userId) {
                        runCatching { room.memberDisplayName(share.userId) }.getOrNull()?.takeIf { it.isNotBlank() } ?: share.userId
                    }
                    LiveShare(
                        userId = share.userId,
                        name = name,
                        own = share.userId == _account.value?.userId,
                        location = share.lastLocation?.location?.geoUri?.let(::parseGeoUri),
                        updatedMillis = share.lastLocation?.ts?.toLong(),
                        endsMillis = (share.startTs + share.timeout).toLong(),
                    )
                })
            }
        }
        awaitClose {
            handle.cancel()
            handle.close()
            observer.close()
        }
    }.flowOn(Dispatchers.IO)

    /** Sends a recorded Ogg/Opus clip as an MSC3245 voice message and deletes the local recording. */
    suspend fun sendVoiceMessage(timeline: Timeline, room: Room, recording: VoiceRecording) = withContext(Dispatchers.IO) {
        try {
            roomMarks.current().features(room.id())?.let { requireCarried(it, FEATURE_VOICE, VOICE_MIMETYPE, recording.file.length()) }
            val params = UploadParameters(UploadSource.File(recording.file.absolutePath), recording.effect, null, null, null, null)
            val info = AudioInfo(Duration.ofMillis(recording.durationMillis), recording.file.length().toULong(), VOICE_MIMETYPE)
            timeline.sendVoiceMessage(params, info, recording.waveform).use { it.join() }
        } finally {
            recording.file.delete()
        }
    }

    /**
     * Downloads (and, for encrypted rooms, decrypts) media through the SDK into a stable cache file so the
     * UI can decode images, play voice clips and hand files to other apps. The SDK writes the file itself
     * (`getMediaFile`): the attachment never transits this process as a whole-file `ByteArray`, however
     * large it is. It still arrives whole before anything can play — the SDK offers no streaming or
     * range fetch — and a Beeper file is opened a segment at a time from its downloaded ciphertext.
     */
    suspend fun mediaFile(sourceJson: String, filename: String): File =
        mediaFiles.get(sourceJson, filename) { partial ->
            try {
                val beeper = beeperFile(sourceJson)
                if (beeper == null) {
                    // Plain and Matrix-encrypted alike: the SDK reads the source, decrypting its own.
                    downloadMedia({ MediaSource.fromJson(sourceJson) }, filename, partial)
                } else {
                    beeper.decryptDownloadedTo(partial) { encrypted ->
                        downloadMedia({ MediaSource.fromUrl(beeper.url) }, filename, encrypted)
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // The screens only show that there is no picture.
                android.util.Log.w(TAG, "Media could not be loaded", error)
                throw error
            }
        }

    /**
     * [mediaFile] for a picture shown at preview size: where the homeserver holds the picture itself (a plain
     * `mxc://` source, as bridged and unencrypted conversations send), its thumbnail at the size shown (720px for a bubble, 256px for a sticker-grid cell) instead of the
     * original — a photo of several megabytes for a 240dp bubble was the whole download, on whatever connection
     * the phone has. Encrypted and Beeper files have no server thumbnail and come whole, as before, as does a
     * picture whose thumbnail the server won't make. The thumbnail is cached apart from the original, which
     * opening the picture still fetches.
     */
    suspend fun mediaPreviewFile(sourceJson: String, filename: String, targetPx: Int = PREVIEW_THUMBNAIL_PX.toInt()): File {
        val url = plainMediaUrl(sourceJson) ?: return mediaFile(sourceJson, filename)
        val side = targetPx.coerceIn(64, 1024).toULong()
        return try {
            mediaFiles.get("preview:$side:$sourceJson", "preview-$filename") { partial ->
                val thumbnail = MediaSource.fromUrl(url).use { requireClient().getMediaThumbnail(it, side, side) }
                // An empty thumbnail is no thumbnail: fail here so it isn't cached and the original is fetched.
                check(thumbnail.isNotEmpty()) { "Empty thumbnail" }
                partial.writeBytes(thumbnail)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.i(TAG, "No thumbnail for a preview; fetching the picture", error)
            mediaFile(sourceJson, filename)
        }
    }

    /**
     * The media [source] makes, downloaded by the SDK straight to [dest] — in [dest]'s folder, so
     * persisting it is a rename. [source] is a factory because a failed persist falls back to the
     * old whole-file download (see [downloadTo]), which needs a source of its own.
     */
    private suspend fun downloadMedia(source: () -> MediaSource, filename: String, dest: File) {
        // Only used by the SDK to name its temporary file; the name's own extension usually says it.
        val mimeType = android.webkit.MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(File(filename).extension.lowercase()) ?: "application/octet-stream"
        downloadTo(
            dest,
            fetchFile = { target ->
                source().use {
                    requireClient().getMediaFile(
                        mediaSource = it,
                        filename = safeFileName(filename),
                        mimeType = mimeType,
                        useCache = true,
                        tempDir = target.parentFile?.absolutePath,
                        progressWatcher = null,
                    ).use { handle -> handle.persist(target.absolutePath) }
                }
            },
            fetchBytes = { source().use { requireClient().getMediaContent(it, null) } },
            onFallback = { android.util.Log.w(TAG, "Media file could not be persisted; fetching it whole") },
        )
    }

    private val mediaFiles = MediaFiles(accountMediaDir(appContext, accountId))

    /**
     * Sends a read receipt for the newest event so the room's unread badge clears; opening also drops a "Mark as
     * unread". Asked for every message that arrives while the conversation is open, so the sends are coalesced
     * ([readReceipts]): the first goes at once, a burst becomes one trailing receipt for its newest event. Held
     * here rather than by the caller, so leaving the conversation cannot cancel it; [flushReadReceipt] settles it
     * on the way out.
     */
    fun markAsRead(timeline: Timeline, roomId: String) {
        readReceipts.flushOthers(roomId)
        readReceipts.offer(roomId, timeline)
    }

    /** Sends [roomId]'s held read receipt now, if one is waiting (the conversation is being left). */
    fun flushReadReceipt(roomId: String) = readReceipts.flush(roomId)

    suspend fun react(timeline: Timeline, room: Room, eventId: String, emoji: String) = withContext(Dispatchers.IO) {
        timeline.toggleReaction(org.matrix.rustcomponents.sdk.EventOrTransactionId.EventId(eventId), emoji)
    }

    /** Loads a page of older messages; true once the start is reached. */
    suspend fun paginateOlder(timeline: Timeline): Boolean = withContext(Dispatchers.IO) {
        if (observedTimeline !== timeline) return@withContext timeline.paginateBackwards(OLDER_PAGE.toUShort())
        // A page can hold nothing but replies in threads, which don't show here; then the next one is wanted, too.
        val before = _messages.value.size
        repeat(OLDER_PAGES) {
            if (timeline.paginateBackwards(OLDER_PAGE.toUShort())) return@withContext true
            if (withTimeoutOrNull(OLDER_SETTLE_MS) { _messages.first { it.size != before } } != null || observedTimeline !== timeline) return@withContext false
        }
        false
    }
    /**
     * Turns free-form server input into a homeserver base URL. Explicit URLs keep
     * the strict HTTPS validation; bare server names (and Matrix IDs) go through
     * `.well-known/matrix/client` discovery first, falling back to
     * `https://<server>` when the server publishes no delegation.
     */
    suspend fun resolveHomeserverUrl(value: String): String = resolveDiscovery(value).first

    /**
     * [resolveHomeserverUrl], and whether the answer may be cached with what else discovery
     * learns ([discoveryCache]). A delegation a server published, and an explicit URL (which no
     * lookup produced), may; the `https://<server>` fallback may not, because a failed well-known
     * lookup looks exactly like a server with no delegation, and caching it would keep a
     * transient failure, or a delegation published meanwhile, from being seen for five minutes.
     * The cache is keyed by [value] exactly as given, so only the same input reuses an answer.
     */
    private suspend fun resolveDiscovery(value: String): Pair<String, Boolean> = withContext(Dispatchers.IO) {
        discoveryCache.get(value, android.os.SystemClock.elapsedRealtime())?.let { return@withContext it.url to true }
        val input = value.trim()
        require(input.isNotBlank()) { str(R.string.enter_your_homeserver_address) }
        val candidate = serverNameFromMxid(input) ?: input
        if ("://" in candidate) {
            val url = normalizeHomeserverUrl(candidate)
            discoveryCache.put(value, url, nowMillis = android.os.SystemClock.elapsedRealtime())
            return@withContext url to true
        }
        val server = candidate.substringBefore('/').trim()
        require(server.isValidServerName()) { str(R.string.enter_a_valid_https_homeserver_url) }
        val delegated = discoverHomeserverBaseUrl(server)
        if (delegated != null) {
            discoveryCache.put(value, delegated, nowMillis = android.os.SystemClock.elapsedRealtime())
            delegated to true
        } else {
            "https://$server" to false
        }
    }

    private fun discoverHomeserverBaseUrl(server: String): String? {
        return try {
            val connection = java.net.URL("https://$server/.well-known/matrix/client").openConnection() as java.net.HttpURLConnection
            try {
                connection.connectTimeout = 8000
                connection.readTimeout = 8000
                connection.instanceFollowRedirects = true
                connection.setRequestProperty("Accept", "application/json")
                if (connection.responseCode != java.net.HttpURLConnection.HTTP_OK) return null
                val body = connection.inputStream.bufferedReader().use { it.readText() }.trim()
                if (body.isEmpty() || body.length > 65536) return null
                val baseUrl = org.json.JSONObject(body).optJSONObject("m.homeserver")?.optString("base_url")?.trim().orEmpty()
                if (baseUrl.isBlank()) return null
                runCatching { normalizeHomeserverUrl(baseUrl) }.getOrNull()
            } finally {
                connection.disconnect()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun normalizeHomeserverUrl(value: String): String {
        val url = URI(value.trim())
        // Plain-HTTP local Synapse (DEVELOPMENT.md): only debug and the test-only `minified` build set this flag,
        // alongside their cleartext network security config. Release builds never accept it.
        val localDebugHomeserver =
            appContext.resources.getBoolean(R.bool.allow_local_dev_homeserver) &&
            url.scheme == "http" &&
            url.port == 8008 &&
            when (url.host?.lowercase()) {
                "10.0.2.2", "127.0.0.1", "localhost" -> true
                else -> false
            }
        require(
            (url.scheme == "https" || localDebugHomeserver) &&
                !url.host.isNullOrBlank() &&
                url.userInfo == null &&
                url.query == null &&
                url.fragment == null &&
                (url.port == -1 || url.port in 1..65535)
        ) {
            str(R.string.enter_a_valid_https_homeserver_url)
        }
        return url.normalize().toASCIIString().trimEnd('/')
    }

    private suspend fun createClient(homeserver: String): Client {
        val root = appContext.filesDir.resolve(STORE_DIR).apply { mkdirs() }
        // State and crypto stores in `data`, event and media caches in `store-cache`, all encrypted with the store key.
        // No `sessionPaths` here: it replaces the store configuration with an unencrypted one.
        // Unsealed once: each storeKey() is a preferences read, a Base64 decode and a Keystore decrypt.
        val key = storeKey()
        val store = SqliteStoreBuilder(root.resolve(STORE_DATA_DIR).absolutePath, root.resolve(STORE_CACHE_DIR).absolutePath)
            .key(key)
        val builder = ClientBuilder()
            .homeserverUrl(homeserver)
            .slidingSyncVersionBuilder(SlidingSyncVersionBuilder.UNSTABLE)
            .sqliteStore(store)
            // Bootstraps this account's cross-signing identity on its first login, which recovery
            // (secret storage) and session verification build on.
            .autoEnableCrossSigning(true)
            .setSessionDelegate(sessionDelegate)
            // A conversation's unread count then leaves its threads out ([threadReads] looks after those).
            .threadsEnabled(enabled = true, threadSubscriptions = false)
            // Searching messages: their decrypted words are indexed on this device, encrypted like the other stores.
            .withSearchIndexStore(root.resolve(STORE_SEARCH_DIR).apply { mkdirs() }.absolutePath, searchIndexPassword(key))
        val sdk = reaching(homeserver) { builder.build() }
        // Bound the SDK's media cache at its own defaults ([sdkMediaRetentionPolicy]): unset, it
        // caches everything forever beside the app's bounded decrypted-media cache. A failure
        // here must not fail signing in, but it is said in the log rather than passed over.
        try {
            sdk.setMediaRetentionPolicy(sdkMediaRetentionPolicy())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            android.util.Log.w(TAG, "The SDK media cache could not be bounded", failure)
        }
        return sdk
    }

    /** Runs [action], which asks [homeserver] something; a server that can't be reached is explained. */
    private suspend fun <T> reaching(homeserver: String, action: suspend () -> T): T {
        return try {
            action()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // The SDK's HTTP layer reports every transport failure as "error sending request for url (…)" and
            // keeps the cause to itself; a second look with Android's own HTTP stack names it.
            val message = failure.message.orEmpty()
            if ("error sending request" !in message && "Connection" !in message && "connect" !in message) throw failure
            throw IllegalStateException(connectionDiagnosis(homeserver, message), failure)
        }
    }

    /**
     * Why `homeserver` couldn't be reached, in the user's terms, found by requesting its
     * `/_matrix/client/versions` with the platform's HTTP stack (which does explain itself).
     */
    private fun connectionDiagnosis(homeserver: String, sdkMessage: String): String {
        val host = runCatching { java.net.URI(homeserver).host }.getOrNull() ?: homeserver
        val probe = runCatching {
            val connection = java.net.URL("$homeserver/_matrix/client/versions").openConnection() as java.net.HttpURLConnection
            try {
                connection.connectTimeout = 8000
                connection.readTimeout = 8000
                connection.setRequestProperty("Accept", "application/json")
                connection.responseCode
            } finally {
                connection.disconnect()
            }
        }
        val cause = probe.exceptionOrNull()
        val detail = cause?.let { "${it.javaClass.simpleName}: ${it.message}" } ?: "HTTP ${probe.getOrNull()}"
        val explanation = when {
            cause is javax.net.ssl.SSLHandshakeException || cause is javax.net.ssl.SSLPeerUnverifiedException ||
                cause?.message?.contains("certif", ignoreCase = true) == true || cause?.message?.contains("Trust anchor") == true ->
                str(R.string.android_doesnt_trust_s_certificate_browsers_often, host)
            cause is java.net.UnknownHostException -> str(R.string.the_name_couldnt_be_looked_up_on, host)
            cause is java.net.ConnectException || cause is java.net.SocketTimeoutException || cause is java.net.NoRouteToHostException ->
                str(R.string.this_device_couldnt_connect_to_a_firewall, host)
            cause == null && probe.getOrNull() in 200..399 ->
                str(R.string.android_reaches_but_the_matrix_engines_tls, host)
            cause == null -> str(R.string.answers_matrix_client_versions_with_http_so, host, probe.getOrThrow())
            else -> str(R.string.couldnt_be_reached_from_this_device, host)
        }
        return str(R.string.details_matrix_engine, explanation, detail, sdkMessage)
    }

    private fun requireClient(): Client = client ?: error(str(R.string.sign_in_to_a_matrix_account_first))

    /** The session's MatrixRTC calls (Element Call), created on first use: a ring, a call started or answered, a DM being read. */
    fun callSession(): NativeMatrixCallSession = synchronized(this) {
        _callSession.value ?: run {
            // Timed where it is built, so what startup no longer pays (and a first call now does) is a
            // number in the log rather than a claim: compare with the list's own fill time in Settings.
            val began = android.os.SystemClock.elapsedRealtime()
            NativeMatrixCallSession(
                appContext,
                requireClient(),
                CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            ).also {
                _callSession.value = it
                android.util.Log.i(TAG, "Call stack built in ${android.os.SystemClock.elapsedRealtime() - began} ms on first need")
            }
        }
    }

    /**
     * Someone rings: whatever answering needs is got ready while they do. After a push that includes sync, which also
     * tells when they give up.
     */
    internal fun expectCall(roomId: String) {
        repositoryScope.launch {
            try {
                if (!restore()) return@launch
                // Declined or given up by now, perhaps.
                withContext(Dispatchers.Main.immediate) { if (IncomingCalls.isRinging(appContext, roomId)) callSession().expectCall(roomId) }
                startSync()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.w(TAG, "Not ready for the call that rings", error)
            }
        }
    }

    /**
     * Whether this account answered or declined the ring [eventId] on some device, as the conversation's history tells
     * once sync has brought it; false when it doesn't say.
     */
    internal suspend fun ringSettled(roomId: String, eventId: String): Boolean = withContext(Dispatchers.IO) {
        val room = sdkRoom(roomId) ?: return@withContext false
        startSync()
        val own = ownUserId()
        val seen = LinkedHashMap<String, org.matrix.rustcomponents.sdk.EventTimelineItem>()
        val news = kotlinx.coroutines.channels.Channel<List<TimelineDiff>>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        var timeline: Timeline? = null
        var handle: TaskHandle? = null
        try {
            timeline = room.timeline()
            handle = timeline.addListener(object : TimelineListener {
                override fun onUpdate(diffs: List<TimelineDiff>) { news.trySend(diffs) }
            })
            fun settled(): Boolean {
                val ring = seen[eventId] ?: return false
                val content = ring.content as? TimelineItemContent.RtcNotification ?: return false
                if (content.isJoined || own != null && own in content.declinedBy) return true
                val events = seen.values.sortedBy { it.timestamp }
                val next = events.firstOrNull { it.content is TimelineItemContent.RtcNotification && it.timestamp > ring.timestamp }?.timestamp?.toLong()
                val changes = events.filter { ((it.content as? TimelineItemContent.State)?.content as? OtherState.Custom)?.eventType in CALL_MEMBER_EVENT_TYPES }
                    .mapNotNull(::callMemberChangeOf)
                return callOutcome(ring.timestamp.toLong(), next, ring.sender, own, changes).first
            }
            // Until sync has settled: the answer comes after the ring, perhaps in a later part.
            withTimeoutOrNull(RING_HISTORY_MS) {
                for (diffs in news) {
                    for (event in diffs.flatMap(::timelineDiffItems).mapNotNull { it.asEvent() }) {
                        (event.eventOrTransactionId as? EventOrTransactionId.EventId)?.let { seen[it.eventId] = event }
                    }
                    if (settled()) break
                }
            }
            settled()
        } finally {
            handle?.close()
            timeline?.close()
            room.close()
        }
    }

    /** A ring in [roomId] ended without an answer here. */
    internal fun callMissed(roomId: String) {
        val session = callSession ?: return
        repositoryScope.launch(Dispatchers.Main.immediate) { session.callMissed(roomId) }
    }

    /** The call session if one was needed yet; never creates one. */
    internal fun runningCallSession(): NativeMatrixCallSession? = callSession

    /** Room of the call running on this device, if any. */
    internal fun activeCallRoomId(): String? = callSession?.activeRoomId

    /** The SDK room for [roomId] in the live session; the caller closes it. */
    internal fun sdkRoom(roomId: String): Room? = client?.getRoom(roomId)

    /** MatrixRTC transports the homeserver advertises (MSC4143 endpoint, else well-known `rtc_foci`). */
    suspend fun rtcTransports(): List<RtcTransport> = withContext(Dispatchers.IO) {
        requireClient().discoverRtcTransports().orEmpty()
    }

    /** Declines the ring [notificationEventId] in [roomId] (`m.rtc.decline`), restoring the session when cold. */
    suspend fun declineCall(roomId: String, notificationEventId: String) = withContext(Dispatchers.IO) {
        check(restore()) { str(R.string.sign_in_to_a_matrix_account_first) }
        val room = requireClient().getRoom(roomId) ?: error(str(R.string.conversation_is_unavailable))
        room.use { it.declineCall(notificationEventId) }
    }

    // ---- Conversation details, profile and sessions (phase 6) ----

    /** Avatars being fetched; the SDK keeps those it has, encrypted and over restarts, but fetches one twice for two who ask at once. */
    private val avatarFetches = SharedFetches<String, Bitmap?>()

    /** An avatar (`mxc://`) as a homeserver thumbnail about [sizePx] square, decoded for display; also a contact's picture ([BridgedContacts]). */
    suspend fun avatarBitmap(url: String, sizePx: Int): Bitmap? {
        if (url.startsWith("content:")) return withContext(Dispatchers.IO) { BridgedContacts.photo(appContext, url, sizePx) }
        val side = sizePx.coerceIn(32, 512).toULong()
        return avatarFetches.get("$url@$side") {
            // An encrypted picture comes with its key.
            val bytes = (if (url.startsWith("{")) MediaSource.fromJson(url) else MediaSource.fromUrl(url)).use { source ->
                try {
                    requireClient().getMediaThumbnail(source, side, side)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    // Some servers have the picture of a bridge's user but no thumbnail of it.
                    requireClient().getMediaContent(source, null)
                }
            }
            decodeAvatar(bytes, side.toInt())
        }
    }

    /**
     * Everything conversation details shows: name, topic, people, notification level, what this account may change.
     *
     * Kept briefly per room, and shared with the @ mention list, which asks for the same people: opening
     * details, closing them and reopening, or deleting and retyping an @, used to read every member again
     * each time — in a ten-thousand-person room a full member sync and ten thousand conversions to show a
     * hundred rows or four mention choices. The kept answer is only served while the room's list entry still
     * says the same about who is in it and what it is called ([MatrixRoom.detailsKey]), so someone joining,
     * leaving or being invited, a rename or a new picture is read fresh at once; the brief expiry bounds the
     * rest (topic, notification level, power levels), and this device's own changes to those drop the room
     * outright. A room the list doesn't hold is never kept. Asks at the same time share one read.
     */
    suspend fun roomDetails(roomId: String): RoomDetails {
        val key = _joinedRooms.value.firstOrNull { it.id == roomId }?.detailsKey
        if (key != null) roomDetailsCache.get(roomId, key, now())?.let { return it }
        val generation = roomDetailsCache.generation()
        return roomDetailsFetches.get(roomId) {
            // Whoever shared this read may have filled the cache since the check above.
            if (key != null) roomDetailsCache.get(roomId, key, now())?.let { return@get it }
            loadRoomDetails(roomId).also { if (key != null) roomDetailsCache.put(roomId, key, it, now(), generation) }
        }
    }

    /**
     * How a bridge knows [userId] (username, phone, email), for their card when it is opened. This used to be
     * asked for the first twenty bridged members inside [roomDetails], one profile request after another in
     * front of the whole page, for a line only a tap on a person shows. Now it is one request for the person
     * tapped, kept briefly; a failure is not kept, so the next tap asks again.
     */
    suspend fun bridgeIdentifiersFor(userId: String): List<String> {
        if (!userId.endsWith(":beeper.local")) return emptyList()
        bridgeIdentifierCache.get(userId, now())?.let { return it }
        val found = bridgeIdentifierFetches.get(userId) {
            bridgeIdentifierCache.get(userId, now()) ?: withContext(Dispatchers.IO) {
                try {
                    val (code, body) = clientApi("GET", "/_matrix/client/v3/profile/${encodePath(userId)}", null)
                    if (code in 200..299) bridgeIdentifiers(org.json.JSONObject(body)) else null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    android.util.Log.w(TAG, "Bridge identifiers of $userId unavailable", error)
                    null
                }
            }
        }
        if (found != null) bridgeIdentifierCache.put(userId, found, now())
        return found.orEmpty()
    }

    private suspend fun loadRoomDetails(roomId: String): RoomDetails = withContext(Dispatchers.IO) {
        val sdk = requireClient()
        val room = sdk.getRoom(roomId) ?: error(str(R.string.conversation_is_unavailable))
        room.use {
            val info = room.roomInfo()
            val ownUserId = room.ownUserId()
            val bridge = roomMarks.current().bridge(roomId)
            // The store first. Where it provably holds everyone the room says is in it — the joined
            // and invited counts match exactly — and sync is running to keep it that way, asking the
            // homeserver for the members again is a network leg (megabytes in a big group) for the
            // same list. Any doubt — counts unknown or short, sync not running — asks as before,
            // and a failed asking falls back to the store list already read.
            // A thousand at a time: the whole list is built either way, so small chunks only bought
            // more crossings into the SDK — a hundred of them in a ten-thousand-person room.
            // Bridge identifiers are not read here at all; see [bridgeIdentifiersFor].
            suspend fun readAll(ask: Boolean) = (if (ask) room.members() else room.membersNoSync()).use { iterator ->
                buildList {
                    while (true) {
                        val chunk = iterator.nextChunk(DETAILS_MEMBER_CHUNK)
                        if (chunk.isNullOrEmpty()) break
                        addAll(chunk)
                    }
                }
            }
            val stored = readAll(ask = false)
            val complete = membersComplete(
                localJoined = stored.count { it.membership is MembershipState.Join },
                localInvited = stored.count { it.membership is MembershipState.Invite },
                expectedJoined = info.joinedMembersCount,
                expectedInvited = info.invitedMembersCount,
                syncRunning = _roomListServiceState.value == org.matrix.rustcomponents.sdk.RoomListServiceState.RUNNING,
            )
            val members = if (complete) stored else try {
                readAll(ask = true)
            } catch (error: Exception) {
                android.util.Log.w(TAG, "Members of $roomId unavailable from the server; using the store", error)
                stored
            }
            val people = members.filter { (it.membership is MembershipState.Join || it.membership is MembershipState.Invite) && it.userId != bridge?.botId }
                .map { member ->
                    RoomPerson(
                        userId = member.userId,
                        displayName = member.displayName?.takeIf { it.isNotBlank() },
                        contactName = BridgedContacts.of(member.userId)?.name,
                        avatarUrl = BridgedContacts.picture(member.userId, member.avatarUrl),
                        invited = member.membership is MembershipState.Invite,
                        role = when (member.suggestedRoleForPowerLevel) {
                            RoomMemberRole.CREATOR, RoomMemberRole.ADMINISTRATOR -> PersonRole.Admin
                            RoomMemberRole.MODERATOR -> PersonRole.Moderator
                            else -> PersonRole.Member
                        },
                        isMe = member.userId == ownUserId,
                    )
                }
                // You first, then joined before invited, then by name. The name in lower case is worked out once
                // each here, not once per comparison of a long list.
                .map { it to it.name.lowercase() }
                .sortedWith(compareBy({ !it.first.isMe }, { it.first.invited }, { it.second }))
                .map { it.first }
            val sdkName = room.displayName().orEmpty().ifBlank { roomId }
            val contact = contactOf(room, roomId, info, bridge, sdkName)
            val matrixDirect = room.isDirect()
            val direct = matrixDirect || contact?.direct == true
            val person = if (direct && contact == null) info.heroes.singleOrNull { it.userId != bridge?.botId } else null
            val dmUserId = if (direct) contact?.userId ?: person?.userId ?: people.singleOrNull { !it.isMe }?.userId else null
            // Only an encrypted DM has an identity to show. Asking anyway — every bridged chat of two,
            // whose person the crypto store has never heard of — put a homeserver round trip in front of
            // the whole details page, every time it opened, for a line the page does not even draw there.
            val identity = dmUserId?.takeIf { info?.encryptionState != uniffi.matrix_sdk_base.EncryptionState.NOT_ENCRYPTED }?.let { userId ->
                try {
                    val sdkEncryption = requireEncryption()
                    fun stateOf(identity: org.matrix.rustcomponents.sdk.UserIdentity) = identity.use {
                        when {
                            it.hasVerificationViolation() -> IdentityState.Changed
                            it.isVerified() -> IdentityState.Verified
                            else -> IdentityState.NotVerified
                        }
                    }
                    // The store first: a person this device shares an encrypted room with is already there.
                    // Only a miss asks the server, and that answer is kept briefly — a person with no
                    // cross-signing identity leaves nothing in the store, so without this every opening of
                    // their details asked again. The kept answer is only ever served on a store miss, so a
                    // tracked identity that changes is read fresh, and verifying or accepting someone
                    // drops it ([forgetDmIdentity]).
                    sdkEncryption.userIdentity(userId, false)?.let(::stateOf)
                        ?: dmIdentityCache.get(userId, now())
                        ?: (sdkEncryption.userIdentity(userId, true)?.let(::stateOf) ?: IdentityState.Unknown)
                            .also { dmIdentityCache.put(userId, it, now()) }
                } catch (error: Exception) {
                    android.util.Log.w(TAG, "Identity of $userId unavailable", error)
                    IdentityState.Unknown
                }
            }
            val settings = requireNotificationSettings()
            val mode = settings.getRoomNotificationSettings(roomId, room.isEncrypted(), room.activeMembersCount() <= 2uL).mode
            room.getPowerLevels().use { power ->
                RoomDetails(
                    roomId = roomId,
                    name = titleOf(sdkName, info, bridge, contact),
                    topic = room.topic()?.takeIf { it.isNotBlank() },
                    avatarUrl = contactPictureOf(contact) ?: info.avatarUrl ?: contact?.avatarUrl ?: person?.avatarUrl,
                    direct = direct,
                    directByBridge = direct && !matrixDirect,
                    encrypted = room.isEncrypted(),
                    people = people,
                    notifications = mode.toLevel(),
                    canInvite = power.canOwnUserInvite(),
                    canRename = power.canOwnUserSendState(StateEventType.RoomName),
                    canSetTopic = power.canOwnUserSendState(StateEventType.RoomTopic),
                    canSetAvatar = power.canOwnUserSendState(StateEventType.RoomAvatar),
                    dmUserId = dmUserId,
                    dmIdentity = identity,
                    bridge = bridge,
                    hasOwnName = !info.rawName.isNullOrBlank() || !info.canonicalAlias.isNullOrBlank(),
                )
            }
        }
    }

    /** Sets the room's push rule for [level] (All / Mentions / Off); Off is the same MUTE rule as Mute. */
    suspend fun setRoomNotifications(roomId: String, level: NotificationLevel) = withContext(Dispatchers.IO) {
        val settings = requireNotificationSettings()
        settings.setRoomNotificationMode(roomId, level.toMode())
        if (level == NotificationLevel.Off) MessageNotifier.cancel(appContext, roomId)
        _mutedRoomIds.value = if (level == NotificationLevel.Off) _mutedRoomIds.value + roomId else _mutedRoomIds.value - roomId
        roomDetailsCache.remove(roomId)
    }

    /** Invites [userId] into [roomId] (Details → Add people). */
    suspend fun inviteToRoom(roomId: String, userId: String) = withContext(Dispatchers.IO) {
        val invitee = requireMatrixUserId(userId)
        val room = requireClient().getRoom(roomId) ?: error(str(R.string.conversation_is_unavailable))
        room.use { it.inviteUserById(invitee) }
        roomDetailsCache.remove(roomId)
    }

    /** Renames a group (`m.room.name`); a blank name removes it so members' names show instead. */
    suspend fun renameRoom(roomId: String, name: String) = withContext(Dispatchers.IO) {
        val room = requireClient().getRoom(roomId) ?: error(str(R.string.conversation_is_unavailable))
        room.use { it.setName(name.trim()) }
        roomDetailsCache.remove(roomId)
        refreshRoom(roomId)
    }

    suspend fun setRoomTopic(roomId: String, topic: String) = withContext(Dispatchers.IO) {
        val room = requireClient().getRoom(roomId) ?: error(str(R.string.conversation_is_unavailable))
        room.use { it.setTopic(topic.trim()) }
        roomDetailsCache.remove(roomId)
    }

    /** Uploads a picked photo as the group's avatar (`m.room.avatar`). */
    suspend fun setRoomAvatar(roomId: String, uri: Uri) = withContext(Dispatchers.IO) {
        val image = avatarJpeg(uri)
        val room = requireClient().getRoom(roomId) ?: error(str(R.string.conversation_is_unavailable))
        room.use {
            it.uploadAvatar(
                AVATAR_MIMETYPE,
                image.bytes,
                ImageInfo(image.height.toULong(), image.width.toULong(), AVATAR_MIMETYPE, image.bytes.size.toULong(), null, null, null, null),
            )
        }
        roomDetailsCache.remove(roomId)
        refreshRoom(roomId)
    }

    /** The conversation with [userId] alone, the latest if there are several; one in the Trash comes back out of it. */
    suspend fun existingDirectRoom(userId: String): String? = withContext(Dispatchers.IO) {
        val listed = _joinedRooms.value.filter { it.dmUserId == userId && !it.replaced }.sortedWith(CHAT_WITH_ORDER)
        val trashed = _trashed.value.keys
        val existing = (listed.firstOrNull { it.id !in trashed } ?: listed.firstOrNull())?.id ?: requireClient().getDmRoom(userId)?.use { it.id() }
        if (existing != null && existing in trashed) restoreFromTrash(listOf(existing))
        existing
    }

    /** The DM with [userId]: the one there is, or else a new, encrypted one. */
    suspend fun directRoomWith(userId: String): String = existingDirectRoom(userId) ?: createEncryptedDirectRoom(userId)

    /**
     * Who is in [roomId], as far as this phone knows. With [ask] the homeserver is asked for the members of a smaller
     * room that the phone doesn't have all of yet; empty for a bigger one, or when that fails.
     */
    internal suspend fun peopleInRoom(roomId: String, ask: Boolean): List<MetPerson> = withContext(Dispatchers.IO) {
        try {
            requireClient().getRoom(roomId)?.use { room ->
                if (ask && room.roomInfo().activeMembersCount > PEOPLE_ASKED_FOR) return@use emptyList()
                (if (ask) room.members() else room.membersNoSync()).use { it.nextChunk(PEOPLE_PER_ROOM) }.orEmpty()
                    .filter { it.membership == MembershipState.Join || it.membership == MembershipState.Invite }
                    .map { MetPerson(it.userId, BridgedContacts.name(it.userId, it.displayName), BridgedContacts.picture(it.userId, it.avatarUrl)) }
            }.orEmpty()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.i(TAG, "Members of $roomId unavailable: ${error.message}")
            emptyList()
        }
    }

    /** Asks the homeserver's directory for people whose name or ID has [typed] in it. */
    internal suspend fun searchPeople(typed: String, limit: Int): List<MetPerson> = withContext(Dispatchers.IO) {
        requireClient().searchUsers(typed, limit.toULong()).results.map { MetPerson(it.userId, it.displayName, it.avatarUrl) }
    }

    /** Re-reads this account's display name and avatar from the homeserver. */
    suspend fun refreshOwnProfile(): OwnProfile = withContext(Dispatchers.IO) {
        val sdk = requireClient()
        val profile = sdk.getProfile(sdk.userId())
        OwnProfile(profile.displayName, profile.avatarUrl).also { keepOwnProfile(sdk, it) }
    }

    /** Also for the list of accounts, which shows name and picture before the session is open. */
    private fun keepOwnProfile(sdk: Client, profile: OwnProfile) {
        if (client !== sdk) return
        _ownProfile.value = profile
        AccountRegistry.get(appContext).setProfile(accountId, profile.displayName, profile.avatarUrl)
    }

    /** Sets this account's display name (it also updates the account's membership in every room). */
    suspend fun setDisplayName(name: String) = withContext(Dispatchers.IO) {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { str(R.string.enter_a_name) }
        requireClient().setDisplayName(trimmed)
        _ownProfile.value = (_ownProfile.value ?: OwnProfile(null, null)).copy(displayName = trimmed)
        refreshOwnProfile()
    }

    suspend fun setProfileAvatar(uri: Uri) = withContext(Dispatchers.IO) {
        val image = avatarJpeg(uri)
        requireClient().uploadAvatar(AVATAR_MIMETYPE, image.bytes)
        refreshOwnProfile()
    }

    suspend fun removeProfileAvatar() = withContext(Dispatchers.IO) {
        requireClient().removeAvatar()
        _ownProfile.value = _ownProfile.value?.copy(avatarUrl = null)
        refreshOwnProfile()
    }

    private class AvatarImage(val bytes: ByteArray, val width: Int, val height: Int)

    /** A picked photo scaled to at most [AVATAR_PX] and re-encoded as JPEG for upload. */
    private fun avatarJpeg(uri: Uri): AvatarImage {
        val resolver = appContext.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: error(str(R.string.the_photo_could_not_be_read))
        check(bounds.outWidth > 0 && bounds.outHeight > 0) { str(R.string.that_file_isnt_a_photo) }
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, AVATAR_PX) }
        val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: error(str(R.string.the_photo_could_not_be_read))
        val scale = minOf(1f, AVATAR_PX.toFloat() / maxOf(decoded.width, decoded.height))
        val bitmap = if (scale < 1f) {
            Bitmap.createScaledBitmap(decoded, (decoded.width * scale).toInt(), (decoded.height * scale).toInt(), true).also { decoded.recycle() }
        } else decoded
        try {
            val out = java.io.ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)) { str(R.string.the_photo_could_not_be_prepared) }
            return AvatarImage(out.toByteArray(), bitmap.width, bitmap.height)
        } finally {
            bitmap.recycle()
        }
    }

    /** This account's sessions (devices) from the homeserver, this one first, then most recently active. */
    suspend fun devices(): List<SessionDevice> = withContext(Dispatchers.IO) {
        val current = requireClient().deviceId()
        val sessions = loadDevices(current)
        val own = sessions.firstOrNull { it.current }
        if (own == null || own.name != null) return@withContext sessions
        // Signing in on the server's own page leaves this session without a name.
        try {
            val (code, text) = clientApi("PUT", "/_matrix/client/v3/devices/${encodePath(current)}", org.json.JSONObject().put("display_name", ownDeviceName).toString())
            if (code !in 200..299) android.util.Log.w(TAG, "This session could not be named: ${apiError(text) ?: code}")
        } catch (error: java.io.IOException) {
            android.util.Log.w(TAG, "This session could not be named", error)
        }
        sessions.map { if (it.current) it.copy(name = ownDeviceName) else it }
    }

    /** The page about this account's sessions on servers that keep accounts elsewhere (OAuth). */
    internal suspend fun devicesPage(): String? = withContext(Dispatchers.IO) {
        requireClient().takeIf { it.session().oauthData != null }?.accountUrl(AccountManagementAction.DevicesList)
    }

    /** What other apps call this device. */
    private val ownDeviceName = "Samtal on ${android.os.Build.MODEL}"

    private fun loadDevices(current: String): List<SessionDevice> {
        val (code, text) = clientApi("GET", "/_matrix/client/v3/devices", null)
        check(code in 200..299) { apiError(text) ?: str(R.string.your_sessions_couldnt_be_loaded) }
        val list = org.json.JSONObject(text).optJSONArray("devices") ?: org.json.JSONArray()
        return List(list.length()) { index ->
            val device = list.getJSONObject(index)
            val id = device.getString("device_id")
            SessionDevice(
                id = id,
                name = device.optString("display_name").takeIf { it.isNotBlank() && !device.isNull("display_name") },
                lastSeenMillis = device.optLong("last_seen_ts").takeIf { it > 0 },
                lastSeenIp = device.optString("last_seen_ip").takeIf { it.isNotBlank() && !device.isNull("last_seen_ip") },
                current = id == current,
            )
        }.sortedWith(compareBy<SessionDevice>({ !it.current }, { -(it.lastSeenMillis ?: 0L) }))
    }

    /**
     * Signs another session out (`POST /delete_devices`). The homeserver asks to confirm it's you: with [password]
     * (and the [session] it handed out) for password accounts, or in a browser for others, after which the call is
     * repeated with just the [session]. Accounts on an OAuth (MAS) server delete sessions on the account page.
     */
    suspend fun signOutDevice(deviceId: String, password: String? = null, session: String? = null): DeviceSignOut = withContext(Dispatchers.IO) {
        val sdk = requireClient()
        check(deviceId != sdk.deviceId()) { str(R.string.use_sign_out_to_sign_this_device) }
        if (sdk.session().oauthData != null) {
            val url = sdk.accountUrl(AccountManagementAction.DeviceDelete(deviceId)) ?: error(str(R.string.your_account_page_isnt_available))
            return@withContext DeviceSignOut.Browser(url, session = null)
        }
        val body = org.json.JSONObject().put("devices", org.json.JSONArray().put(deviceId))
        if (session != null) {
            val auth = org.json.JSONObject().put("session", session)
            if (password != null) {
                auth.put("type", AUTH_PASSWORD)
                    .put("identifier", org.json.JSONObject().put("type", "m.id.user").put("user", sdk.userId()))
                    .put("password", password)
            }
            body.put("auth", auth)
        }
        val (code, text) = clientApi("POST", "/_matrix/client/v3/delete_devices", body.toString())
        if (code in 200..299) return@withContext DeviceSignOut.Done
        val json = runCatching { org.json.JSONObject(text) }.getOrNull()
        val authSession = json?.optString("session")?.takeIf { it.isNotBlank() }
        if (code != 401 || json == null || authSession == null) error(apiError(text) ?: str(R.string.this_session_couldnt_be_signed_out))
        val flows = json.optJSONArray("flows") ?: org.json.JSONArray()
        val stages = List(flows.length()) { index ->
            val stageList = flows.getJSONObject(index).optJSONArray("stages") ?: org.json.JSONArray()
            List(stageList.length()) { stageList.getString(it) }
        }
        when {
            stages.any { it == listOf(AUTH_PASSWORD) } ->
                DeviceSignOut.Password(authSession, wrongPassword = password != null && json.has("errcode"))
            stages.firstOrNull()?.firstOrNull() != null -> {
                val stage = stages.first().first()
                val base = sdk.session().homeserverUrl.trimEnd('/')
                DeviceSignOut.Browser("$base/_matrix/client/v3/auth/${encodePath(stage)}/fallback/web?session=${encodePath(authSession)}", authSession)
            }
            else -> error(apiError(text) ?: str(R.string.your_homeserver_didnt_say_how_to_confirm))
        }
    }

    /** What the bridge's [botId] last reported in [roomId], from the newest reports; null when they can't be had. */
    internal suspend fun sendStatuses(roomId: String, botId: String): Map<String, SendStatusReport>? = withContext(Dispatchers.IO) {
        try {
            val filter = org.json.JSONObject().put("types", org.json.JSONArray().put(SEND_STATUS_TYPE)).put("senders", org.json.JSONArray().put(botId))
            val (code, text) = clientApi("GET", "/_matrix/client/v3/rooms/${encodePath(roomId)}/messages?dir=b&limit=100&filter=${encodePath(filter.toString())}", null)
            if (code !in 200..299) null else org.json.JSONObject(text).optJSONArray("chunk")?.let { parseSendStatuses(it, botId) }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.i(TAG, "Send statuses are unavailable: ${error.message}")
            null
        }
    }

    /** What the bridges said about messages, by room; kept while the account is open, as encrypted notes can't be asked for again. */
    private val bridgeNotes = java.util.concurrent.ConcurrentHashMap<String, MutableStateFlow<BridgeNotes>>()

    /**
     * Which rooms' notes are being fetched, or have been fetched by a collector still open, by
     * room and bridge bot ([FetchedOnce]): overlapping collectors of one conversation — a window
     * reopening it while another still holds it, an effect restarting over its predecessor — each
     * fetched the last hundred events and parsed them, only to re-merge notes already kept above.
     * One of them fetches now; the rest are sent the kept notes at once and subscribe live, as
     * every collector still does. The claim is released when the fetching collector leaves, not
     * kept for the session: a note that arrives while the conversation is closed is heard by no
     * subscription, and the fetch on the next entry is the only thing that catches it, so that
     * fetch must still happen. A fetch that fails releases its claim at once, so the next
     * collector tries again.
     */
    private val bridgeNotesFetched = FetchedOnce<Pair<String, String>>()

    private fun notesOf(roomId: String) = bridgeNotes.getOrPut(roomId) { MutableStateFlow(BridgeNotes()) }

    /** Follows what the bridge with [botId] says about its messages in [roomId]: what it said lately, then what comes in. */
    internal fun bridgeNotes(roomId: String, botId: String): Flow<BridgeNotes> = channelFlow {
        val notes = notesOf(roomId)
        launch { notes.collect { send(it) } }
        val handles = ArrayList<TaskHandle>()
        val fetchKey = roomId to botId
        val fetching = bridgeNotesFetched.claim(fetchKey)
        var fetched = false
        try {
            openRoom(roomId).use { room ->
                for (type in listOf(TRANSCRIPTION, VIEW_LIMITED)) handles += room.subscribeToMessageLikeEvents(
                    uniffi.ruma_events.messageLikeEventTypeFromString(type),
                    object : org.matrix.rustcomponents.sdk.RoomMessageLikeEventsListener {
                        override fun onEvent(event: org.matrix.rustcomponents.sdk.RoomMessageLikeEvent) {
                            val content = runCatching { org.json.JSONObject(event.contentJson) }.getOrNull() ?: return
                            notes.update { it + parseBridgeNote(type, event.sender, content, botId) }
                        }
                    },
                )
                if (fetching) {
                    // Encrypted ones aren't among these: the homeserver doesn't know what they are.
                    val filter = org.json.JSONObject().put("types", org.json.JSONArray(listOf(TRANSCRIPTION, VIEW_LIMITED)))
                    val (code, text) = clientApi("GET", "/_matrix/client/v3/rooms/${encodePath(roomId)}/messages?dir=b&limit=100&filter=${encodePath(filter.toString())}", null)
                    if (code in 200..299) {
                        org.json.JSONObject(text).optJSONArray("chunk")?.let { events -> notes.update { it + parseBridgeNotes(events, botId) } }
                        fetched = true
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            handles.forEach { it.cancel(); it.close() }
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.i(TAG, "The bridge's notes are unavailable: ${error.message}")
        } finally {
            // A failed or interrupted fetch is asked for again by the next collector, as it was
            // when every collector fetched. One that landed holds its claim until this collector
            // leaves (below), so overlapping collectors don't fetch the same history again.
            if (fetching && !fetched) bridgeNotesFetched.release(fetchKey)
        }
        awaitClose {
            handles.forEach { it.cancel(); it.close() }
            // The next entry fetches again: notes that arrived while nobody was subscribed are
            // only in the history that fetch reads. See [bridgeNotesFetched].
            if (fetching && fetched) bridgeNotesFetched.release(fetchKey)
        }
    }.flowOn(Dispatchers.IO)

    private val bridgeRequests = BeeperBridgeRequests(::clientApi) { askBeeperForBridges(requireClient().session().accessToken) }

    /** The bridges this account can write to a phone number through: only a Beeper account's. Throws when they can't be had. */
    internal suspend fun phoneChatBridges(): List<PhoneBridge> = withContext(Dispatchers.IO) {
        if (!beeperAccount) return@withContext emptyList()
        phoneBridges(askBeeperForBridges(requireClient().session().accessToken))
    }

    /** Whether the signed-in account is Beeper's, whose bridges can be listed. Read while drawing; see [beeperAccount]. */
    internal val isBeeperAccount: Boolean get() = beeperAccount

    /** How this Beeper account's bridges are connected. Throws when the list of them can't be had. */
    internal suspend fun bridgeStatuses(): List<BridgeStatus> = withContext(Dispatchers.IO) { bridgeRequests.statuses(requireClient().userId()) }

    /** Has [bridge] open the chat with [number]; see [awaitPhoneChat] for what the second value says. */
    internal suspend fun startPhoneChat(bridge: PhoneBridge, number: String): Pair<PhoneChat, Boolean> {
        val sdk = requireClient()
        return awaitPhoneChat(
            repositoryScope,
            create = { bridgeRequests.startChat(bridge, sdk.userId(), number) },
            isThere = { roomId -> joinedRooms.value.any { it.id == roomId } },
            joinIfInvited = { roomId -> if (sdk.getRoom(roomId)?.use { it.membership() == Membership.INVITED } == true) acceptRequest(roomId) },
            onArrival = { roomId -> if (roomId in _trashed.value) restoreFromTrash(listOf(roomId)) },
            signedIn = { client === sdk },
        )
    }

    /** What the bridge of [roomId] can be asked to do; null where there is none to believe. Only Beeper passes requests on to it. */
    internal fun bridgeActions(roomId: String, bridge: BridgedNetwork?): BridgeActions? {
        val botId = bridge?.trustedBot ?: return null
        if (!beeperAccount) return BridgeActions(bridge.name)
        return BridgeActions(
            network = bridge.name,
            view = { message -> message.viewOnce?.let { bridgeRequests.view(botId, requireClient().userId(), bridge.login, message.id, it.limit.raw) } },
            viewed = { message ->
                val left = message.viewsLeft ?: message.viewOnce?.limit?.times ?: 1
                notesOf(roomId).update { it + BridgeNotes(viewsLeft = mapOf(message.id to (left - 1).coerceAtLeast(0))) }
            },
            fetch = { message -> message.unfetched?.let { bridgeRequests.resolve(botId, requireClient().userId(), bridge.login, message.id, it.raw) } },
        )
    }

    /**
     * A client-server API call with this session's access token; returns the status code and body. The answer is read
     * to its end and the connection left open for the next call: disconnecting instead made every call — the marks
     * asked for each minute, and every label put on or taken off — pay for a new connection and its handshake.
     */
    private fun clientApi(method: String, path: String, body: String?): Pair<Int, String> {
        val session = requireClient().session()
        val connection = java.net.URL(session.homeserverUrl.trimEnd('/') + path).openConnection() as java.net.HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 20_000
            connection.readTimeout = 20_000
            connection.setRequestProperty("Authorization", "Bearer ${session.accessToken}")
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            if (stream == null) connection.disconnect()
            return code to (stream?.bufferedReader()?.use { it.readText() }.orEmpty())
        } catch (error: Throwable) {
            connection.disconnect()
            throw error
        }
    }

    /** A GET whose body is read as it arrives; the caller closes the reader. */
    private fun clientStream(path: String): Pair<Int, java.io.Reader> {
        val session = requireClient().session()
        val connection = java.net.URL(session.homeserverUrl.trimEnd('/') + path).openConnection() as java.net.HttpURLConnection
        try {
            connection.connectTimeout = 20_000
            connection.readTimeout = LARGE_ANSWER_TIMEOUT_MS
            connection.setRequestProperty("Authorization", "Bearer ${session.accessToken}")
            val code = connection.responseCode
            val stream = (if (code in 200..299) connection.inputStream else connection.errorStream) ?: "".byteInputStream()
            // Closing the reader is enough: read to its end, the connection serves the next call too.
            return code to stream.bufferedReader()
        } catch (error: Throwable) {
            connection.disconnect()
            throw error
        }
    }

    private fun apiError(text: String): String? =
        runCatching { org.json.JSONObject(text).optString("error") }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun encodePath(value: String): String = java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    /**
     * AES-GCM key held by Android Keystore; it seals the SDK store key and the saved session. Loaded once and
     * kept ([wrappingKeyCache]) — the Keystore is asked again only after the cache is forgotten, on sign-out or
     * when the key proves invalid ([seal], [unseal]).
     */
    private fun wrappingKey(): javax.crypto.SecretKey = wrappingKeyCache.get {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        keyStore.getKey(storeKeyAlias(accountId), null) as? javax.crypto.SecretKey
            ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
                init(android.security.keystore.KeyGenParameterSpec.Builder(
                    storeKeyAlias(accountId),
                    android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT
                ).setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build())
                generateKey()
            }
    }

    /** Reads the drafts kept by an earlier run, once per session. */
    suspend fun loadDrafts() = withContext(Dispatchers.IO) {
        synchronized(_drafts) {
            if (draftsLoaded) return@withContext
            draftsLoaded = true
            _drafts.value = parseDrafts(loadSealed(KEY_DRAFTS)) + _drafts.value
        }
    }

    /** Keeps [text] as [roomId]'s draft; blank forgets it. */
    fun setDraft(roomId: String, text: String) {
        if (roomId.isBlank() || _drafts.value[roomId].orEmpty() == text) return
        synchronized(_drafts) {
            _drafts.value = if (text.isBlank()) _drafts.value - roomId else _drafts.value + (roomId to text)
            draftsWrite?.cancel()
            draftsWrite = repositoryScope.launch {
                delay(DRAFT_SAVE_MS)
                saveSealed(KEY_DRAFTS, org.json.JSONObject(_drafts.value).toString())
            }
        }
    }

    /**
     * One sealed value's own preferences file. They used to sit in the session's file ([prefs]) beside the
     * room marks — at thousands of conversations the largest thing kept, hundreds of kilobytes sealed — and
     * Android rewrites a whole preferences file on every change to it: keeping a draft, the widget's rows or
     * a thread's read state rewrote the session and the marks with it, hundreds of times the bytes of the
     * change itself, and opening the session at startup parsed all of it. Each value now rewrites only its
     * own file; sign-out deletes them with the session ([wipeLocalSession], [SEALED_NAMES]).
     */
    private fun sealedPrefs(name: String) = appContext.getSharedPreferences("sealed_$name", Context.MODE_PRIVATE)

    /**
     * Keeps [text] encrypted in its own file, which sign-out deletes with the session. Nothing is kept without a
     * session, and nothing is sealed or rewritten when [text] is what was last kept ([sealedTexts]) — the widget
     * asks as often as once a second through a burst, mostly with the rows it asked with last time. An older
     * build's copy in the session's file is still moved out and removed even then, so it cannot linger.
     */
    internal fun saveSealed(name: String, text: String) {
        if (client == null) return
        val hash = sealedTexts.hash(text)
        if (sealedTexts.unchanged(name, hash) && !prefs().contains("sealed_$name")) return
        val sealed = seal(text.toByteArray(Charsets.UTF_8))
        synchronized(sealedLock) {
            // Asked again under the lock sign-out clears under: a save that was sealing while the account
            // signed out must not write its value back into a file sign-out has just emptied.
            if (client == null) return
            // And again for the same text: another save of it may have landed while this one was sealing.
            if (sealedTexts.unchanged(name, hash) && !prefs().contains("sealed_$name")) return
            val edit = sealedPrefs(name).edit().putString(KEY_SEALED, sealed)
            if (prefs().contains("sealed_$name")) {
                // Where an older build kept it, in the session's file: gone once it lives in its own, and
                // only once the new copy is on disk, so a death between the two cannot lose the value.
                if (edit.commit()) {
                    prefs().edit().remove("sealed_$name").apply()
                    sealedTexts.remember(name, hash)
                }
            } else {
                edit.apply()
                sealedTexts.remember(name, hash)
            }
        }
    }

    internal fun loadSealed(name: String): String? {
        val sealed = synchronized(sealedLock) { sealedValue(sealedPrefs(name), prefs(), name) }
        return sealed?.let { runCatching { unseal(it).toString(Charsets.UTF_8) }.getOrNull() }
    }

    /** Encrypts with the Keystore key; the result is Base64 of IV followed by ciphertext. */
    private fun seal(plain: ByteArray): String = try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, wrappingKey())
        Base64.encodeToString(cipher.iv + cipher.doFinal(plain), Base64.NO_WRAP)
    } catch (invalid: java.security.InvalidKeyException) {
        // The cached key is gone or invalidated (deleted under it, a lock-screen change): forget it, so the
        // next ask loads or makes the Keystore's current key instead of failing on this handle for good.
        wrappingKeyCache.clear()
        throw invalid
    }

    private fun unseal(sealed: String): ByteArray {
        val packed = Base64.decode(sealed, Base64.NO_WRAP)
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, wrappingKey(), GCMParameterSpec(128, packed.copyOfRange(0, 12)))
                doFinal(packed, 12, packed.size - 12)
            }
        } catch (invalid: java.security.InvalidKeyException) {
            wrappingKeyCache.clear()
            throw invalid
        }
    }

    private fun storeKey(): ByteArray {
        prefs().getString(KEY_STORE_KEY, null)?.let { return unseal(it) }
        val raw = ByteArray(32).also(java.security.SecureRandom()::nextBytes)
        check(prefs().edit().putString(KEY_STORE_KEY, seal(raw)).commit())
        return raw
    }

    companion object {
        internal const val STICKER_EVENT_TYPE = "m.sticker"
        internal const val USER_EMOTES_TYPE = "im.ponies.user_emotes"
        internal const val ROOM_EMOTES_TYPE = "im.ponies.room_emotes"
        internal const val EMOTE_ROOMS_TYPE = "im.ponies.emote_rooms"
        internal const val USER_PACK_ID = "user"
        private const val MAX_STICKER_BYTES = 4_000_000L
        /** Room-pack state reads at once when the panel loads: parallel, without opening a connection per pack. */
        private const val IMAGE_PACK_REQUESTS_AT_ONCE = 8
        /** Shared files prepared and uploaded together: preparation overlaps the upload, without twenty decoded photos at once. */
        private const val SHARED_SENDS_AT_ONCE = 3
        internal const val PREFS = "matrix_session_locator"
        private const val KEY_STORE_KEY = "sdk_store_key"
        internal const val KEY_SESSION = "sdk_session"
        private const val KEY_DRAFTS = "drafts"
        private const val KEY_THREADS = "unread_threads"
        private const val KEY_ROOM_MARKS = "room_marks"
        private const val KEY_CONTACT_NAMES = "contact_names"
        private const val BACKUP_SECRET = "m.megolm_backup.v1"
        /** Long enough that a start or a burst of changes is over. */
        private const val CONTACT_NAMES_AFTER_MS = 60_000L

        /** Every sealed value there is, so sign-out can delete each one's file; the widget's name is its own. */
        internal val SEALED_NAMES = listOf(KEY_DRAFTS, KEY_THREADS, KEY_ROOM_MARKS, KEY_CONTACT_NAMES, "widget")
        private const val DRAFT_SAVE_MS = 500L
        private const val TAG = "MatrixRepository"
        private const val THUMBNAIL_PX = 800
        private const val REQUESTS_SHOWN = 100u
        private const val OLDER_PAGES = 5
        /** Older messages asked for at once: a page and a half of scrolling, so the spinner shows half as often. */
        private const val OLDER_PAGE = 50
        private const val RING_HISTORY_MS = 8_000L
        private const val OLDER_SETTLE_MS = 300L
        /** More than a conversation with one person has in it. */
        private val CONTACT_MEMBERS = 20u
        private const val SYNCED_SETTLE_MS = 1_500L
        private const val SYNCED_AT_ONCE = 50
        /** Well below the 500 changes the SDK holds: a conversation may bring more than one. */
        private const val LATEST_EVENTS_AT_ONCE = 200
        /**
         * How recently the main classic sync must have brought an answer in for [RoomMarkStore] to ask over the
         * classic sync itself: its long poll is 30 s, so this leaves room to take an answer in, and no more.
         */
        private const val MAIN_SYNC_FRESH_MS = 45_000L
        private val NEWEST_SEARCHES_MS = listOf(3_000L, 30_000L)
        private const val NEWEST_AT_ONCE = 4
        private const val NEWEST_READ_MS = 5_000L
        /** A homeserver puts a first classic sync of hundreds of conversations together for minutes. */
        private const val LARGE_ANSWER_TIMEOUT_MS = 300_000
        /**
         * Conversations handed out at a time. The SDK syncs its own growing window regardless; this only bounds what
         * the list is shown, so a small page bought nothing and cost a showing of the whole list per page.
         */
        private const val ROOM_LIST_PAGE = 200
        /** How long the list may stop growing, while more is expected, before it stops saying so. */
        private const val LIST_SETTLE_MS = 2_500L
        /** Sync running this long with nothing handed over: the list is empty, or its diff was lost. */
        private const val LIST_LOADING_SETTLE_MS = 10_000L
        /** For tests: [ClassicSync] with servers that don't need it. */
        @Volatile internal var classicSyncEverywhere = false
        /** A read receipt held while more messages arrive: sent after this long without another… */
        private const val RECEIPT_QUIET_MS = 1_500L
        /** …and never held longer than this, however busy the conversation stays. */
        private const val RECEIPT_MAX_WAIT_MS = 5_000L
        /** A repeated "typing" is handed to the SDK again after this long, to renew the notice before it lapses. */
        private const val TYPING_REFRESH_MS = 10_000L
        /** New chat asks for the members of rooms up to this size. */
        private const val PEOPLE_ASKED_FOR = 100uL
        private const val PEOPLE_PER_ROOM = 500u
        private const val MORE_ROOMS_MS = 2_000L
        internal const val STORE_DIR = "matrix"
        internal const val STORE_DATA_DIR = "data"
        private const val STORE_CACHE_DIR = "store-cache"
        internal const val STORE_SEARCH_DIR = "search-index"
        internal const val LEGACY_UNENCRYPTED_STORE_DIR = "crypto-store"
        internal const val STORE_KEY_ALIAS = "send.matrix.store-key"
        private const val DM_IDENTITY_CACHE_MS = 10 * 60_000L
        private const val VERIFICATION_HELPERS_CACHE_MS = 60_000L
        // Expiry alone never evicts an answer nobody asks for again, so both caches are also
        // bounded by count, stalest first out, as bridge identifiers already were.
        private const val DM_IDENTITIES_CACHED = 512
        private const val VERIFICATION_HELPERS_CACHED = 128
        /** How long a room's details are kept for a reopen or a retyped @; see [roomDetails]. */
        private const val ROOM_DETAILS_CACHE_MS = 60_000L
        /** Rooms whose details are kept at once; a big room's people list is the memory this bounds. */
        private const val ROOM_DETAILS_CACHED_ROOMS = 4
        /** Members read from the SDK at a time for details; see [loadRoomDetails]. */
        private const val DETAILS_MEMBER_CHUNK = 1_000u
        /** How long a bridge identifier is kept after the tap that asked for it. */
        private const val BRIDGE_IDENTIFIER_CACHE_MS = 10 * 60_000L
        private const val BRIDGE_IDENTIFIERS_CACHED = 128
        private const val REPLY_SEND_TIMEOUT_MS = 30_000L
        /** Extra wait per attachment of a scheduled message (upload and send). */
        private const val ATTACHMENT_SEND_TIMEOUT_MS = 120_000L
        /** Pusher app ID registered with the homeserver for this app's UnifiedPush endpoint. */
        const val PUSHER_APP_ID = "io.github.hanthor.samtal"
        const val VOICE_MIMETYPE = "audio/ogg"
        /** Global account data holding this account's starred messages: `{"rooms": {roomId: [eventId, …]}}`. */
        const val STARRED_EVENT_TYPE = "dev.send.starred"
        const val TRASH_EVENT_TYPE = "dev.send.trash"
        /** `{"rooms": {roomId: {"theme": name, "snoozed_until": ms | "snoozed": true, "hidden_until": ms, …}}}`: "snoozed" is the timed mute, "hidden" the [Snooze]. */
        const val CHAT_SETTINGS_EVENT_TYPE = "dev.send.chats"
        private const val CHAT_SETTINGS_FRESH_MS = 30_000L
        private const val SENDER_NAME_TIMEOUT_MS = 2_000L
        /** How long a conversation stays in the Trash before it is deleted for good (Messages: 30 days). */
        const val TRASH_RETENTION_MS = 30L * 24 * 60 * 60 * 1000
        private const val AVATAR_MIMETYPE = "image/jpeg"
        /** Longest edge of uploaded avatars. */
        private const val AVATAR_PX = 1024
        private const val AUTH_PASSWORD = "m.login.password"
        private const val STARRED_ECHO_MS = 60_000L
        private const val PENDING_ROOM_FLAGS_MS = 60_000L

        /** The search index's password, derived from the store key so that neither reveals the other's use. */
        internal fun searchIndexPassword(storeKey: ByteArray): String {
            val mac = javax.crypto.Mac.getInstance("HmacSHA256").apply { init(javax.crypto.spec.SecretKeySpec(storeKey, "HmacSHA256")) }
            return mac.doFinal("send.matrix.search-index".toByteArray()).joinToString("") { "%02x".format(it) }
        }

        private fun now(): Long = android.os.SystemClock.elapsedRealtime()

        internal fun parseDrafts(json: String?): Map<String, String> = runCatching {
            val drafts = org.json.JSONObject(json ?: return emptyMap())
            drafts.keys().asSequence().associateWith { drafts.getString(it) }
        }.getOrDefault(emptyMap())

        internal fun parseStarred(json: String?): Map<String, List<String>> {
            if (json.isNullOrBlank()) return emptyMap()
            val root = runCatching { org.json.JSONObject(json) }.getOrNull() ?: return emptyMap()
            // Content as stored; tolerate a full event (`{"type": …, "content": …}`) as well.
            val content = root.optJSONObject("content")?.takeIf { root.has("type") } ?: root
            val rooms = content.optJSONObject("rooms") ?: return emptyMap()
            return buildMap {
                for (roomId in rooms.keys()) {
                    val events = rooms.optJSONArray(roomId) ?: continue
                    val ids = (0 until events.length()).mapNotNull { index -> events.optString(index).takeIf { it.startsWith("$") } }.distinct()
                    if (ids.isNotEmpty()) put(roomId, ids)
                }
            }
        }

        internal fun starredJson(starred: Map<String, List<String>>): String {
            val rooms = org.json.JSONObject()
            for ((roomId, ids) in starred) rooms.put(roomId, org.json.JSONArray(ids))
            return org.json.JSONObject().put("rooms", rooms).toString()
        }
        private val instances = PerAccount { MatrixRepository(it, it.accountId) }

        /** The account [context] stands for: the active one, unless it is an account's own or a window showing another. */
        fun get(context: Context): MatrixRepository = forAccount(context, context.accountId())

        internal fun forAccount(context: Context, accountId: String): MatrixRepository = instances.get(AccountContext(context, accountId))

        /** Every account on this device, the one that has been here longest first. */
        internal fun accountRepositories(context: Context): List<MatrixRepository> =
            AccountRegistry.get(context).state.value.accounts.map { forAccount(context, it.id) }

        /**
         * Forgets [accountId]'s sealed caches on the instance already made for it, if any ([forgetSealedCaches]):
         * a wipe from outside the instance ([wipeAccount]) must not leave its cached key or last-kept hashes
         * behind, and must not make an instance just to forget them.
         */
        internal fun forgetSealedCaches(accountId: String) {
            instances.made().firstOrNull { it.accountId == accountId }?.forgetSealedCaches()
        }
    }
}

/**
 * Power levels for new groups: Synapse's `private_chat` defaults, plus MatrixRTC call memberships open to every
 * member so anyone can start or join the group's call. The override's `events` replaces the default map, so
 * the defaults are repeated.
 */
private val GROUP_POWER_LEVELS = PowerLevels(
    usersDefault = null,
    eventsDefault = null,
    stateDefault = null,
    ban = null,
    kick = null,
    redact = null,
    invite = null,
    notifications = null,
    users = emptyMap(),
    events = mapOf(
        "m.room.name" to 50,
        "m.room.power_levels" to 100,
        "m.room.history_visibility" to 100,
        "m.room.canonical_alias" to 50,
        "m.room.avatar" to 50,
        "m.room.tombstone" to 100,
        "m.room.server_acl" to 100,
        "m.room.encryption" to 100,
        "org.matrix.msc3401.call.member" to 0,
        "m.call.member" to 0,
        // Everyone can share their live location; the event is the sender's own.
        "org.matrix.msc3672.beacon_info" to 0,
        "m.beacon_info" to 0,
    ),
)

/**
 * How long signing out waits for key backup to settle: the usual brief grace, or no limit while a recovery
 * setup's background upload is still going, when this device may hold the only copies of the keys.
 */
internal fun backupWaitTimeoutMs(backgroundUploadGoing: Boolean): Long? =
    if (backgroundUploadGoing) null else BACKUP_UPLOAD_TIMEOUT_MS

private const val BACKUP_UPLOAD_TIMEOUT_MS = 30_000L

/**
 * Answers kept for [ttlMs] from when they were put, by key, with the clock passed in. For answers that cost
 * a homeserver round trip, are only shown rather than trusted, and go stale slowly; [clear] and [remove]
 * are for the changes that must not wait for the expiry.
 */
internal class ExpiringCache<K, V>(private val ttlMs: Long, private val maxEntries: Int = Int.MAX_VALUE) {
    private val kept = LinkedHashMap<K, Pair<Long, V>>()

    @Synchronized fun get(key: K, nowMs: Long): V? {
        val (putMs, value) = kept[key] ?: return null
        if (nowMs - putMs >= ttlMs) {
            kept.remove(key)
            return null
        }
        // Most recently used last, so the cap drops the stalest entry rather than a busy one.
        kept.remove(key)
        kept[key] = putMs to value
        return value
    }

    @Synchronized fun put(key: K, value: V, nowMs: Long) {
        kept.remove(key)
        kept[key] = nowMs to value
        while (kept.size > maxEntries) kept.remove(kept.keys.first())
    }

    @Synchronized fun remove(key: K) {
        kept.remove(key)
    }

    @Synchronized fun clear() = kept.clear()
}

/**
 * A few rooms' [RoomDetails], kept for [ttlMs] and only served while the room's [MatrixRoom.detailsKey] is
 * still the one they were read under — who is in the room and what it is called, as the conversation list
 * last said. [remove] and [clear] are for this device's own changes, which the key may not cover (topic,
 * notification level); they also move the generation on, so a read that was already under way when the
 * change landed cannot put the answer from before it back. The clock is passed in, as in [ExpiringCache].
 */
internal class RoomDetailsCache(private val ttlMs: Long, private val maxRooms: Int) {
    private class Kept(val key: List<Any?>, val putMs: Long, val details: RoomDetails)

    private val kept = LinkedHashMap<String, Kept>()
    private var generation = 0L

    @Synchronized fun generation(): Long = generation

    @Synchronized fun get(roomId: String, key: List<Any?>, nowMs: Long): RoomDetails? {
        val entry = kept[roomId] ?: return null
        if (entry.key != key || nowMs - entry.putMs >= ttlMs) {
            kept.remove(roomId)
            return null
        }
        kept.remove(roomId)
        kept[roomId] = entry
        return entry.details
    }

    /** Keeps [details] unless something was dropped while they were being read ([generation] has moved). */
    @Synchronized fun put(roomId: String, key: List<Any?>, details: RoomDetails, nowMs: Long, generation: Long) {
        if (generation != this.generation) return
        kept.remove(roomId)
        kept[roomId] = Kept(key, nowMs, details)
        while (kept.size > maxRooms) kept.remove(kept.keys.first())
    }

    @Synchronized fun remove(roomId: String) {
        kept.remove(roomId)
        generation++
    }

    @Synchronized fun clear() {
        kept.clear()
        generation++
    }
}

/**
 * A client's user ID, asked once per client and kept with the client it came from, by identity: a new client
 * (another account, a restored session) is asked again, and an ask that fails — a client being closed — is
 * not kept, so the next ask tries again rather than remembering no answer for a client that may yet answer.
 * Two threads asking at once may both ask; they get the same answer, and either may be the one kept.
 */
internal class CachedClientUserId<K : Any> {
    @Volatile private var cached: Pair<K, String>? = null

    fun of(client: K, ask: () -> String?): String? {
        cached?.takeIf { it.first === client }?.let { return it.second }
        val userId = ask() ?: return null
        cached = client to userId
        return userId
    }
}

/**
 * An account's Keystore wrapping key, loaded once and kept until forgotten. Every seal and unseal used to reload
 * the Keystore and ask it for the key — drafts, the widget's rows, the room marks and the thread reads, the
 * widget as often as once a second in a burst. Only the handle is kept; the key itself never leaves the
 * Keystore. Forgotten wherever the key is deleted (sign-out, a wipe from outside the instance) or proves
 * invalid, so the next ask loads or makes the Keystore's current key rather than sealing with a dead handle.
 * A load that fails is not kept, and concurrent first asks load once between them — two loads racing to make a
 * missing key could otherwise leave the loser's ciphertext sealed under a key the winner replaced.
 */
internal class CachedWrappingKey {
    @Volatile private var cached: javax.crypto.SecretKey? = null

    fun get(load: () -> javax.crypto.SecretKey): javax.crypto.SecretKey {
        cached?.let { return it }
        return synchronized(this) { cached ?: load().also { cached = it } }
    }

    fun clear() {
        synchronized(this) { cached = null }
    }
}

/**
 * What each sealed value was last kept as, by SHA-256 hash of its text — never the text itself, which for the
 * room marks is hundreds of kilobytes the process need not hold twice. Keeping the same text again (the
 * widget's rows through a burst, above all) then seals and rewrites nothing. Remembered only once a save has
 * landed, forgotten with the values on sign-out: remembered across a wipe, it would skip the next sign-in's
 * first save of the same text into the file the wipe emptied. A value read back is not remembered — the first
 * save after a start rewrites it once, as it always did, rather than risk remembering a text a wipe or a newer
 * save has since replaced.
 */
internal class SealedTexts {
    private val hashes = HashMap<String, ByteArray>()

    fun hash(text: String): ByteArray =
        java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))

    @Synchronized fun unchanged(name: String, hash: ByteArray): Boolean = hashes[name]?.contentEquals(hash) == true

    @Synchronized fun remember(name: String, hash: ByteArray) {
        hashes[name] = hash
    }

    @Synchronized fun clear() = hashes.clear()
}

/** The one key of a sealed value's own preferences file; see [MatrixRepository.saveSealed]. */
private const val KEY_SEALED = "value"

/**
 * The sealed [name] as kept: in its own file ([own]), or — from an older build — in the session's file
 * ([session]), from where it is moved to its own as it is read, so the session's file stops carrying it
 * (and being rewritten for it) from the first start on this build. The move is committed before the old
 * copy goes, so a death between the two leaves the old copy to move again rather than losing the value;
 * where both copies are there, the value's own file is the newer one and the session's stale copy goes.
 * The caller holds the lock saves and sign-out clear under.
 */
internal fun sealedValue(own: SharedPreferences, session: SharedPreferences, name: String): String? {
    val kept = own.getString(KEY_SEALED, null)
    val older = session.getString("sealed_$name", null)
    if (kept != null) {
        if (older != null) session.edit().remove("sealed_$name").apply()
        return kept
    }
    if (older == null) return null
    if (own.edit().putString(KEY_SEALED, older).commit()) session.edit().remove("sealed_$name").apply()
    return older
}

internal fun isMatrixUserId(value: String): Boolean =
    value.startsWith("@") && value.indexOf(':') > 1 && !value.any(Char::isWhitespace)

/** Text for a message in the conversation list and in notifications: media by kind, everything else by body. */
internal fun messageSummary(type: MessageType): String = when (type) {
    is MessageType.Image -> str(R.string.photo)
    is MessageType.Video -> str(R.string.video)
    is MessageType.Audio -> if (type.content.voice != null) str(R.string.voice_message) else str(R.string.audio)
    is MessageType.File -> type.content.filename
    is MessageType.Text, is MessageType.Emote, is MessageType.Notice -> type.preview(own = false)?.text.orEmpty()
    is MessageType.Location -> str(R.string.location)
    is MessageType.Gallery -> type.content.body.ifBlank { str(R.string.album) }
    is MessageType.Other -> type.body
}

/** Strips path separators and control characters so a remote/picked name is safe as a cache file name. */
internal fun safeFileName(name: String): String =
    name.substringAfterLast('/').filter { it >= ' ' && it != '\\' && it != ':' }.trim().trimStart('.').take(120).ifBlank { "attachment" }

/**
 * An avatar's bytes decoded about [sidePx] square. The homeserver's thumbnail is already about that size, so it
 * decodes whole (sample 1); the fallback above is the whole picture — a phone photo of 4000×3000 is 48 MB of
 * pixels decoded whole for a 52 dp circle, and about 0.2 MB sampled to list size. The longest edge stays at or
 * above [sidePx] and under twice it.
 */
internal fun decodeAvatar(bytes: ByteArray, sidePx: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, sidePx) }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
}

/** Largest power-of-two BitmapFactory sample size that keeps the longest edge at or above [targetPx]. */
/** The `mxc://` URL of a media source the homeserver holds in the clear; null for an encrypted or Beeper file. */
internal fun plainMediaUrl(sourceJson: String): String? =
    runCatching { org.json.JSONObject(sourceJson) }.getOrNull()
        ?.takeIf { !it.has("file") }
        ?.optString("url")?.takeIf { url ->
            // mxc://<server>/<media id>, both present and nothing a URL parser would have to guess at.
            url.startsWith("mxc://") && url.none { it.isWhitespace() || it.isISOControl() } &&
                url.removePrefix("mxc://").split('/').let { it.size >= 2 && it[0].isNotEmpty() && it[1].isNotEmpty() }
        }

private const val PREVIEW_THUMBNAIL_PX = 720uL

internal fun sampleSize(width: Int, height: Int, targetPx: Int): Int {
    var sample = 1
    while (maxOf(width, height) / (sample * 2) >= targetPx) sample *= 2
    return sample
}

private fun MutableList<LiveLocationShare>.applyUpdate(update: LiveLocationShareUpdate) {
    when (update) {
        is LiveLocationShareUpdate.Append -> addAll(update.values)
        is LiveLocationShareUpdate.Clear -> clear()
        is LiveLocationShareUpdate.Insert -> add(update.index.toInt().coerceIn(0, size), update.value)
        is LiveLocationShareUpdate.PopBack -> removeLastOrNull()
        is LiveLocationShareUpdate.PopFront -> removeFirstOrNull()
        is LiveLocationShareUpdate.PushBack -> add(update.value)
        is LiveLocationShareUpdate.PushFront -> add(0, update.value)
        is LiveLocationShareUpdate.Remove -> if (update.index.toInt() in indices) removeAt(update.index.toInt())
        is LiveLocationShareUpdate.Reset -> { clear(); addAll(update.values) }
        is LiveLocationShareUpdate.Set -> if (update.index.toInt() in indices) this[update.index.toInt()] = update.value
        is LiveLocationShareUpdate.Truncate -> while (size > update.length.toInt()) removeAt(lastIndex)
    }
}

/**
 * Whether the store's member list provably is the room's: the joined and invited counts it holds
 * match the room's own exactly, the room says somebody is joined (a count of none is "not known
 * yet", not an empty room), and sync is running to keep the store current. Only then may the
 * details page skip asking the homeserver for the members; any doubt asks as before.
 */
internal fun membersComplete(
    localJoined: Int,
    localInvited: Int,
    expectedJoined: ULong,
    expectedInvited: ULong,
    syncRunning: Boolean,
): Boolean = syncRunning &&
    expectedJoined > 0uL &&
    localJoined.toULong() == expectedJoined &&
    localInvited.toULong() == expectedInvited

/** Of the rows [shown], the ones still without a newest message that haven't been tried: a few at a time. */
internal fun roomsToBackfill(shown: List<String>, rooms: List<MatrixRoom>, tried: Set<String>): List<String> {
    val silent = rooms.filter { it.lastTimestampMillis == null }.mapTo(HashSet()) { it.id }
    return shown.filter { it in silent && it !in tried }.take(PREVIEW_BATCH)
}

private const val PREVIEW_BATCH = 10
private const val BACKFILLED_KEPT = 2_048
private const val PREVIEW_WAIT_MS = 1_500L
private val PREVIEW_EVENTS: UShort = 20u.toUShort()
