package dev.send.matrix

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Signing in through the browser against the local Synapse, from the page to open to the conversation list. It signs out, so it runs after those that need Alice. */
@RunWith(AndroidJUnit4::class)
class ZZZZBrowserSignInIntegrationTest {
    @get:Rule(order = 0)
    val notificationPermission: GrantPermissionRule = GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val repository get() = MatrixRepository.get(InstrumentationRegistry.getInstrumentation().targetContext)

    @After
    fun signOut() = runBlocking { if (repository.account.value != null) repository.logout() }

    private fun post(path: String, body: JSONObject, token: String? = null): JSONObject {
        val connection = URL("$SYNAPSE_URL/_matrix/client/$path").openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        if (token != null) connection.setRequestProperty("Authorization", "Bearer $token")
        connection.outputStream.use { it.write(body.toString().toByteArray()) }
        check(connection.responseCode == 200) { "$path: ${connection.responseCode} ${connection.errorStream?.bufferedReader()?.readText()}" }
        return JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
    }

    /** Also while one window gives way to the next, when nothing is on screen for a moment. */
    private fun listShown() = composeRule.onAllNodesWithContentDescription("Search").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()

    @Test
    fun theBrowserBringsBackASession() {
        composeRule.waitUntil(60_000) {
            composeRule.onAllNodesWithContentDescription("Search").fetchSemanticsNodes().isNotEmpty() ||
                composeRule.onAllNodesWithText("Get started").fetchSemanticsNodes().isNotEmpty()
        }
        runBlocking { if (repository.restore()) repository.logout() }
        composeRule.activityRule.scenario.recreate()
        composeRule.waitUntil(60_000) { composeRule.onAllNodesWithText("Get started").fetchSemanticsNodes().isNotEmpty() }

        val page = Uri.parse(runBlocking { repository.beginSsoLogin(SYNAPSE_URL) })
        assertTrue(page.toString(), checkNotNull(page.path).endsWith("/login/sso/redirect"))
        assertEquals(SSO_REDIRECT_URI, page.getQueryParameter("redirectUrl")?.substringBefore('?'))

        // What the browser would do there: sign Carol in, and go back to Send with a token for her.
        val carol = post(
            "v3/login",
            JSONObject().put("type", "m.login.password").put("identifier", JSONObject().put("type", "m.id.user").put("user", "carol")).put("password", DEMO_PASSWORD),
        )
        val token = post("v1/login/get_token", JSONObject(), carol.getString("access_token")).getString("login_token")
        val callback = Uri.parse(page.getQueryParameter("redirectUrl")).buildUpon().appendQueryParameter("loginToken", token).build()
        val activity = composeRule.activity
        val startedWith = activity.intent
        composeRule.runOnUiThread {
            activity.startActivity(Intent(Intent.ACTION_VIEW, callback).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(activity.packageName).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        composeRule.waitUntil(60_000) {
            repository.account.value != null && listShown()
        }
        assertEquals("@carol:send.test", repository.account.value?.userId)

        // It is a session like any other: saved, and there again after a restart.
        val device = repository.account.value?.deviceId
        runBlocking { repository.close() }
        assertTrue(runBlocking { repository.restore() })
        // Not through the scenario: it tells its activity by the intent it was started with, which the callback replaced,
        // so it missed the activity resuming since. With that intent back it follows the new activity from its start.
        composeRule.runOnUiThread {
            activity.intent = startedWith
            activity.recreate()
        }
        composeRule.waitUntil(60_000) {
            activity.isDestroyed && listShown()
        }
        assertEquals(device, repository.account.value?.deviceId)
    }
}
