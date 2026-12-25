package dev.send.matrix

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** [httpJson] tries again only while it has not reached the server: the emulator now and then loses a connect. */
@RunWith(AndroidJUnit4::class)
class HttpJsonTest {
    private class Connection(
        private val connectFailure: IOException? = null,
        private val readFailure: IOException? = null,
        private val status: Int = 200,
    ) : HttpURLConnection(URL("http://server.invalid/")) {
        val sent = ByteArrayOutputStream()
        var disconnected = false

        override fun connect() {
            connectFailure?.let { throw it }
            connected = true
        }

        // As the real one, which connects first if nothing has yet.
        override fun getOutputStream() = sent.also { if (!connected) connect() }

        override fun getResponseCode(): Int {
            if (!connected) connect()
            readFailure?.let { throw it }
            return status
        }

        override fun getInputStream() = """{"answer":"yes"}""".byteInputStream()

        override fun getErrorStream() = "no".byteInputStream()

        override fun disconnect() {
            disconnected = true
        }

        override fun usingProxy() = false
    }

    private val opened = mutableListOf<Connection>()

    /** Sends a request over [connections], one for each attempt. */
    private fun post(vararg connections: Connection) =
        httpJson("POST", "http://server.invalid/", null, JSONObject().put("say", "hello")) { connections[opened.size].also { opened += it } }

    @Test
    fun aConnectThatFailsIsTriedAgainOnANewConnection() {
        val answer = post(Connection(SocketTimeoutException()), Connection(ConnectException()), Connection())
        assertEquals("yes", answer.getString("answer"))
        assertEquals(listOf("", "", """{"say":"hello"}"""), opened.map { it.sent.toString() })
        assertTrue(opened.all { it.disconnected })
    }

    @Test
    fun theThirdFailedConnectIsTheLast() {
        val last = SocketTimeoutException("third")
        val thrown = assertThrows(SocketTimeoutException::class.java) {
            post(Connection(SocketTimeoutException()), Connection(SocketTimeoutException()), Connection(last), Connection())
        }
        assertSame(last, thrown)
        assertEquals(3, opened.size)
    }

    @Test
    fun aRequestThatMayHaveArrivedIsNotSentAgain() {
        assertThrows(SocketTimeoutException::class.java) { post(Connection(readFailure = SocketTimeoutException()), Connection()) }
        assertEquals(1, opened.size)
        opened.clear()
        assertThrows(IllegalStateException::class.java) { post(Connection(status = 503), Connection()) }
        assertEquals(1, opened.size)
    }
}
