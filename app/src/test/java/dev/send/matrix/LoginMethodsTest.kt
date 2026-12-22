package dev.send.matrix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoginMethodsTest {
    @Test
    fun oauthIsPreferredEvenWhenSsoIsAlsoListed() {
        // matrix.org advertises both; the OAuth flow is the one that works with MAS.
        assertEquals(BrowserLogin.OAuth, chooseBrowserLogin(LoginMethods(oauth = true, sso = true, password = true)))
    }

    @Test
    fun masServerWithoutSsoFlowUsesOAuth() {
        // matrix.reilly.asia: /login lists password + token only, auth_metadata is present.
        assertEquals(BrowserLogin.OAuth, chooseBrowserLogin(LoginMethods(oauth = true, sso = false, password = true)))
    }

    @Test
    fun legacySynapseSsoFallsBackToSso() {
        assertEquals(BrowserLogin.Sso, chooseBrowserLogin(LoginMethods(oauth = false, sso = true, password = false)))
    }

    @Test
    fun passwordOnlyServerHasNoBrowserLogin() {
        assertNull(chooseBrowserLogin(LoginMethods(oauth = false, sso = false, password = true)))
    }

    @Test
    fun passwordIsBlockedOnlyWhenAnotherMethodIsOfferedWithoutIt() {
        assertTrue(passwordLoginAllowed(LoginMethods(oauth = false, sso = false, password = true)))
        assertTrue(passwordLoginAllowed(LoginMethods(oauth = true, sso = false, password = true)))
        assertTrue("unknown flows: let the server answer", passwordLoginAllowed(LoginMethods(false, false, false)))
        assertFalse(passwordLoginAllowed(LoginMethods(oauth = true, sso = false, password = false)))
    }

    @Test
    fun redirectMatchesOnlyTheRegisteredCallback() {
        assertTrue(isLoginRedirect("dev.send.matrix", "sso", "/callback"))
        assertFalse(isLoginRedirect("https", "sso", "/callback"))
        assertFalse(isLoginRedirect("dev.send.matrix", "other", "/callback"))
        assertFalse(isLoginRedirect("dev.send.matrix", "sso", "/x"))
        assertFalse(isLoginRedirect(null, null, null))
        assertEquals("dev.send.matrix://sso/callback", LOGIN_REDIRECT_URI)
    }
}
