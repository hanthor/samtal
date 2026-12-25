package dev.send.matrix

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runner.notification.Failure
import org.junit.runners.model.MultipleFailureException
import org.junit.runners.model.Statement

/** [TelecomEvidence] on tests made to fail: nothing else runs it until a call test fails. */
@RunWith(AndroidJUnit4::class)
class TelecomEvidenceTest {
    private val description = Description.createTestDescription(TelecomEvidenceTest::class.java, "made to fail")

    /** Reads [OTHER] for Telecom's tags: calls left over from earlier tests still log under those, at any moment. */
    private fun evidence() = TelecomEvidence(listOf(OTHER))

    private fun run(evidence: TelecomEvidence = evidence(), body: () -> Unit): Throwable {
        val test = object : Statement() {
            override fun evaluate() = body()
        }
        return assertThrows(Throwable::class.java) { evidence.apply(test, description).evaluate() }
    }

    private fun marker(what: String) = "$what-${UUID.randomUUID()}".also { Log.i("SendTelecom", it) }

    /** What dev/ci/report-problems.sh makes of a failure's trace. */
    private fun annotation(trace: String): String {
        val lines = trace.trim().lines()
        return String((lines.first() + "%0A" + lines.take(90).joinToString("%0A")).toByteArray().take(6000).toByteArray())
    }

    /** The trace as the runner may ask for it; each must say the same. */
    private fun traces(thrown: Throwable) = Failure(description, thrown).let { listOf(it.trace, it.trimmedTrace) }

    @Test
    fun aFailureKeepsItsMessageAndFramesAndGetsTheLog() {
        Thread.sleep(20)
        val earlier = marker("earlier")
        Thread.sleep(20)
        val message = "Timed out waiting for something; " + "state ".repeat(150) + "end of state"
        var logged = ""
        val thrown = run {
            logged = marker("logged")
            throw AssertionError(message)
        }
        traces(thrown).forEach { trace ->
            val annotation = annotation(trace)
            assertTrue(annotation, message in annotation)
            assertTrue(annotation, FRAME in annotation)
            assertTrue(annotation, logged in annotation)
            assertFalse("a line from before the test: $trace", earlier in trace)
        }
    }

    /** Calls left over from earlier tests can log a screenful while this one fails. */
    @Test
    fun whatTelecomLogsAfterwardsDoesNotPushOutSendsOwnLines() {
        var logged = ""
        var latest = ""
        val thrown = run {
            logged = marker("logged")
            repeat(40) { Log.i(OTHER, "endpoints changed $it") }
            latest = "latest-${UUID.randomUUID()}".also { Log.i(OTHER, it) }
            throw AssertionError("boom")
        }
        val annotation = annotation(traces(thrown).first())
        listOf(logged, latest).forEach { assertTrue("$it: $annotation", it in annotation) }
    }

    @Test
    fun aLongMessageAndALongLogLeaveRoomForEachOther() {
        var last = ""
        val thrown = run {
            repeat(40) { Log.i("SendTelecom", "filler $it " + "x".repeat(200)) }
            last = marker("last")
            throw AssertionError("first words " + "é\n".repeat(5_000) + "last words")
        }
        val annotation = annotation(traces(thrown).first())
        listOf("first words", "last words", FRAME, last).forEach { assertTrue("$it: $annotation", it in annotation) }
    }

    @Test
    fun whatTearDownLogsDoesNotPushOutWhatCameBefore() {
        val evidence = evidence()
        var before = ""
        val thrown = run(evidence) {
            before = marker("before")
            Thread.sleep(20)
            evidence.tearingDown()
            repeat(40) { Log.i("SendTelecom", "hanging up $it") }
            throw AssertionError("boom")
        }
        val annotation = annotation(traces(thrown).first())
        assertTrue(annotation, before in annotation)
        assertTrue(annotation, "hanging up 39" in annotation)
    }

    @Test
    fun everyOneOfSeveralFailuresIsReported() {
        var logged = ""
        val thrown = run {
            logged = marker("logged")
            throw MultipleFailureException(listOf(IllegalStateException("in the test"), AssertionError("in tearDown")))
        }
        traces(thrown).forEach { trace ->
            val annotation = annotation(trace)
            listOf("IllegalStateException: in the test", "AssertionError: in tearDown", logged)
                .forEach { assertTrue("$it: $annotation", it in annotation) }
            assertTrue(trace, trace.substringAfter("Full traces:").split(FRAME).size > 2)
        }
    }

    @Test
    fun aSkippedTestStaysSkipped() {
        var skip: Throwable? = null
        val thrown = run {
            try {
                assumeTrue("not here", false)
            } catch (violated: Throwable) {
                skip = violated
                throw violated
            }
        }
        assertSame(skip, thrown)
    }

    private companion object {
        const val OTHER = "EvidenceTest"

        /** A frame in this class. By its name: R8 replaces the names of source files in the minified build. */
        val FRAME = "at ${TelecomEvidenceTest::class.java.name}."
    }
}
