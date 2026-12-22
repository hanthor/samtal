package dev.send.matrix

import android.app.Application
import android.content.Intent
import android.hardware.biometrics.BiometricManager.Authenticators
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ResultMetadataType
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.HumanQrGrantLoginException
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Signing another device in with a QR code (Settings → Devices → Link a device), and scanning one to sign in here. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h914dp-420dpi")
class DeviceLinkingTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** As in a real code: a text at the start, then bytes that aren't one. */
    private val data = "MATRIX".toByteArray() + ByteArray(120) { (it * 37 + 129).toByte() }
    private val asked = mutableListOf<Unlock>()
    private var starts = 0
    private var stopped = 0
    private lateinit var step: (LinkStep) -> Unit
    private var end = CompletableDeferred<Unit>()
    private var left = 0
    private var linked = 0
    private val opened = mutableListOf<String>()

    private fun page(unlock: Unlock = Unlock.Done, supported: Boolean = true) {
        compose.setContent {
            SendTheme {
                LinkDevicePage(
                    link = { onStep ->
                        starts++
                        step = onStep
                        try { end.await() } finally { if (!end.isCompleted) stopped++ }
                    },
                    authenticate = { asked += unlock; unlock },
                    supported = { supported }, onBack = { left++ }, onLinked = { linked++ }, openPage = { opened += it },
                )
            }
        }
        compose.waitForIdle()
    }

    private fun show(next: LinkStep) {
        compose.runOnIdle { step(next) }
        compose.waitForIdle()
    }

    private val secure get() = compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

    @Test
    fun noCodeWithoutTheFingerprint() {
        page(Unlock.Cancelled)
        compose.onNodeWithText("Show QR code").performClick()
        compose.waitForIdle()
        assertEquals(1, asked.size)
        assertEquals(0, starts)
        compose.onNodeWithText("Link a device").assertIsDisplayed()
    }

    @Test
    fun noCodeOnAPhoneWithoutAScreenLock() {
        page(Unlock.NoScreenLock)
        compose.onNodeWithText("Show QR code").performClick()
        compose.onNodeWithText("Set up a screen lock", substring = true).assertExists()
        assertEquals(0, starts)
    }

    @Test
    fun fromTheCodeToALinkedDevice() {
        page()
        saveScreenshot(compose, "link-device")
        compose.onNodeWithText("Show QR code").performClick()
        compose.waitForIdle()
        show(LinkStep.Code(data))
        compose.onNodeWithContentDescription("QR code for your other device").assertIsDisplayed()
        assertTrue("kept off screenshots", secure)
        saveScreenshot(compose, "link-device-code")

        var sent = -1
        show(LinkStep.EnterCode { sent = it })
        compose.onNodeWithText("Continue").assertIsNotEnabled()
        compose.onNodeWithTag(LINK_CODE_TAG).performTextInput("0a7")
        saveScreenshot(compose, "link-device-digits")
        compose.onNodeWithText("Continue").performClick()
        compose.waitForIdle()
        assertEquals(7, sent)

        var told = 0
        show(LinkStep.Approve("https://account.example.org/link?code=ABC") { told++ })
        compose.onNodeWithText("account.example.org", substring = true).assertExists()
        assertEquals("only once it is open", 0, told)
        compose.onNodeWithText("Open page").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Open again").performClick()
        compose.waitForIdle()
        assertEquals(1, told)
        assertEquals(2, opened.size)

        show(LinkStep.Sharing)
        compose.runOnIdle { end.complete(Unit) }
        compose.onNodeWithText("Device linked").assertIsDisplayed()
        compose.onNodeWithText("Done").performClick()
        assertEquals(1, linked)
        assertEquals(false, secure)
    }

    @Test
    fun leavingSendTakesTheCodeAwayAndAsksAgain() {
        page()
        compose.onNodeWithText("Show QR code").performClick()
        compose.waitForIdle()
        show(LinkStep.Code(data))
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        assertEquals(1, stopped)
        compose.onNodeWithText("Show QR code").performClick()
        compose.waitForIdle()
        assertEquals(2, asked.size)
    }

    @Test
    fun theBrowserMayCoverSend() {
        page()
        compose.onNodeWithText("Show QR code").performClick()
        compose.waitForIdle()
        show(LinkStep.Approve("https://account.example.org/link") {})
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        assertEquals(0, stopped)
        compose.onNodeWithText("Approve the sign-in").assertExists()
    }

    @Test
    fun onlyASecurePageIsOpened() {
        page()
        compose.onNodeWithText("Show QR code").performClick()
        compose.waitForIdle()
        show(LinkStep.Approve("intent://scan/#Intent;end") {})
        compose.onNodeWithText("Open page").assertIsNotEnabled()
    }

    @Test
    fun aFailureSaysWhatToDoAndStartsOver() {
        page()
        compose.onNodeWithText("Show QR code").performClick()
        compose.waitForIdle()
        compose.runOnIdle { end.completeExceptionally(HumanQrGrantLoginException.InvalidCheckCode("x")) }
        compose.onNodeWithText("That code didn't match", substring = true).assertExists()
        compose.onNodeWithText("Show QR code").assertExists()
    }

    @Test
    fun aServerThatCannotDoItSaysSo() {
        page(supported = false)
        compose.onNodeWithText("Your server can't sign devices in with a QR code.", substring = true).assertExists()
        compose.onNodeWithText("Show QR code").assertIsNotEnabled()
    }

    @Test
    fun theCodeKeepsEveryByte() {
        val matrix = qrMatrix(data)
        val size = (matrix.width + 8) * 4
        val pixels = IntArray(size * size) { i ->
            val x = i % size / 4 - 4
            val y = i / size / 4 - 4
            if (x in 0 until matrix.width && y in 0 until matrix.height && matrix[x, y]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
        val read = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(size, size, pixels))), mapOf(DecodeHintType.TRY_HARDER to true))
        val segments = (read.resultMetadata[ResultMetadataType.BYTE_SEGMENTS] as List<*>).map { it as ByteArray }
        assertArrayEquals(data, segments.reduce(ByteArray::plus))
        // The way the scanner hands them over.
        val intent = Intent().apply { segments.forEachIndexed { i, part -> putExtra("SCAN_RESULT_BYTE_SEGMENTS_$i", part) } }
        assertArrayEquals(data, scannedBytes(intent, read.text))
        assertArrayEquals(data, scannedBytes(null, String(data, Charsets.ISO_8859_1)))
    }

    @Test
    fun aPinOnlyStandsInWithoutAFingerprint() {
        val phone = org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowBiometricManager>(compose.activity.getSystemService(android.hardware.biometrics.BiometricManager::class.java))
        phone.setCanAuthenticate(false)
        assertEquals(Authenticators.DEVICE_CREDENTIAL, SystemAuthenticator.strictly(compose.activity))
        phone.setAuthenticatorType(Authenticators.BIOMETRIC_STRONG)
        phone.setCanAuthenticate(true)
        assertEquals(Authenticators.BIOMETRIC_STRONG, SystemAuthenticator.strictly(compose.activity))
    }

    @Test
    fun signingInShowsTheCodesForTheOtherDevice() {
        var cancelled = 0
        compose.setContent { SendTheme { QrSignInPage(QrSignInStep.Digits("07"), onCancel = { cancelled++ }) } }
        compose.onNodeWithText("07").assertIsDisplayed()
        compose.onNodeWithText("Enter this code on the other device").assertIsDisplayed()
        compose.onNodeWithText("Cancel sign-in").performClick()
        assertEquals(1, cancelled)
    }
}
