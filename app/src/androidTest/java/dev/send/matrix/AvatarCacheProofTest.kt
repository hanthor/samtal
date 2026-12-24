package dev.send.matrix

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Measures only: how often Send asks the homeserver for its pictures, counted on the wire between the two. */
@RunWith(AndroidJUnit4::class)
class AvatarCacheProofTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    /** Passes everything on to Synapse and keeps what the app sent. */
    private class Wire : AutoCloseable {
        private val server = ServerSocket(8008, 50, InetAddress.getByName("127.0.0.1"))
        private val sent = ArrayList<ByteArrayOutputStream>()
        val url = "http://127.0.0.1:${server.localPort}"

        init {
            thread(isDaemon = true) {
                while (true) {
                    val app = try { server.accept() } catch (closed: java.io.IOException) { return@thread }
                    val synapse = Socket("10.0.2.2", 8008)
                    val log = ByteArrayOutputStream().also { synchronized(sent) { sent += it } }
                    pass(app, synapse, log)
                    pass(synapse, app, null)
                }
            }
        }

        private fun pass(from: Socket, to: Socket, log: ByteArrayOutputStream?) = thread(isDaemon = true) {
            runCatching {
                val buffer = ByteArray(16_384)
                while (true) {
                    val count = from.getInputStream().read(buffer)
                    if (count < 0) break
                    if (log != null) synchronized(log) { log.write(buffer, 0, count) }
                    to.getOutputStream().write(buffer, 0, count)
                    to.getOutputStream().flush()
                }
            }
            runCatching { from.close() }
            runCatching { to.close() }
        }

        fun thumbnails(): Int = synchronized(sent) { sent.toList() }.sumOf { log ->
            Regex("GET [^ ]*/thumbnail/").findAll(synchronized(log) { String(log.toByteArray(), Charsets.ISO_8859_1) }).count()
        }

        override fun close() = server.close()
    }

    private fun upload(token: String, color: Int): String {
        val png = ByteArrayOutputStream().also { out ->
            val picture = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
            for (x in 0 until 256) for (y in 0 until 256) picture.setPixel(x, y, (0xff000000.toInt()) or ((x * 7 + color) and 255 shl 16) or ((y * 5) and 255 shl 8) or ((x * y + color * 31) and 255))
            picture.compress(Bitmap.CompressFormat.PNG, 100, out)
        }.toByteArray()
        val connection = URL("$SYNAPSE_URL/_matrix/media/v3/upload?filename=a.png").openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Authorization", "Bearer $token")
        connection.setRequestProperty("Content-Type", "image/png")
        connection.outputStream.use { it.write(png) }
        check(connection.responseCode == 200) { "upload: ${connection.responseCode} ${connection.errorStream?.bufferedReader()?.readText()}" }
        return JSONObject(connection.inputStream.bufferedReader().readText()).getString("content_uri")
    }

    @Test
    fun howOftenPicturesAreFetched() = runBlocking(Dispatchers.IO) {
        val token = httpJson(
            "POST", "$SYNAPSE_URL/_matrix/client/v3/login", null,
            JSONObject().put("type", "m.login.password").put("password", DEMO_PASSWORD)
                .put("identifier", JSONObject().put("type", "m.id.user").put("user", BOB)),
        ).getString("access_token")
        val pictures = List(PICTURES) { upload(token, it) }
        val single = upload(token, 200)
        val media = accountMediaDir(context, FIRST_ACCOUNT)
        fun files() = media.walk().filter { it.isFile }.toList()
        Wire().use { wire ->
            val repository = MatrixRepository.get(context)
            repository.passwordLogin(wire.url, ALICE, DEMO_PASSWORD)
            suspend fun step(name: String, load: suspend () -> List<Bitmap?>) {
                val before = wire.thumbnails()
                val start = System.nanoTime()
                val loaded = load()
                val millis = (System.nanoTime() - start) / 1_000_000
                Thread.sleep(500)
                Log.i(TAG, "$name: asked for ${loaded.size}, shown ${loaded.count { it != null }}, fetched from the server ${wire.thumbnails() - before}, $millis ms, files of Send's own ${files().size} (${files().sumOf { it.length() }} bytes)")
            }
            suspend fun all() = pictures.map { async { repository.avatarBitmap(it, 96) } }.awaitAll()
            suspend fun restart() {
                repository.close()
                check(repository.restore()) { "not restored" }
            }
            step("first time") { all() }
            step("again") { all() }
            for (round in 1..3) {
                restart()
                step("after restart $round") { all() }
            }
            step("eight at once") { List(8) { async { repository.avatarBitmap(single, 96) } }.awaitAll() }
            files().forEach { it.writeBytes(ByteArray(500) { 7 }) }
            step("files spoiled, 1st") { all() }
            step("files spoiled, 2nd") { all() }
            repository.logout()
            Log.i(TAG, "signed out: files left ${files().size}, folder there ${media.exists()}, store there ${context.filesDir.resolve(MatrixRepository.STORE_DIR).exists()}")
            Thread.sleep(1_000)
            assertEquals(0, files().size)
        }
    }

    private companion object {
        const val TAG = "AvatarProof"
        const val PICTURES = 40
    }
}
