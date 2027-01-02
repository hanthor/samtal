package dev.send.matrix

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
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
import dev.send.matrix.notifications.GoogleUnregistrations
import dev.send.matrix.notifications.NotificationsDialog
import dev.send.matrix.notifications.PushGateway
import dev.send.matrix.notifications.PushRegistration
import dev.send.matrix.notifications.pushCheckNeeded
import dev.send.matrix.notifications.PushStatus
import dev.send.matrix.notifications.automaticDistributor
import dev.send.matrix.notifications.notificationSummary
import dev.send.matrix.notifications.parsePushPayload
import dev.send.matrix.notifications.PushedEvent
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
    private val listedBefore = PushRegistration.pusherListed

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        PushRegistration.keys = { Keys }
        GooglePush.gateway = PushGateway("https://push.example.org/_matrix/push/v1/notify", VAPID)
        PushRegistration.pusherListed = { _, _ -> null }
        PushRegistration.checked.clear()
        GoogleUnregistrations.timeoutMs = 60_000L
        GoogleUnregistrations.settleMs = 0L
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
        GooglePush.gateway = before
        // Whatever an unregistration still has to do is done with this test's app, not a later one's.
        answerUnregistrations()
        await("nothing left to register") { !GoogleUnregistrations.busy }
        // The connector keeps its database between tests: a registration left there is dropped by a later one, which
        // then binds the push service and fails it.
        org.unifiedpush.android.connector.UnifiedPush.removeDistributor(app)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        PushRegistration.keys = keysBefore
        PushRegistration.pusherListed = listedBefore
    }

    private fun prefs() = app.getSharedPreferences("send_push", android.content.Context.MODE_PRIVATE)

    /** The distributor's word that Google has dropped a subscription. */
    private fun answerUnregistrations() {
        repeat(4) { app.sendBroadcast(Intent("org.unifiedpush.android.connector.UNREGISTERED").setPackage(own)) }
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    private fun await(what: String, done: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!done()) {
            assertTrue(what, System.currentTimeMillis() < until)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    /** Push is set up and working, as after a first start. */
    private fun subscribed(): String {
        installPlayServices()
        PushRegistration.start(app)
        prefs().edit().putString("endpoint", ENDPOINT).commit()
        return registrations().last().getStringExtra("token")!!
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

    /** From a copy: the app may be sending the next one on another thread meanwhile. */
    private fun registrations(): List<Intent> = shadowOf(app).broadcastIntents.toList().filter { it.action == REGISTER }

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

    private fun googleRegistrations() = registrations().count { it.`package` == own }

    @Test
    fun comingBackFromAnotherDistributorWaitsToo() {
        installPlayServices()
        installNtfy()
        PushRegistration.useDistributor(app, own)
        PushRegistration.useDistributor(app, NTFY)
        val asked = googleRegistrations()
        PushRegistration.useDistributor(app, own)
        PushRegistration.retry(app)
        assertEquals("Google hasn't answered yet", asked, googleRegistrations())
        answerUnregistrations()
        await("registered once Google answered") { googleRegistrations() == asked + 1 }
    }

    @Test
    fun anUnsubscriptionThatIsNeverConfirmedDoesNotHoldPushForGood() {
        GoogleUnregistrations.timeoutMs = 1_000L
        installPlayServices()
        PushRegistration.useDistributor(app, own)
        PushRegistration.useBackgroundSync(app)
        val asked = googleRegistrations()
        PushRegistration.useDistributor(app, own)
        assertEquals(asked, googleRegistrations())
        await("registered without an answer") { googleRegistrations() == asked + 1 }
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
    fun aFailedReregistrationDoesNotLeavePushActive() {
        subscribed()
        PushRegistration.onRegistrationFailed(app, FailedReason.NETWORK)
        assertNull(prefs().getString("endpoint", null))
        assertEquals(ENDPOINT, prefs().getString("stale_endpoint", null))
        assertFalse(PushRegistration.status.value.pushActive)
        assertTrue(PushRegistration.status.value.error != null)
        val asked = registrations().size
        PushRegistration.retry(app)
        assertEquals(asked + 1, registrations().size)
    }

    @Test
    fun anotherGatewayKeyMeansAnotherEndpoint() {
        val first = subscribed()
        val other = VAPID.dropLast(1) + if (VAPID.last() == 'A') 'B' else 'A'
        GooglePush.gateway = PushGateway("https://push.example.org/_matrix/push/v1/notify", other)
        val asked = registrations().size
        PushRegistration.start(app)
        // Not before Google has dropped the old one: it would drop the new one with it.
        await("asked to drop the old subscription") { GoogleUnregistrations.busy }
        shadowOf(android.os.Looper.getMainLooper()).idle()
        Thread.sleep(200)
        assertEquals(asked, registrations().size)
        answerUnregistrations()
        await("registered once Google answered") { registrations().size > asked }
        val registration = registrations().last()
        assertEquals(own to other, registration.`package` to registration.getStringExtra("vapid"))
        assertTrue("registered anew", registration.getStringExtra("token") != first)
        assertEquals(own, PushRegistration.status.value.distributor)
        // No push until Google answers; the old pusher is remembered, to be removed then.
        assertNull(prefs().getString("endpoint", null))
        assertEquals(ENDPOINT, prefs().getString("stale_endpoint", null))
    }

    @Test
    fun whatAnEarlierVersionSubscribedIsAskedForAgain() {
        val first = subscribed()
        prefs().edit().remove("subscription").commit()
        val asked = registrations().size
        PushRegistration.start(app)
        // The homeserver is asked about the pusher first, off this thread: an answer before the question is lost.
        await("asked to drop the old subscription") { GoogleUnregistrations.busy }
        answerUnregistrations()
        await("registered anew") { registrations().size > asked }
        assertTrue(registrations().last().getStringExtra("token") != first)
        // Once: from here on the registration is kept.
        prefs().edit().putString("endpoint", ENDPOINT).commit()
        PushRegistration.checked.clear()
        val kept = registrations().last().getStringExtra("token")
        val again = registrations().size
        PushRegistration.start(app)
        await("registered") { registrations().size > again }
        assertEquals(kept, registrations().last().getStringExtra("token"))
    }

    @Test
    fun thePeriodicCheckReplacesAGoogleEndpointTheHomeserverDropped() {
        val first = subscribed()
        PushRegistration.pusherListed = { _, _ -> false }
        val asked = registrations().size
        runBlocking { PushRegistration.recheck(app) }
        assertNull(prefs().getString("endpoint", null))
        assertTrue(PushRegistration.awaitsEndpoint(app))
        answerUnregistrations()
        await("registered anew") { registrations().size > asked }
        assertTrue(registrations().last().getStringExtra("token") != first)
    }

    @Test
    fun waitingForAnEndpointIsSignalledNotPolled() {
        // The periodic check used to re-read the preferences every 500 ms for up to 90 s per account.
        // It now sleeps until the endpoint is gained or refused; a refusal ends the wait at once.
        prefs().edit().putString("stale_endpoint", ENDPOINT).remove("endpoint").remove("error").commit()
        assertTrue(PushRegistration.awaitsEndpoint(app))
        runBlocking {
            val waiting = async(Dispatchers.Default) { PushRegistration.awaitEndpoint(app) }
            Thread.sleep(200)
            assertTrue("still waiting", waiting.isActive)
            PushRegistration.onRegistrationFailed(app, FailedReason.NETWORK)
            withTimeout(5_000) { waiting.await() }
        }
        assertFalse(PushRegistration.awaitsEndpoint(app))
        // Not waiting at all returns at once.
        runBlocking { withTimeout(5_000) { PushRegistration.awaitEndpoint(app) } }
    }

    @Test
    fun thePeriodicCheckLeavesAPusherThatIsThereOrCannotBeAskedAbout() {
        subscribed()
        val asked = registrations().size
        listOf(true, null).forEach { answer ->
            PushRegistration.pusherListed = { _, _ -> answer }
            runBlocking { PushRegistration.recheck(app) }
            assertEquals(ENDPOINT, prefs().getString("endpoint", null))
            assertEquals(asked, registrations().size)
        }
    }

    @Test
    fun thePeriodicCheckAsksAnotherDistributorAgainAndKeepsItsEndpoint() {
        installNtfy()
        PushRegistration.useDistributor(app, NTFY)
        prefs().edit().putString("endpoint", "https://ntfy.example.org/up1").commit()
        PushRegistration.pusherListed = { _, _ -> false }
        val asked = registrations().size
        runBlocking { PushRegistration.recheck(app) }
        assertEquals(asked + 1, registrations().size)
        assertEquals("https://ntfy.example.org/up1", prefs().getString("endpoint", null))
    }

    @Test
    fun thePeriodicCheckRunsWithPushAndOutlastsARegistration() {
        assertEquals(true, pushCheckNeeded(signedIn = true, backgroundChosen = false, hasEndpoint = true))
        assertNull("registering anew", pushCheckNeeded(signedIn = true, backgroundChosen = false, hasEndpoint = false))
        assertEquals(false, pushCheckNeeded(signedIn = true, backgroundChosen = true, hasEndpoint = true))
        assertEquals(false, pushCheckNeeded(signedIn = false, backgroundChosen = false, hasEndpoint = false))
    }

    @Test
    fun anEndpointWhosePusherTheHomeserverDroppedIsGivenUp() {
        val first = subscribed()
        PushRegistration.pusherListed = { _, endpoint -> endpoint != ENDPOINT }
        PushRegistration.checked.clear()
        val asked = registrations().size
        PushRegistration.start(app)
        await("given up") { prefs().getString("endpoint", null) == null }
        answerUnregistrations()
        await("registered anew") { registrations().size > asked }
        assertTrue(registrations().last().getStringExtra("token") != first)
    }

    @Test
    fun aDroppedEndpointRenewsEveryAccountsTogether() {
        val registry = AccountRegistry.get(app)
        registry.signedIn(FIRST_ACCOUNT, "@alice:example.org")
        val work = AccountContext(app, registry.prepare())
        registry.signedIn(work.accountId, "@a.moreau:work.example.com")
        val workPrefs = work.getSharedPreferences("send_push", android.content.Context.MODE_PRIVATE)
        // Named, as the app's own context stands for whichever account is on screen.
        val home = AccountContext(app, FIRST_ACCOUNT)
        installPlayServices()
        PushRegistration.start(home)
        prefs().edit().putString("endpoint", ENDPOINT).commit()
        val first = registrations().last().getStringExtra("token")!!
        PushRegistration.start(work)
        workPrefs.edit().putString("endpoint", "${ENDPOINT}2").commit()
        val second = registrations().last().getStringExtra("token")!!
        assertTrue(first != second)

        PushRegistration.pusherListed = { _, _ -> false }
        val asked = registrations().size
        runBlocking { PushRegistration.recheck(home) }
        assertNull(prefs().getString("endpoint", null))
        assertNull(workPrefs.getString("endpoint", null))
        // Nothing is asked for until Google has answered for both.
        assertEquals(asked, registrations().size)
        answerUnregistrations()
        await("both registered anew") { registrations().size >= asked + 2 }
        val anew = registrations().drop(asked).map { it.getStringExtra("token") }
        assertEquals(2, anew.toSet().size)
        assertTrue(first !in anew && second !in anew)
    }

    @Test
    fun switchingBackToGoogleAtOnceWaitsForTheUnregistration() {
        subscribed()
        PushRegistration.useBackgroundSync(app)
        val asked = registrations().size
        PushRegistration.useDistributor(app, own)
        Thread.sleep(200)
        assertEquals(asked, registrations().size)
        answerUnregistrations()
        await("registered once Google answered") { registrations().size > asked }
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
        const val ENDPOINT = "https://fcm.googleapis.com/fcm/send/token"
        const val VAPID = "BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8"
    }
}
