package dev.send.matrix

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The version as in the release's name, such as 0.1.0-rc.23. */
internal fun appVersion(context: Context): String =
    runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "unknown version"

/** One line of the status, such as "Conversations in the list: 12". */
internal data class StatusLine(val label: String, val value: String)

/**
 * Takes out of a log what says who somebody is or lets somebody in. The same ID gets the same stand-in throughout
 * ("@user2"), so that what happened to a conversation can still be followed.
 */
internal class LogRedactor {
    private val standIns = HashMap<String, String>()
    private val counts = HashMap<String, Int>()

    private fun standIn(kind: String, value: String): String =
        standIns.getOrPut("$kind $value") { "$kind${counts.merge(kind, 1, Int::plus)}" }

    private fun server(host: String): String = standIn("server", host.lowercase())

    fun redact(text: String): String {
        var out = ESCAPED.replace(text) { ESCAPES.getValue(it.value.uppercase()) }
        out = MEDIA.replace(out, "mxc://(media)")
        out = URL.replace(out) { match ->
            val (scheme, host, path) = match.destructured
            // Elsewhere the path can be a secret, such as a push address.
            scheme + server(host.substringAfterLast('@')) + if (path.startsWith("/_matrix/")) path.substringBefore('?') else if (path.length > 1) "/(path)" else path
        }
        out = SECRET.replace(out) { "${it.groupValues[1]}(removed)" }
        out = BEARER.replace(out) { "${it.groupValues[1]}(removed)" }
        out = TOKEN.replace(out, "(token)")
        out = MATRIX_ID.replace(out) { match ->
            server(match.groupValues[3])
            standIn(SIGILS.getValue(match.groupValues[1]), match.value)
        }
        out = BARE_ID.replace(out) { standIn(SIGILS.getValue(it.groupValues[1]), it.value) }
        out = EMAIL.replace(out, "(e-mail)")
        out = KEY.replace(out, "(key)")
        // Servers named on their own, once an address told that they are one.
        for ((name, replacement) in standIns.filterKeys { it.startsWith("server ") }) {
            val host = name.removePrefix("server ")
            if ('.' in host) out = out.replace(host, replacement, ignoreCase = true)
        }
        return ADDRESS.replace(out, "(address)")
    }

    private companion object {
        val ESCAPES = mapOf("%21" to "!", "%23" to "#", "%24" to "$", "%40" to "@", "%3A" to ":")
        val ESCAPED = Regex("%(?:21|23|24|40|3A)", RegexOption.IGNORE_CASE)
        val SIGILS = mapOf("@" to "@user", "!" to "!room", "#" to "#alias", "$" to "\$event")
        val MEDIA = Regex("""mxc://[^\s"'<>),]+""")
        val URL = Regex("""(https?://)([^\s/"'<>),?]+)([^\s"'<>),]*)""")
        val SECRET = Regex(
            """((?:access_token|refresh_token|login_?token|password|passphrase|recovery_key|secret|pushkey|device_id|session_id)["']?\s*[=:]\s*(?:Some\()?["']?)[^\s"'&,)]+""",
            RegexOption.IGNORE_CASE,
        )
        val BEARER = Regex("""(bearer\s+)[^\s"',)]+""", RegexOption.IGNORE_CASE)
        val TOKEN = Regex("""\b(?:syt|mat|mct|mar|mcr)_[A-Za-z0-9_\-]{6,}""")
        val MATRIX_ID = Regex("""(?<![A-Za-z0-9])([@!#$])([^\s:"'<>(),/]+):([A-Za-z0-9.\-]+(?::\d+)?)""")
        /** IDs without a server: events, and conversations since room version 12. */
        val BARE_ID = Regex("""(?<![A-Za-z0-9])([!$])[A-Za-z0-9_\-+/]{43}""")
        val EMAIL = Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}""")
        val KEY = Regex("""(?<![A-Za-z0-9+/_\-])[A-Za-z0-9+/_\-]{43}=?(?![A-Za-z0-9+/_\-])""")
        val ADDRESS = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}\b""")
    }
}

/** Where the detailed logs are written, while they are on, and the copy that is shared. */
internal object DebugLogs {
    const val MAX_BYTES = 10L * 1024 * 1024
    const val MAX_AGE_SECONDS = 24L * 60 * 60
    private const val SHARED_LINES = 40_000

    /** Beside the app's own data, which isn't backed up. */
    fun dir(context: Context): File = context.filesDir.resolve("logs")

    fun clear(context: Context) {
        dir(context).deleteRecursively()
        context.cacheDir.resolve("logs").deleteRecursively()
    }

    /** What Android still has of this app's log: other apps' lines aren't given out. */
    private fun systemLog(): List<String> = try {
        val process = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", "8000").redirectErrorStream(true).start()
        val lines = process.inputStream.bufferedReader().use { it.readLines() }
        if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroy()
        lines
    } catch (error: java.io.IOException) {
        listOf("The system log can't be read: ${error.message}")
    }

    /** The newest [limit] lines of the [files], oldest first. */
    internal fun tail(files: List<File>, limit: Int): List<String> {
        val kept = ArrayDeque<String>()
        for (file in files.sortedBy { it.lastModified() }) file.useLines { lines ->
            for (line in lines) {
                kept.addLast(line)
                if (kept.size > limit) kept.removeFirst()
            }
        }
        return kept.toList()
    }

    internal fun report(status: List<StatusLine>, system: List<String>, detailed: List<String>): String {
        val redactor = LogRedactor()
        return buildString {
            appendLine("Samtal debug log")
            for (line in status) appendLine("${line.label}: ${redactor.redact(line.value)}")
            appendLine("\n---- System log ----")
            for (line in system) appendLine(redactor.redact(line))
            if (detailed.isNotEmpty()) {
                appendLine("\n---- Detailed log ----")
                for (line in detailed) appendLine(redactor.redact(line))
            }
        }
    }

    /** Writes the log to a file and has the person choose where it goes. */
    suspend fun share(context: Context, status: List<StatusLine>) {
        val intent = withContext(Dispatchers.IO) {
            val shared = context.cacheDir.resolve("logs").apply { deleteRecursively(); mkdirs() }
            val stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"))
            val file = shared.resolve("send-log-$stamp.txt")
            file.writeText(report(status, systemLog(), tail(dir(context).listFiles()?.filter { it.isFile }.orEmpty(), SHARED_LINES)))
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.media", file)
            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_SUBJECT, file.name)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri(null, uri) }
        }
        context.startActivity(Intent.createChooser(intent, "Share debug log"))
    }
}

/** This page is for when something is wrong, so it stands when the status can't be read, as while signing out. */
private suspend fun readStatus(status: suspend () -> List<StatusLine>): List<StatusLine> = try {
    status()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Exception) {
    listOf(StatusLine("Status", "Can't be read: ${failure.message ?: failure.javaClass.simpleName}"))
}

/** The version, how sync is doing, and the logs, for finding out what went wrong. */
@Composable
internal fun DeveloperOptionsPage(status: suspend () -> List<StatusLine>, onBack: () -> Unit, share: suspend (Context, List<StatusLine>) -> Unit = DebugLogs::share) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val settings = remember { SendSettings.get(context) }
    val detailed by settings.detailedLogs.collectAsState()
    var lines by remember { mutableStateOf<List<StatusLine>>(emptyList()) }
    var sharing by remember { mutableStateOf(false) }
    val system = remember {
        listOf(StatusLine("Version", appVersion(context)), StatusLine("Android", "${Build.VERSION.RELEASE} (${Build.MANUFACTURER} ${Build.MODEL})"))
    }
    LaunchedEffect(Unit) {
        while (true) {
            lines = readStatus(status)
            kotlinx.coroutines.delay(3_000)
        }
    }
    SettingsPage("Developer options", onBack, snackbar) {
        SettingsGroup(Modifier.padding(top = 4.dp)) {
            row {
                SettingsRow("Share debug log", if (sharing) "Collecting…" else "You choose where it goes", onClick = {
                    if (!sharing) scope.launch {
                        sharing = true
                        try {
                            share(context, system + readStatus(status))
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            android.util.Log.w("Send", "The log could not be shared", failure)
                            snackbar.showSnackbar("The log couldn't be shared.")
                        } finally {
                            sharing = false
                        }
                    }
                })
            }
            row {
                SettingsSwitchRow("Detailed logs", detailed, { on ->
                    settings.setDetailedLogs(on)
                    if (!on) scope.launch(Dispatchers.IO) { DebugLogs.clear(context) }
                }, summary = "Kept on this device for a day. Close and reopen Samtal after changing this.")
            }
        }
        Text(
            "IDs, server names, addresses and sign-in tokens are replaced in the shared log. Names of people or files can still be in it, so look it over before posting it in public.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 28.dp),
        )
        SettingsGroup(Modifier.padding(top = 16.dp)) {
            for (line in system + lines) row { SettingsRow(line.label, line.value) }
        }
    }
}
