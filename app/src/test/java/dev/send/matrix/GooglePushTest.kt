package dev.send.matrix

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Looper
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import dev.send.matrix.notifications.GooglePush
import dev.send.matrix.notifications.NotificationsDialog
import dev.send.matrix.notifications.PushGateway
import dev.send.matrix.notifications.PushRegistration
import dev.send.matrix.notifications.PushStatus
import dev.send.matrix.notifications.automaticDistributor
import dev.send.matrix.notifications.notificationSummary
import dev.send.matrix.notifications.parsePushPayload
import dev.send.matrix.notifications.PushedEvent
import java.time.Duration
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.data.PublicKeySet
import org.unifiedpush.android.connector.keys.KeyManager
import org.unifiedpush.android.embedded_fcm_distributor.EmbeddedDistributorReceiver

/** Push through Google Play services: when it is offered and picked, and what it is registered with. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class GooglePushTest {
    @get:Rule val compose = createComposeRule()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val own = app.packageName
    private val before = GooglePush.gateway
    private val keysBefore = PushRegistration.keys

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        PushRegistration.keys = { Keys }
        GooglePush.gateway = PushGateway("https://push.example.org/_matrix/push/v1/notify", VAPID)
        silenceEmbeddedDistributor()
    }

    /**
     * The receiver answers from a coroutine that nothing can wait for, which would outlive the test and fail a later one.
     * The package manager still lists it, and [registrations] still has what it was asked.
     */
    private fun silenceEmbeddedDistributor() =
        shadowOf(app).registeredReceivers.map { it.broadcastReceiver }.filterIsInstance<EmbeddedDistributorReceiver>().forEach(app::unregisterReceiver)

    /** Robolectric has no Android keystore. */
    private object Keys : KeyManager {
        override fun decrypt(instance: String, sealed: ByteArray): ByteArray? = null
        override fun generate(instance: String) = Unit
        override fun getPublicKeySet(instance: String) = PublicKeySet("public", "secret")
        override fun exists(instance: String) = true
        override fun delete(instance: String) = Unit
    }

    @After
    fun tearDown() {
        PushRegistration.forgetUnsubscribing()
        GooglePush.gateway = before
        PushRegistration.keys = keysBefore
    }

    private fun installPlayServices() = shadowOf(app.packageManager).installPackage(
        PackageInfo().apply { packageName = "com.google.android.gms"; applicationInfo = ApplicationInfo().apply { packageName = "com.google.android.gms" } },
    )

    private fun installNtfy() {
        val receiver = ComponentName(NTFY, "$NTFY.Receiver")
        shadowOf(app.packageManager).run {
            addOrUpdateReceiver(ActivityInfo().apply { packageName = NTFY; name = receiver.className; exported = true; applicationInfo = ApplicationInfo().apply { packageName = NTFY; nonLocalizedLabel = "ntfy" } })
            addIntentFilterForReceiver(receiver, IntentFilter(REGISTER))
        }
    }

    private fun registrations(): List<Intent> = shadowOf(app).broadcastIntents.filter { it.action == REGISTER }

    @Test
    fun aDistributorOfOnesOwnComesBeforeGoogle() {
        assertEquals("nothing else is there", own, automaticDistributor(listOf(own), own, backgroundChosen = false))
        assertEquals(NTFY, automaticDistributor(listOf(NTFY, own), own, backgroundChosen = false))
        assertEquals("one of several rather than none", NTFY, automaticDistributor(listOf(NTFY, "other", own), own, backgroundChosen = false))
        assertNull(automaticDistributor(emptyList(), own, backgroundChosen = false))
        assertNull("background sync was chosen", automaticDistributor(listOf(own), own, backgroundChosen = true))
        assertNull(automaticDistributor(listOf(NTFY), own, backgroundChosen = true))
    }

    @Test
    fun noRegistrationReachesTheEmbeddedDistributor() {
        installPlayServices()
        PushRegistration.useDistributor(app, own)
        assertEquals("asked", own, registrations().last().`package`)
        listOf(REGISTER, UNREGISTER).forEach { assertFalse("nobody answers $it on a thread of their own", shadowOf(app).hasReceiverForIntent(Intent(it).setPackage(own))) }
    }

    @Test
    fun itIsOfferedWithPlayServicesAndAGatewayOnly() {
        assertTrue("without Play services", PushRegistration.distributors(app).isEmpty())
        installPlayServices()
        assertEquals(listOf(own), PushRegistration.distributors(app))
        installNtfy()
        assertEquals("last", listOf(NTFY, own), PushRegistration.distributors(app))
        GooglePush.gateway = null
        assertEquals("a build without a gateway", listOf(NTFY), PushRegistration.distributors(app))
    }

    @Test
    fun onlyGooglesRegistrationNamesTheGatewaysKey() {
        installPlayServices()
        installNtfy()
        PushRegistration.useDistributor(app, own)
        assertEquals(own to VAPID, registrations().last().let { it.`package` to it.getStringExtra("vapid") })
        PushRegistration.useDistributor(app, NTFY)
        assertEquals(NTFY to null, registrations().last().let { it.`package` to it.getStringExtra("vapid") })
    }

    @Test
    fun itStartsByItselfUnlessBackgroundSyncWasChosen() {
        installPlayServices()
        PushRegistration.start(app)
        assertEquals(own, PushRegistration.status.value.distributor)
        PushRegistration.useBackgroundSync(app)
        val asked = registrations().size
        PushRegistration.start(app)
        assertNull(PushRegistration.status.value.distributor)
        assertEquals(asked, registrations().size)
    }

    /** The embedded distributor says it has unsubscribed, which it does once Google has answered. */
    private fun unsubscribed() {
        app.sendBroadcast(Intent(UNREGISTERED).setPackage(own).putExtra("token", "old"))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun googleRegistrations() = registrations().count { it.`package` == own }

    @Test
    fun subscribingAgainWaitsForTheUnsubscription() {
        installPlayServices()
        PushRegistration.useDistributor(app, own)
        PushRegistration.useBackgroundSync(app)
        val asked = googleRegistrations()
        PushRegistration.useDistributor(app, own)
        PushRegistration.retry(app)
        assertEquals("Google hasn't answered yet", asked, googleRegistrations())
        unsubscribed()
        assertEquals(asked + 1, googleRegistrations())
    }

    @Test
    fun comingBackFromAnotherDistributorWaitsToo() {
        installPlayServices()
        installNtfy()
        PushRegistration.useDistributor(app, own)
        PushRegistration.useDistributor(app, NTFY)
        val asked = googleRegistrations()
        PushRegistration.useDistributor(app, own)
        assertEquals(asked, googleRegistrations())
        unsubscribed()
        assertEquals(asked + 1, googleRegistrations())
    }

    @Test
    fun anUnsubscriptionThatIsNeverConfirmedDoesNotHoldPushForGood() {
        installPlayServices()
        PushRegistration.useDistributor(app, own)
        PushRegistration.useBackgroundSync(app)
        val asked = googleRegistrations()
        PushRegistration.useDistributor(app, own)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(16))
        assertEquals(asked + 1, googleRegistrations())
    }

    @Test
    fun registeringIsTriedAgainUntilThereIsPush() {
        installPlayServices()
        PushRegistration.start(app)
        PushRegistration.onRegistrationFailed(app, FailedReason.NETWORK)
        val asked = registrations().size
        PushRegistration.retry(app)
        assertEquals(asked + 1, registrations().size)
        val prefs = app.getSharedPreferences("send_push", android.content.Context.MODE_PRIVATE)
        prefs.edit().putString("endpoint", "https://fcm.googleapis.com/fcm/send/token").commit()
        PushRegistration.retry(app)
        assertEquals("has push", asked + 1, registrations().size)
        prefs.edit().remove("endpoint").commit()
        PushRegistration.useBackgroundSync(app)
        PushRegistration.retry(app)
        assertEquals("background sync was chosen", asked + 1, registrations().size)
    }

    @Test
    fun theGatewayGetsTheKeysToEncryptFor() {
        val payload = JSONObject(GooglePush.payload(PublicKeySet("public", "secret")))
        assertEquals(setOf("p256dh", "auth"), payload.keys().asSequence().toSet())
        assertEquals("public" to "secret", payload.getString("p256dh") to payload.getString("auth"))
        assertTrue(GooglePush.handles("https://fcm.googleapis.com/fcm/send/token"))
        assertFalse(GooglePush.handles("https://fcm.googleapis.com.example.org/fcm/send/token"))
        // What push-gateway/ sends, once the phone has decrypted it.
        assertEquals(PushedEvent("!room:example.org", "\$event"), parsePushPayload("""{"event_id":"${'$'}event","room_id":"!room:example.org"}""".toByteArray()))
    }

    @Test
    fun theDialogSaysWhatGoogleLearns() {
        installPlayServices()
        PushRegistration.start(app)
        compose.setContent { SendTheme(ThemeChoice.Light) { NotificationsDialog(onDismiss = {}) } }
        compose.waitForIdle()
        System.getProperty("send.screenshots")?.takeIf { it.isNotBlank() }?.let { folder ->
            java.io.File(folder, "google-push.png").outputStream().use { compose.onNode(isDialog()).captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
        compose.onNodeWithText("Google Play services").performScrollTo().assertIsSelected()
        compose.onNodeWithText("Google learns when this phone gets a message", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Background sync only").performScrollTo().performClick()
        compose.waitForIdle()
        assertNull(PushRegistration.status.value.distributor)
        assertEquals("Push via Google Play services", notificationSummary(app, true, PushStatus(own, "https://fcm.googleapis.com/fcm/send/token", "", null)))
    }

    private companion object {
        const val NTFY = "io.heckel.ntfy"
        const val REGISTER = "org.unifiedpush.android.distributor.REGISTER"
        const val UNREGISTER = "org.unifiedpush.android.distributor.UNREGISTER"
        const val UNREGISTERED = "org.unifiedpush.android.connector.UNREGISTERED"
        const val VAPID = "BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8"
    }
}
