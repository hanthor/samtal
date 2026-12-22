package dev.send.matrix

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What signing in needs outside the SDK: the class that checks certificates for it, and a way back from the browser. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ServerCertificatesTest {
    @Test
    fun theSdkFindsTheClassThatChecksCertificates() {
        // What rustls-platform-verifier's Rust half asks JNI for.
        val method = Class.forName("org.rustls.platformverifier.CertificateVerifier").getDeclaredMethod(
            "verifyCertificateChain", Context::class.java, String::class.java, String::class.java, Array<String>::class.java,
            ByteArray::class.java, Long::class.javaPrimitiveType, Array<ByteArray>::class.java,
        )
        assertTrue(Modifier.isStatic(method.modifiers))
        assertEquals("org.rustls.platformverifier.VerificationResult", method.returnType.name)
        assertEquals("int", method.returnType.getDeclaredField("code").type.name)
        assertEquals("java.lang.String", method.returnType.getDeclaredField("message").type.name)
    }

    @Test
    fun releaseBuildsKeepIt() {
        val rules = generateSequence(File("").absoluteFile) { it.parentFile }.map { it.resolve("app/proguard-rules.pro") }.first { it.isFile }.readLines()
        assertTrue(rules.any { it.startsWith("-keep") && "class org.rustls.platformverifier.** { *; }" in it })
    }

    @Test
    fun anOAuthServerAcceptsSendsRedirect() {
        // Matrix Authentication Service's policy for native apps (client_registration.rego).
        val client = Uri.parse(OAUTH_CLIENT_URI)
        val redirect = Uri.parse(oauthConfiguration().redirectUri)
        assertEquals("https", client.scheme)
        val host = checkNotNull(client.host).split(".").reversed()
        assertEquals(host, checkNotNull(redirect.scheme).split(".").take(host.size))
        assertEquals("no host", null, redirect.authority)
        assertEquals("/oauth", redirect.path)
    }

    @Test
    fun theBrowserComesBackToSend() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        for (callback in listOf("$OAUTH_REDIRECT_URI?code=abc&state=xyz", "$OAUTH_REDIRECT_URI?error=access_denied&state=xyz", "$SSO_REDIRECT_URI?loginToken=abc")) {
            assertTrue(callback, isSignInCallback(Uri.parse(callback)))
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(callback)).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(context.packageName)
            assertEquals(callback, MainActivity::class.java.name, context.packageManager.resolveActivity(intent, 0)?.activityInfo?.name)
        }
        assertFalse(isSignInCallback(Uri.parse("io.github.hanthor.send:/other")))
        assertFalse(isSignInCallback(Uri.parse("io.github.hanthor.send://evil/oauth")))
        assertFalse(isSignInCallback(Uri.parse("https://sso/callback")))
    }

    @Test
    fun theServerDecidesHowTheBrowserSignsIn() {
        assertEquals(BrowserSignIn.OAuth, browserSignIn(oauth = true, sso = false))
        assertEquals(BrowserSignIn.OAuth, browserSignIn(oauth = true, sso = true))
        assertEquals(BrowserSignIn.Sso, browserSignIn(oauth = false, sso = true))
        assertThrows(IllegalStateException::class.java) { browserSignIn(oauth = false, sso = false) }
    }
}
