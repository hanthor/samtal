package dev.send.matrix

import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.AssumptionViolatedException
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Adds what Telecom logged to a failed test's message. The message reaches the run's annotations
 * (dev/ci/report-problems.sh), so why Telecom refused a call or gave it no audio devices can be read there.
 */
class TelecomEvidence : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            try {
                base.evaluate()
            } catch (skipped: AssumptionViolatedException) {
                throw skipped
            } catch (failure: Throwable) {
                val log = runCatching(::telecomLog).getOrElse { "unreadable: $it" }
                // Short, so the log fits the annotation; the cause below keeps all of it.
                val what = (failure.message ?: failure.javaClass.name).take(300)
                throw AssertionError("$what\nTelecom's log:\n$log", failure)
            }
        }
    }

    /** The latest lines of the system's Telecom, Core-Telecom and Send that bear on calls and their audio devices. */
    private fun telecomLog(): String {
        val output = InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("logcat -d -v tag -t 20000 Telecom:I CallsManager:I CallSession:I SendTelecom:I *:S")
        val lines = ParcelFileDescriptor.AutoCloseInputStream(output).bufferedReader().use { it.readLines() }
        // The annotation is cut at 6000 bytes, and the server's "Telecom" tag says far more than fits.
        return lines.filter { line -> "/Telecom" !in line || TELLING.containsMatchIn(line) }
            .takeLast(25)
            .joinToString("\n") { it.take(150) }
    }

    private companion object {
        val TELLING = Regex("CallEndpoint|CallAudioState|AudioRoute|addCall|TransactionalService|rror|xception|imed? ?out")
    }
}
