package dev.send.matrix.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The journey whose code ART should have compiled before the first launch: cold start to the conversation
 * list, a scroll of it, and opening a conversation. The first pass signs Alice in to the disposable CI
 * Synapse (dev/matrix/seed-demo.sh, the same account the instrumentation suite uses); the session then
 * persists, so the passes BaselineProfileRule repeats until the profile is stable are the signed-in cold
 * start a returning user gets. Run by .github/workflows/baseline-profile.yml; see DEVELOPMENT.md,
 * "Baseline profile".
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class BaselineProfileGenerator {
    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun startupToConversationList() = rule.collect(
        packageName = "io.github.hanthor.samtal",
        includeInStartupProfile = true,
    ) {
        pressHome()
        startActivityAndWait()
        try {
            waitUntil(timeoutMs = 120_000) {
                device.findObject(By.text("Not now"))?.click()
                device.findObject(By.text("Don't allow"))?.click()
                device.findObject(By.desc("Search")) != null || device.findObject(By.text("Get started")) != null
            }
        } catch (timeout: IllegalStateException) {
            throw IllegalStateException("No first screen; on screen: ${device.visibleTexts()}", timeout)
        }
        if (device.findObject(By.desc("Search")) == null) device.signInAsAlice()
        // Let the list publish and settle, then move it the way a thumb would.
        Thread.sleep(3_000)
        val width = device.displayWidth
        val height = device.displayHeight
        device.swipe(width / 2, height * 3 / 4, width / 2, height / 4, 12)
        device.waitForIdle()
        device.swipe(width / 2, height / 4, width / 2, height * 3 / 4, 12)
        device.waitForIdle()
        // The room seed-demo.sh leaves Alice joined to; opening it covers the conversation screen too.
        device.findObject(By.text("Unencrypted test fixture"))?.let { room ->
            room.click()
            Thread.sleep(3_000)
            device.pressBack()
            device.waitForIdle()
        }
        pressHome()
    }

    private fun UiDevice.signInAsAlice() {
        click(By.text("Get started"), timeoutMs = 60_000)
        setField(0, "http://10.0.2.2:8008")
        pressBack()
        click(By.text("Next"), timeoutMs = 30_000)
        // A server that only takes passwords goes straight to the password page.
        waitUntil(timeoutMs = 90_000) {
            findObject(By.text("Use username and password")) != null ||
                findObject(By.text("Enter your password")) != null
        }
        // The tap can land while the page is still settling; keep offering it until the fields are there.
        try {
            waitUntil(timeoutMs = 60_000) {
                if (fields().size >= 2) true
                else {
                    findObject(By.text("Use username and password"))?.click()
                    false
                }
            }
        } catch (timeout: IllegalStateException) {
            throw IllegalStateException("No username/password fields; on screen: ${visibleTexts()}", timeout)
        }
        // Password first, without focusing it: focusing the username opens the keyboard over the password
        // field and it leaves the accessibility tree, while setting text alone still updates the field.
        setField(1, "local-dev-password", focus = false)
        setField(0, "@alice:send.test")
        pressBack()
        click(By.text("Sign in"), timeoutMs = 30_000)
        try {
            waitUntil(timeoutMs = 120_000) {
                // Notifications are asked for on the way in, first by the app and then by Android; the
                // journey needs neither.
                findObject(By.text("Not now"))?.click()
                findObject(By.text("Don't allow"))?.click()
                findObject(By.desc("Search")) != null
            }
        } catch (timeout: IllegalStateException) {
            throw IllegalStateException("No conversation list after sign-in; on screen: ${visibleTexts()}", timeout)
        }
    }

    private fun UiDevice.fields(): List<UiObject2> = findObjects(By.clazz("android.widget.EditText"))

    private fun UiDevice.setField(index: Int, text: String, focus: Boolean = true) {
        waitUntil(timeoutMs = 30_000) { fields().size > index }
        if (focus) {
            // Focus first: setting the text alone never opens the keyboard, and the pressBack that is meant
            // to dismiss it would navigate back a page instead.
            fields()[index].click()
            waitForIdle()
        }
        fields()[index].text = text
        waitForIdle()
    }

    private fun UiDevice.click(selector: BySelector, timeoutMs: Long) {
        try {
            waitUntil(timeoutMs) { findObject(selector)?.isEnabled == true }
        } catch (timeout: IllegalStateException) {
            throw IllegalStateException("No enabled $selector; on screen: ${visibleTexts()}", timeout)
        }
        checkNotNull(findObject(selector)) { "No object for $selector" }.click()
        waitForIdle()
    }

    private fun UiDevice.visibleTexts(): String =
        (findObjects(By.clazz("android.widget.TextView")) + fields())
            .mapNotNull { it.text?.takeIf(String::isNotBlank) }
            .distinct()
            .joinToString(", ")

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "Timed out after ${timeoutMs}ms" }
            Thread.sleep(250)
        }
    }
}
