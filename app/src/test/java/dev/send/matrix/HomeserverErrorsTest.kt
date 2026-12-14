package dev.send.matrix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeserverErrorsTest {
    @Test fun wellKnownBaseUrlIsRead() {
        assertEquals("https://matrix.reilly.asia", parseWellKnownBaseUrl("""{"m.homeserver":{"base_url":" https://matrix.reilly.asia "}}"""))
    }

    @Test fun wellKnownWithoutUsableBaseUrlIsNull() {
        assertNull(parseWellKnownBaseUrl(""))
        assertNull(parseWellKnownBaseUrl("not json"))
        assertNull(parseWellKnownBaseUrl("""{"m.identity_server":{}}"""))
        assertNull(parseWellKnownBaseUrl("""{"m.homeserver":{"base_url":"  "}}"""))
        assertNull(parseWellKnownBaseUrl(" ".repeat(10) + "{".repeat(70000)))
    }

    @Test fun unknownHostIsExplained() {
        val text = explainConnectionFailure("x.example", java.net.UnknownHostException("x.example"), null, "boom")
        assertTrue(text.startsWith("The name x.example couldn't be looked up"))
        assertTrue("Matrix engine: boom" in text)
    }

    @Test fun certificateProblemsAreExplained() {
        val text = explainConnectionFailure("x.example", javax.net.ssl.SSLHandshakeException("Trust anchor for certification path not found"), null, "")
        assertTrue("doesn't trust x.example's certificate" in text)
    }

    @Test fun androidReachesButRustlsDoesNot() {
        assertTrue("rustls" in explainConnectionFailure("x.example", null, 200, ""))
    }

    @Test fun nonMatrixAnswerIsNamed() {
        assertTrue("HTTP 404" in explainConnectionFailure("x.example", null, 404, ""))
    }

    @Test fun timeoutsAreConnectivity() {
        assertTrue("couldn't connect" in explainConnectionFailure("x.example", java.net.SocketTimeoutException("t"), null, ""))
    }
}
