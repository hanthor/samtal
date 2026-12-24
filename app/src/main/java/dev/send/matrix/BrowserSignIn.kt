package dev.send.matrix

import android.net.Uri
import org.matrix.rustcomponents.sdk.OAuthConfiguration

/** Where the browser returns to after signing in by SSO (`m.login.sso`). */
internal const val SSO_REDIRECT_URI = "dev.send.matrix://sso/callback"

/** Who Send says it is on an OAuth server; [OAUTH_REDIRECT_URI] has to belong to it. */
internal const val OAUTH_CLIENT_URI = "https://hanthor.github.io/send-android/"

/**
 * Where the browser returns to on an OAuth server. Matrix Authentication Service only registers an app whose redirect
 * has the reversed host of its [OAUTH_CLIENT_URI] as scheme, followed by a path and no host (RFC 8252).
 */
internal const val OAUTH_REDIRECT_URI = "io.github.hanthor.send:/oauth"

internal fun oauthConfiguration() = OAuthConfiguration(
    clientName = "Samtal",
    redirectUri = OAUTH_REDIRECT_URI,
    clientUri = OAUTH_CLIENT_URI,
    logoUri = null,
    tosUri = null,
    policyUri = null,
    staticRegistrations = emptyMap(),
)

internal enum class BrowserSignIn { OAuth, Sso }

/** How to sign in through the browser. A server with both, such as one with a bridge for old apps, prefers OAuth. */
internal fun browserSignIn(oauth: Boolean, sso: Boolean): BrowserSignIn = when {
    oauth -> BrowserSignIn.OAuth
    sso -> BrowserSignIn.Sso
    else -> error("This server doesn't sign in through the browser. Use your username and password.")
}

/** Whether [uri] is the browser coming back from signing in. */
internal fun isSignInCallback(uri: Uri): Boolean = listOf(SSO_REDIRECT_URI, OAUTH_REDIRECT_URI).any { expected ->
    val redirect = Uri.parse(expected)
    uri.scheme == redirect.scheme && uri.authority == redirect.authority && uri.path == redirect.path
}

/** The account whose sign-in is open in the browser; the callback says nothing about whom it is for. */
internal object BrowserSignIns {
    @Volatile var waiting: String? = null
        private set

    fun began(accountId: String) { waiting = accountId }

    fun ended(accountId: String) { if (waiting == accountId) waiting = null }
}
