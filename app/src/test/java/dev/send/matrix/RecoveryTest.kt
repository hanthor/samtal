package dev.send.matrix

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.BackupState
import org.matrix.rustcomponents.sdk.ClientException
import org.matrix.rustcomponents.sdk.IdentityStatusChange
import org.matrix.rustcomponents.sdk.RecoveryException
import org.matrix.rustcomponents.sdk.RecoveryState
import org.matrix.rustcomponents.sdk.VerificationState
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import uniffi.matrix_sdk_crypto.IdentityState as SdkIdentityState

/** Changing the recovery key and starting over, on the Security page, and what contacts are told. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class RecoveryTest {
    @get:Rule val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private val state = SecurityState()
    private var newKey: () -> String = { "EsNe wKey" }
    private var started: () -> PendingReset? = { null }

    /** A homeserver that wants [password], or a yes on its page. */
    private inner class Reset(override val approvalUrl: String?, private val allowed: CompletableDeferred<Boolean>? = null) : PendingReset {
        override suspend fun finish(password: String?): Boolean {
            calls += "finish $password"
            if (allowed != null) return allowed.await()
            if (password != "secret") error("That password isn't right.")
            return true
        }
        override suspend fun cancel() {
            calls += "cancel"
            allowed?.complete(false)
        }
    }

    private var shown by mutableStateOf(true)
    private var scale by mutableStateOf(1f)

    private fun security(verification: VerificationState, recovery: RecoveryState, theme: ThemeChoice = ThemeChoice.Light, backupUploading: Boolean = false) = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
            SendTheme(theme) {
                if (shown) SecurityScreen(
                    account = AccountInfo("@alice:example.org", "DEVICE"), verification = verification, recovery = recovery, backup = BackupState.ENABLED,
                    backupUploading = backupUploading,
                    hasOtherDevices = false, onBack = { calls += "back" }, onVerifyWithDevice = {}, enableRecovery = { "EsFirst" }, recover = {},
                    changeKey = { calls += "change"; newKey() }, startReset = { calls += "start"; started() }, state = state,
                )
            }
        }
    }

    private fun gone(text: String) = compose.onAllNodesWithText(text).assertCountEquals(0)

    /** From the Matrix Rust SDK's own tests; no account has it. */
    private val sampleKey = "EsTj 3yST y93F SLpB jJsz eAXc 2XzA ygD3 w69H fGaN TKBj jXEd"

    @Test
    fun aRecoveryKeyIsToldFromATypoAndAPhrase() {
        assertEquals(RecoveryKeyShape.Whole, recoveryKeyShape(sampleKey))
        assertEquals(RecoveryKeyShape.Whole, recoveryKeyShape(" " + sampleKey.replace(" ", "") + "\n"))
        assertEquals("a letter changed", RecoveryKeyShape.Mistyped, recoveryKeyShape(sampleKey.replace("y93F", "y93G")))
        assertEquals("a letter that no key has", RecoveryKeyShape.Mistyped, recoveryKeyShape(sampleKey.replace("y93F", "y93l")))
        assertEquals("the end missing", RecoveryKeyShape.Mistyped, recoveryKeyShape(sampleKey.dropLast(5)))
        for (other in listOf("", "Escape from the cupboard at noon", "It's a secret to everybody")) assertEquals(other, RecoveryKeyShape.NotAKey, recoveryKeyShape(other))
    }

    @Test
    fun whatWentWrongWithARecoveryKeyIsSaid() {
        val refused = RecoveryException.SecretStorage("The MAC check for the secret storage key failed")
        assertTrue(recoveryFailure(sampleKey, refused).startsWith("That's a recovery key, but not the one this account uses now."))
        assertTrue(recoveryFailure(sampleKey.dropLast(1), refused).startsWith("A character of that recovery key is wrong or missing."))
        assertEquals("That isn't this account's recovery key or security phrase.", recoveryFailure("open sesame", refused))
        assertEquals("That didn't work: no backup", recoveryFailure(sampleKey, RecoveryException.Import("no backup")))
    }

    @Test
    fun passwordManagersKnowTheRecoveryKeysField() {
        security(VerificationState.UNVERIFIED, RecoveryState.INCOMPLETE)
        compose.onNodeWithText("Verify with recovery key").performScrollTo().performClick()
        val hints = compose.onNodeWithTag(RECOVERY_KEY_INPUT_TAG).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.ContentType]
        assertSame(RecoveryKeyContentType, hints)
    }

    @Test
    fun theRecoveryKeyIsAskedForInOnePlace() {
        security(VerificationState.UNVERIFIED, RecoveryState.INCOMPLETE)
        compose.onNodeWithText("Verify with recovery key").assertExists()
        gone("Enter recovery key")
    }

    @Test
    fun aVerifiedDeviceCanStillUnlockRecovery() {
        security(VerificationState.VERIFIED, RecoveryState.INCOMPLETE)
        gone("Verify with recovery key")
        compose.onNodeWithText("Enter recovery key").performScrollTo().performClick()
        compose.onNodeWithText("Enter your recovery key").assertExists()
    }

    private val deviceKeys = JSONObject(
        """{"self_signing_keys": {"@alice:example.org": {"keys": {"ed25519:NOW": "NOW"}}},
            "device_keys": {"@alice:example.org": {
              "THIS": {"signatures": {"@alice:example.org": {"ed25519:THIS": "x"}}},
              "WEB": {"signatures": {"@alice:example.org": {"ed25519:WEB": "x", "ed25519:NOW": "x"}}, "unsigned": {"device_display_name": "Element Web"}},
              "OLD": {"signatures": {"@alice:example.org": {"ed25519:OLD": "x", "ed25519:BEFORE": "x"}}, "unsigned": {"device_display_name": "Element X"}},
              "BARE": {},
              "AWAY": {"dehydrated": true, "signatures": {"@alice:example.org": {"ed25519:NOW": "x"}}}}}}""",
    )

    @Test
    fun onlyDevicesOfTheAccountsPresentIdentityAreAsked() {
        assertEquals(
            VerificationHelpers("@alice:example.org", asked = listOf("Element Web"), notAsked = listOf("Element X", "Unnamed device")),
            parseVerificationHelpers(deviceKeys, "@alice:example.org", "THIS"),
        )
        assertEquals(VerificationHelpers("@alice:example.org", emptyList(), emptyList()), parseVerificationHelpers(JSONObject(), "@alice:example.org", "THIS"))
    }

    @Test
    fun theDeviceListIsAskedOnlyForANameTheKeysLack() {
        // BARE carries no display name in its keys, so the device list is wanted for it.
        assertEquals(true, verificationHelpersNeedNames(deviceKeys, "@alice:example.org", "THIS"))
        val named = JSONObject(
            """{"device_keys": {"@alice:example.org": {
              "THIS": {},
              "WEB": {"unsigned": {"device_display_name": "Element Web"}},
              "AWAY": {"dehydrated": true}}}}""",
        )
        // This device and a dehydrated one are not shown, so their missing names ask for nothing.
        assertEquals(false, verificationHelpersNeedNames(named, "@alice:example.org", "THIS"))
        assertEquals(false, verificationHelpersNeedNames(JSONObject(), "@alice:example.org", "THIS"))
        val blank = JSONObject(
            """{"device_keys": {"@alice:example.org": {"WEB": {"unsigned": {"device_display_name": "  "}}}}}""",
        )
        assertEquals(true, verificationHelpersNeedNames(blank, "@alice:example.org", "THIS"))
    }

    @Test
    fun aNameTheKeysLackComesFromTheDeviceList() {
        val named = parseVerificationHelpers(deviceKeys, "@alice:example.org", "THIS", mapOf("BARE" to "Samtal on Pixel", "WEB" to "Other"))
        assertEquals(listOf("Element Web"), named.asked)
        assertEquals(listOf("Element X", "Samtal on Pixel"), named.notAsked)
    }

    @Test
    fun aRequestNobodyAnsweredCanBeSentAgain() {
        var again = 0
        compose.setContent {
            SendTheme { VerificationScreen(VerificationFlow.Requesting, {}, {}, {}, {}, loadHelpers = { VerificationHelpers("@a:x", listOf("Phone"), emptyList()) }, onAskAgain = { again++ }) }
        }
        compose.onNodeWithText("Ask again").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(21_000)
        compose.onNodeWithText("Ask again").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, again) }
        compose.onNodeWithText("Ask again").assertDoesNotExist()
    }

    private fun waiting(load: suspend () -> VerificationHelpers) = compose.setContent {
        SendTheme { VerificationScreen(VerificationFlow.Requesting, {}, {}, {}, {}, loadHelpers = load) }
    }

    @Test
    fun theWaitingScreenNamesWhoWasAskedAndLaterWhatToCheck() {
        waiting { parseVerificationHelpers(deviceKeys, "@alice:example.org", "THIS") }
        compose.onNodeWithText("Asked: Element Web.").assertExists()
        compose.onNodeWithText("Can't help, because this account hasn't verified them: Element X, Unnamed device.").assertExists()
        compose.onAllNodesWithText("Nothing there?", substring = true).assertCountEquals(0)
        compose.mainClock.advanceTimeBy(21_000)
        compose.onNodeWithText("signed in as @alice:example.org", substring = true).assertExists()
    }

    @Test
    fun theWaitingScreenSaysWhenNoDeviceCanAnswer() {
        waiting { VerificationHelpers("@alice:example.org", emptyList(), listOf("Element X")) }
        compose.onNodeWithText("None of your other devices can verify this one.", substring = true).assertExists()
    }

    @Test
    fun settingUpRecoveryShowsTheKeyWhileKeysBackUpBehindIt() {
        security(VerificationState.VERIFIED, RecoveryState.DISABLED, backupUploading = true)
        compose.onNodeWithText("still backing up in the background", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Set up recovery").performScrollTo().performClick()
        // The key itself is not held behind the upload; the notice says what is still going on.
        compose.onNodeWithText("EsFirst").assertIsDisplayed()
        compose.onNodeWithText("still backing up in the background", substring = true).assertIsDisplayed()
        saveScreenshot(compose, "recovery-setup-background-backup")
    }

    @Test
    fun noBackgroundBackupNoticeWhenNothingIsUploading() {
        security(VerificationState.VERIFIED, RecoveryState.DISABLED)
        compose.onNodeWithText("Set up recovery").performScrollTo().performClick()
        compose.onNodeWithText("EsFirst").assertIsDisplayed()
        gone("Your message keys are still backing up in the background. Keep this device signed in until that finishes; signing out waits for it.")
    }

    @Test
    fun aNewKeyIsShownOnceAndOutlastsTheLockScreen() {
        security(VerificationState.VERIFIED, RecoveryState.ENABLED)
        gone("Reset identity")
        compose.onNodeWithText("Change recovery key").performScrollTo().performClick()
        compose.onNodeWithText("Your old recovery key stops working at once", substring = true).assertIsDisplayed()
        saveScreenshot(compose, "recovery-change")
        assertEquals("nothing before the yes", emptyList<String>(), calls)
        compose.onNodeWithText("Make a new key").performClick()
        compose.onNodeWithText("EsNe wKey").assertIsDisplayed()
        // Send locks while the key is put into a password manager: the page is gone, then back.
        shown = false
        compose.waitForIdle()
        shown = true
        compose.onNodeWithText("EsNe wKey").assertIsDisplayed()
        compose.onNodeWithText("Done").assertIsNotEnabled()
        compose.onNode(isToggleable()).performScrollTo().performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Security").assertIsDisplayed()
        assertNull(state.recoveryKey)
        assertEquals(listOf("change"), calls)
    }

    @Test
    fun aFailedChangeSaysSoAndKeepsTheOldKey() {
        newKey = { error("The homeserver can't be reached.") }
        security(VerificationState.VERIFIED, RecoveryState.ENABLED)
        compose.onNodeWithText("Change recovery key").performScrollTo().performClick()
        compose.onNodeWithText("Make a new key").performClick()
        compose.onNodeWithText("The homeserver can't be reached.").assertIsDisplayed()
        compose.onNodeWithText("Make a new key").assertIsEnabled()
        gone("Save your recovery key")
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Security").assertIsDisplayed()
        gone("The homeserver can't be reached.")
    }

    @Test
    fun onlyAVerifiedDeviceChangesTheKey() {
        security(VerificationState.UNVERIFIED, RecoveryState.ENABLED)
        gone("Change recovery key")
    }

    private fun startReset() {
        compose.onNodeWithText("Reset identity").performScrollTo().performClick()
        compose.onNode(isToggleable()).performScrollTo().performClick()
        compose.onNodeWithText("Delete backup and reset").performScrollTo().performClick()
    }

    @Test
    fun startingOverSaysWhatIsLostAndNeedsAYes() {
        started = { Reset(approvalUrl = null) }
        security(VerificationState.UNVERIFIED, RecoveryState.INCOMPLETE)
        saveScreenshot(compose, "recovery-lost")
        compose.onNodeWithText("Reset identity").performScrollTo().performClick()
        compose.waitForIdle()
        saveScreenshot(compose, "recovery-reset")
        for (said in listOf("messages that this device can't read now", "Your key backup and your old recovery key", "other devices count as not verified", "your identity changed", "Your account, your conversations")) {
            compose.onNode(hasText(said, substring = true)).performScrollTo().assertIsDisplayed()
        }
        compose.onNodeWithText("Delete backup and reset").performScrollTo().assertIsNotEnabled().performClick()
        assertEquals("nothing without the tick", emptyList<String>(), calls)
        compose.onNode(isToggleable()).performScrollTo().performClick()
        compose.onNodeWithText("Delete backup and reset").performScrollTo().performClick()

        compose.onNodeWithText("Your old backup is deleted", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Reset identity").assertIsNotEnabled()
        // Password managers know the field, as they do the sign-in one.
        val hints = compose.onNodeWithTag(RESET_PASSWORD_TAG).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.ContentType]
        assertEquals(androidx.compose.ui.autofill.ContentType.Password, hints)
        compose.onNodeWithTag(RESET_PASSWORD_TAG).performTextInput("wrong")
        compose.onNodeWithText("Reset identity").performClick()
        compose.onNodeWithText("That password isn't right.").assertIsDisplayed()
        saveScreenshot(compose, "recovery-password")
        compose.onNodeWithTag(RESET_PASSWORD_TAG).performTextReplacement("secret")
        compose.onNodeWithText("Reset identity").performClick()
        compose.onNodeWithText("You have a new identity", substring = true).assertIsDisplayed()
        assertEquals(listOf("start", "finish wrong", "finish secret"), calls)
    }

    @Test
    fun theHomeserverMayWantNoConfirmation() {
        security(VerificationState.UNVERIFIED, RecoveryState.DISABLED, ThemeChoice.Dark)
        scale = 2f
        compose.onNodeWithText("Reset identity").performScrollTo().performClick()
        compose.waitForIdle()
        saveScreenshot(compose, "recovery-reset-large-dark")
        compose.onNodeWithContentDescription("Back").performClick()
        startReset()
        compose.onNodeWithText("You have a new identity", substring = true).assertIsDisplayed()
        assertEquals(listOf("start"), calls)
    }

    @Test
    fun aStartThatFailsStaysOnTheWarning() {
        started = { error("No connection.") }
        security(VerificationState.UNVERIFIED, RecoveryState.INCOMPLETE)
        startReset()
        compose.onNodeWithText("No connection.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Delete backup and reset").performScrollTo().assertIsEnabled()
        assertNull(state.pending)
    }

    @Test
    fun leavingAStartedResetSaysThatTheBackupIsGone() {
        started = { Reset(approvalUrl = null) }
        security(VerificationState.UNVERIFIED, RecoveryState.INCOMPLETE)
        startReset()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("The reset isn't finished. Your old backup and recovery key are already deleted", substring = true).assertIsDisplayed()
        assertEquals(listOf("start", "cancel"), calls)
    }

    @Test
    fun theAccountsPageAllowsItInTheBrowser() {
        val allowed = CompletableDeferred<Boolean>()
        started = { Reset("https://account.example.org/reset", allowed) }
        security(VerificationState.UNVERIFIED, RecoveryState.INCOMPLETE)
        startReset()
        compose.onNodeWithText("Open the page").performClick()
        compose.onNodeWithText("Waiting for your account's page…").assertIsDisplayed()
        saveScreenshot(compose, "recovery-browser")
        assertEquals("https://account.example.org/reset", shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity?.dataString)
        allowed.complete(true)
        compose.onNodeWithText("You have a new identity", substring = true).assertIsDisplayed()
    }

    @Test
    fun waitingForTheBrowserCanBeGivenUp() {
        val allowed = CompletableDeferred<Boolean>()
        started = { Reset("https://account.example.org/reset", allowed) }
        security(VerificationState.UNVERIFIED, RecoveryState.INCOMPLETE)
        startReset()
        compose.onNodeWithText("Open the page").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        // The SDK returns as if all were well after a cancel; that isn't a new identity.
        compose.onNodeWithText("The reset isn't finished", substring = true).assertIsDisplayed()
        gone("You have a new identity. Set up recovery now, so that you don't have to start over again.")
        assertEquals(listOf("start", "finish null", "cancel"), calls)
    }

    @Test
    fun signingOutLeavesNoKeyForTheNextAccount() {
        state.recoveryKey = "EsNe wKey"
        state.page = SecurityPage.ChangeKey
        state.clear()
        assertNull(state.recoveryKey)
        assertEquals(SecurityPage.Overview, state.page)
    }

    @Test
    fun aWrongPasswordIsToldFromOtherTrouble() {
        assertTrue(refusesPassword(ClientException.Generic("the server returned an error", "Uiaa(UiaaInfo { auth_error: Some(Forbidden) })")))
        assertTrue(refusesPassword(IllegalStateException("[401 / M_FORBIDDEN] Invalid password")))
        assertEquals(false, refusesPassword(ClientException.Generic("error sending request: connection refused", null)))
        assertEquals(false, refusesPassword(IllegalStateException()))
    }

    @Test
    fun changedIdentitiesAreFollowed() {
        fun change(who: String, to: SdkIdentityState) = IdentityStatusChange("@$who:example.org", to)
        assertEquals(emptyMap<String, Any>(), changedIdentities(emptyMap(), emptyList()))
        var known = changedIdentities(emptyMap(), listOf(change("maya", SdkIdentityState.PIN_VIOLATION), change("sam", SdkIdentityState.VERIFICATION_VIOLATION), change("alex", SdkIdentityState.VERIFIED)))
        assertEquals(setOf("@maya:example.org", "@sam:example.org"), known.keys)
        known = changedIdentities(known, listOf(change("maya", SdkIdentityState.PINNED)))
        assertEquals(setOf("@sam:example.org"), known.keys)
        assertTrue(changedIdentities(known, listOf(change("sam", SdkIdentityState.VERIFIED))).isEmpty())
    }

    @Test
    fun theNoticeStandsOverTheConversation() {
        compose.setContent {
            SendTheme {
                ConversationScreen(
                    title = "Maya", isDirect = true, draft = "", onDraft = {}, messages = emptyList(), onBack = {}, onSend = {}, onOlder = {},
                    onReact = { _, _ -> }, onCall = {}, onSendAttachment = {}, onSendVoice = {}, loadMedia = { _, _ -> error("unused") }, uploading = false, error = "", decryptionActionLabel = null, onDecryptionAction = {},
                    identityNotice = { IdentityNoticeRow(IdentityNotice("@maya:example.org", "Maya", wasVerified = true), onAccept = {}, onVerify = {}) },
                )
            }
        }
        compose.onNodeWithText("Maya's identity changed since you verified it").assertIsDisplayed()
        compose.onNodeWithText("Message").assertIsDisplayed()
        compose.waitForIdle()
        saveScreenshot(compose, "identity-notice-conversation")
    }

    @Test
    fun contactsAreToldWhatAChangedIdentityMeans() {
        var notice by mutableStateOf(IdentityNotice("@maya:example.org", "Maya", wasVerified = false))
        var verify by mutableStateOf<(() -> Unit)?>({ calls += "verify" })
        compose.setContent { SendTheme { IdentityNoticeRow(notice, onAccept = { calls += "ok" }, onVerify = verify) } }
        compose.onNodeWithText("Maya's identity changed").assertIsDisplayed()
        compose.onNodeWithText("It could also be someone else using their account", substring = true).assertIsDisplayed()
        saveScreenshot(compose, "identity-notice")
        compose.onNodeWithText("Verify").performClick()
        compose.onNodeWithText("OK").performClick()
        assertEquals(listOf("verify", "ok"), calls)
        // An unverified device can't verify anyone.
        notice = notice.copy(wasVerified = true)
        verify = null
        compose.onNodeWithText("Maya's identity changed since you verified it").assertIsDisplayed()
        gone("Verify")
        compose.onNodeWithText("ask them in person", substring = true).assertIsDisplayed()
    }
}
