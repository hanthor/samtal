package dev.send.matrix

/** What a homeserver offers for signing in, as reported by the SDK's `homeserverLoginDetails()`. */
internal data class LoginMethods(val oauth: Boolean, val sso: Boolean, val password: Boolean)

/** The browser-based sign-in to start for a homeserver. */
internal enum class BrowserLogin { OAuth, Sso }

/**
 * Picks the browser sign-in for a server. Servers with next-gen auth (Matrix Authentication Service) advertise
 * OAuth and often no `m.login.sso` flow at all, so OAuth is preferred; the legacy SSO redirect is the fallback.
 * Returns null when the server only offers a password.
 */
internal fun chooseBrowserLogin(methods: LoginMethods): BrowserLogin? = when {
    methods.oauth -> BrowserLogin.OAuth
    methods.sso -> BrowserLogin.Sso
    else -> null
}

internal const val NO_BROWSER_LOGIN_MESSAGE =
    "This server only supports username and password sign-in. Use \"Use username and password\" below."

internal const val NO_PASSWORD_LOGIN_MESSAGE =
    "This server doesn't accept passwords in the app. Use \"Continue with SSO\" instead."

/** Whether a password sign-in is worth attempting; false only when the server clearly doesn't offer it. */
internal fun passwordLoginAllowed(methods: LoginMethods): Boolean = methods.password || (!methods.oauth && !methods.sso)

/** The callback the browser sign-in returns to (the manifest's intent filter). */
internal const val LOGIN_REDIRECT_URI = "dev.send.matrix://sso/callback"

/** True for the redirect Send registered, with a code/token or an error in it. */
internal fun isLoginRedirect(scheme: String?, host: String?, path: String?): Boolean =
    scheme == "dev.send.matrix" && host == "sso" && path == "/callback"
