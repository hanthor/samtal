package dev.send.matrix

import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import java.io.PrintStream
import java.io.PrintWriter
import java.util.Locale
import org.junit.internal.AssumptionViolatedException
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.MultipleFailureException
import org.junit.runners.model.Statement

/**
 * Adds what Telecom logged during a test to its failure. The failure reaches the run's annotations
 * (dev/ci/report-problems.sh), so why Telecom refused a call or gave it no audio devices can be read there.
 * It goes outside all other rules (`order` below theirs), and tearDown calls [tearingDown] before anything else.
 * [logcat] answers a logcat command with its lines.
 */
class TelecomEvidence(private val logcat: (String) -> List<String> = ::shell) : TestRule {
    private var tearDownAt = Long.MAX_VALUE

    /** What Telecom logs from here on comes from cleaning up, and doesn't push out what led to the failure. */
    fun tearingDown() {
        tearDownAt = System.currentTimeMillis()
    }

    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            val start = System.currentTimeMillis()
            tearDownAt = Long.MAX_VALUE
            try {
                base.evaluate()
            } catch (skipped: AssumptionViolatedException) {
                throw skipped
            } catch (failure: Throwable) {
                val log = runCatching { telecomLog(start) }.getOrElse { listOf(Line(start, "unreadable: $it")) }
                val (after, before) = log.partition { it.at >= tearDownAt }
                throw Report(report(flatten(failure), before.map { it.text }, after.map { it.text }), failure)
            }
        }
    }

    /**
     * The whole report is what is printed: JUnit prints a throwable without stack frames as it prints itself.
     * One throwable for all of a test's failures, as the results keep only one of them.
     */
    private class Report(private val text: String, cause: Throwable) : AssertionError(text) {
        init {
            initCause(cause)
            stackTrace = emptyArray()
        }

        override fun toString() = text
        override fun printStackTrace(stream: PrintStream) = stream.println(text)
        override fun printStackTrace(writer: PrintWriter) = writer.println(text)
    }

    private class Line(val at: Long, val text: String)

    private fun flatten(failure: Throwable): List<Throwable> =
        if (failure is MultipleFailureException) failure.failures.flatMap(::flatten) else listOf(failure)

    /**
     * The annotation holds the first line twice, then the first 90 lines, cut at [ANNOTATION] bytes. So: a short
     * first line, every failure's message and the frames in Send's code, the log, and last the full traces.
     */
    private fun report(failures: List<Throwable>, before: List<String>, after: List<String>): String {
        val headline = shorten(failures.first().toString().lineSequence().first(), 200, 1)
        val shown = failures.take(3)
        val frames = shown.map(::frames)
        val forMessages = ANNOTATION - LOG_AT_LEAST - 2 * cost(headline) - frames.sumOf(::cost)
        val summary = shown.indices.joinToString("\n") { i ->
            shorten(shown[i].toString(), forMessages / shown.size, 30 / shown.size) + "\n" + frames[i]
        }
        // What's left goes to the log; a quarter of it at most to what was logged while cleaning up.
        val room = ANNOTATION - 2 * cost(headline) - cost(summary) - 200
        val cleanup = newest(after, room / 4, 6)
        val test = newest(before, room - cost(cleanup.joinToString("\n")), 25 - cleanup.size)
        return buildString {
            appendLine(headline)
            appendLine(summary)
            if (failures.size > shown.size) appendLine("and ${failures.size - shown.size} more failure(s), below")
            appendLine("Telecom's log:")
            test.forEach(::appendLine)
            if (cleanup.isNotEmpty()) appendLine("Telecom's log during tearDown:")
            cleanup.forEach(::appendLine)
            appendLine("Full traces:")
            failures.forEach { append(it.stackTraceToString()) }
        }
    }

    /** Where it was thrown, the frames in Send's code (the failing test line among them), and the causes. */
    private fun frames(failure: Throwable): String {
        val trace = failure.stackTrace
        val own = trace.filter { it.className.startsWith("dev.send.") && !it.className.startsWith(TelecomEvidence::class.java.name + "$") }
        val causes = generateSequence(failure.cause) { it.cause }.take(2)
        return ((trace.take(2) + own.take(6)).distinct().map { shorten("\tat $it", 200, 1) } +
            causes.map { shorten("Caused by: $it".lineSequence().first(), 200, 1) }).joinToString("\n")
    }

    /** The bytes a text takes in the annotation, where a line break is written as "%0A". */
    private fun cost(text: String) = text.toByteArray().size + 2 * text.count { it == '\n' } + 3

    /** Cuts out the middle of a text that is too long: it starts with what failed and ends with the latest state. */
    private fun shorten(text: String, bytes: Int, lines: Int): String {
        val rows = text.trimEnd().lines()
        var result = if (rows.size <= lines) rows.joinToString("\n") else {
            (rows.take(lines / 2) + "…" + rows.takeLast((lines - 1) / 2)).joinToString("\n")
        }
        var keep = result.length
        val whole = result
        while (cost(result) > bytes && keep > 0) {
            keep = keep * 9 / 10
            result = whole.take(keep / 2) + "…" + whole.takeLast(keep / 2)
        }
        return result
    }

    /**
     * The newest lines that fit, in their order. Send's own are few and tell the most, so up to half the room is
     * theirs first: calls left over from earlier tests can make Telecom log a screenful that pushes them out.
     */
    private fun newest(lines: List<String>, bytes: Int, count: Int): List<String> {
        var used = 0
        val kept = sortedSetOf<Int>()
        fun keep(indices: List<Int>, upToBytes: Int, upToCount: Int) {
            for (i in indices.asReversed()) {
                if (i in kept) continue
                if (kept.size >= upToCount || used + cost(lines[i]) > upToBytes) return
                used += cost(lines[i])
                kept += i
            }
        }
        keep(lines.indices.filter { "/SendTelecom" in lines[it] }, bytes / 2, count / 2)
        keep(lines.indices.toList(), bytes, count)
        return kept.map { lines[it] }
    }

    /** What the system's Telecom, Core-Telecom and Send logged since [start] about calls and their audio devices. */
    private fun telecomLog(start: Long): List<Line> {
        val since = "%d.%03d".format(Locale.ROOT, start / 1000, start % 1000)
        return logcat("logcat -d -v time -v epoch -T $since Telecom:I CallsManager:I CallSession:I SendTelecom:I *:S")
            .mapNotNull { line ->
                val text = line.trim()
                // Anything without a time is logcat's own, such as "--------- beginning of main".
                val at = text.substringBefore(' ').toDoubleOrNull() ?: return@mapNotNull null
                // The server's "Telecom" tag says far more than fits.
                if ("/Telecom " in text && !TELLING.containsMatchIn(text)) return@mapNotNull null
                Line(Math.round(at * 1000), text.take(150))
            }
    }

    private companion object {
        /** report-problems.sh cuts at 6000 bytes. */
        const val ANNOTATION = 5900
        const val LOG_AT_LEAST = 1500
        val TELLING = Regex("CallEndpoint|CallAudioState|AudioRoute|addCall|TransactionalService|rror|xception|imed? ?out")

        fun shell(command: String): List<String> {
            val output = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
            return ParcelFileDescriptor.AutoCloseInputStream(output).bufferedReader().use { it.readLines() }
        }
    }
}
