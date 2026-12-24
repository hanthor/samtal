package dev.send.matrix

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The version, the state of sync and the debug log in Settings → Developer options. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
class DeveloperOptionsTest {
    @get:Rule val compose = createComposeRule()
    private val context: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun aSharedLogDoesNotSayWhoOrWhere() {
        val secrets = listOf(
            "alice", "example.org", "AbCdEf", "syt_YWxpY2U_abcdefghij_1a2b3c", "hunter2", "upTopicSecret", "192.168.1.20", "bob@mail.test",
            "ABCDEFGHIJ", "k".repeat(43),
        )
        val log = listOf(
            """sync user_id="@alice:example.org" room_id="!AbCdEf:example.org" device_id: "ABCDEFGHIJ"""",
            "GET https://matrix.example.org/_matrix/client/v3/rooms/%21AbCdEf%3Aexample.org/state?access_token=syt_YWxpY2U_abcdefghij_1a2b3c",
            "Authorization: Bearer syt_YWxpY2U_abcdefghij_1a2b3c",
            """password: Some("hunter2") from 192.168.1.20""",
            "endpoint https://push.test/upTopicSecret?up=1",
            "avatar mxc://example.org/AbCdEf for bob@mail.test, server example.org",
            "event \$${"k".repeat(43)} key ${"k".repeat(43)}",
        ).joinToString("\n")
        val out = LogRedactor().redact(log)
        for (secret in secrets) assertFalse("$secret in\n$out", out.contains(secret, ignoreCase = true))
        // The path says what was asked for.
        assertTrue(out, "/_matrix/client/v3/rooms/" in out)
    }

    @Test
    fun theSameConversationKeepsItsStandIn() {
        val redactor = LogRedactor()
        val first = redactor.redact("room !one:example.org")
        assertEquals(first, redactor.redact("room !one:example.org"))
        assertEquals(first, redactor.redact("room %21one%3Aexample.org"))
        assertFalse(first == redactor.redact("room !two:example.org"))
    }

    @Test
    fun ordinaryLinesStayReadable() {
        val lines = listOf(
            "12-22 15:54:01.123  4321  4350 W Samtal    : Room info unavailable",
            "at dev.send.matrix.MatrixRepository\$startSync\$2.invokeSuspend(MatrixRepository.kt:1002)",
            "status: 429, retry in 5s, SDK 26.12.17",
        )
        for (line in lines) assertEquals(line, LogRedactor().redact(line))
    }

    @Test
    fun theReportHasTheStatusAndTheNewestLines() {
        val dir = File(context.cacheDir, "tail").apply { mkdirs() }
        val old = File(dir, "a.log").apply { writeText("one\ntwo\n"); setLastModified(1_000) }
        val new = File(dir, "b.log").apply { writeText("three\n"); setLastModified(2_000) }
        assertEquals(listOf("two", "three"), DebugLogs.tail(listOf(new, old), 2))
        val report = DebugLogs.report(listOf(StatusLine("Version", "0.1.0")), listOf("hello @a:b.org"), listOf("three"))
        assertTrue(report, "Version: 0.1.0" in report && "hello @user1" in report && report.trimEnd().endsWith("three"))
        assertFalse("Detailed log" in DebugLogs.report(emptyList(), emptyList(), emptyList()))
    }

    @Test
    fun settingsLeadThere() {
        compose.setContent {
            SendTheme(ThemeChoice.Light) {
                SettingsScreen(
                    notificationSummary = "", onNotifications = {}, sounds = true, onSounds = {}, theme = ThemeChoice.Light, onTheme = {}, linkPreviews = true, onLinkPreviews = {},
                    securitySummary = "", onSecurity = {}, onDevices = {}, onBlocked = {}, onArchived = {}, onAbout = {}, onBack = {},
                    status = { listOf(StatusLine("Shown in the list", "12")) },
                )
            }
        }
        compose.onNodeWithText("Samtal ${appVersion(context)} · AGPL-3.0").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Developer options").performScrollTo().performClick()
        compose.onNodeWithText("Shown in the list").assertIsDisplayed()
        compose.onNodeWithText("12").assertIsDisplayed()
    }

    @Test
    fun aStatusThatCannotBeReadDoesNotStopTheLog() {
        var shared: List<StatusLine>? = null
        compose.setContent {
            SendTheme(ThemeChoice.Light) { DeveloperOptionsPage({ error("closed") }, onBack = {}, share = { _, status -> shared = status }) }
        }
        compose.onNodeWithText("Can't be read: closed").assertIsDisplayed()
        compose.onNodeWithText("Share debug log").performClick()
        compose.waitUntil { shared != null }
        assertEquals(StatusLine("Status", "Can't be read: closed"), shared!!.last())
    }

    @Test
    fun theLogIsSharedAndDetailedLogsAreDeletedWhenTurnedOff() {
        var shared: List<StatusLine>? = null
        compose.setContent {
            SendTheme(ThemeChoice.Light) {
                DeveloperOptionsPage({ listOf(StatusLine("Sync", "running")) }, onBack = {}, share = { _, status -> shared = status })
            }
        }
        compose.onNodeWithText("Share debug log").performClick()
        compose.waitUntil { shared != null }
        assertEquals(listOf("Version", "Android", "Sync"), shared!!.map { it.label })
        saveScreenshot(compose, "developer-options")

        compose.onNodeWithText("Detailed logs").assertIsOff().performClick().assertIsOn()
        assertTrue(SendSettings.get(context).detailedLogs.value)
        val log = DebugLogs.dir(context).apply { mkdirs() }.resolve("send.log").apply { writeText("x") }
        compose.onNodeWithText("Detailed logs").performClick().assertIsOff()
        compose.waitUntil(5_000) { !log.exists() }
    }
}
