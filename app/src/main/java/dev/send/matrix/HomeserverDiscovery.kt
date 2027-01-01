package dev.send.matrix

/**
 * Accepts whatever a person (or password manager) pastes as a server address:
 * a full URL (`https://matrix.example.org`), a bare server name (`reilly.asia`,
 * optionally with `:port`), or a Matrix ID (`@james:reilly.asia`, `@` optional).
 * Returns the server name, or null when the input is not in user-ID form.
 */
internal fun serverNameFromMxid(value: String): String? {
    val input = value.trim()
    if (input.startsWith("@")) {
        val colon = input.indexOf(':', 1)
        if (colon < 2 || colon == input.length - 1) return null
        return input.substring(colon + 1).takeIf { it.isValidServerName() }
    }
    // Tolerate a missing "@" sigil ("james:reilly.asia" -> "reilly.asia").
    // A "host:port" pair keeps numeric ports, so only a dotted, non-numeric
    // suffix counts as a server name.
    val colon = input.lastIndexOf(':')
    if (colon > 0 && "://" !in input && '/' !in input) {
        val suffix = input.substring(colon + 1)
        if (suffix.contains('.') && !suffix.all(Char::isDigit) && suffix.isValidServerName()) return suffix
    }
    return null
}

internal fun String.isValidServerName(): Boolean =
    isNotEmpty() && none { it.isWhitespace() || it == '/' || it == '?' || it == '#' || it == '@' }

/**
 * Password-manager path: when the server field is blank but the username is a
 * full Matrix ID, the server comes from the username.
 */
internal fun effectiveServerInput(homeserver: String, user: String): String =
    homeserver.trim().ifBlank { serverNameFromMxid(user).orEmpty() }

/** What a server lets people sign in with. */
internal data class SignInWays(
    val browser: Boolean,
    val password: Boolean,
    val qr: Boolean,
    /** With a code that Beeper emails; its own accounts only ([BeeperSignIn]). */
    val beeper: Boolean = false,
) {
    val any get() = browser || password || qr || beeper
    /** Nothing to choose between. */
    val onlyPassword get() = password && !browser && !qr && !beeper
}

/** Whether [value] says which server is meant, so that it can be asked how it signs people in. */
internal fun namesServer(value: String): Boolean {
    val input = value.trim()
    if (serverNameFromMxid(input) != null) return true
    return !input.startsWith("@") && ("://" in input || ('.' in input || ':' in input) && input.substringBefore('/').isValidServerName())
}

/** The Matrix ID in [value], with the `@` that may have been left out; null when it is only a server. */
internal fun typedMxid(value: String): String? {
    val input = value.trim()
    return if (serverNameFromMxid(input) != null) "@" + input.removePrefix("@") else null
}

/** How long a discovered homeserver is trusted without asking again: one sign-in, not a session. */
internal const val DISCOVERY_CACHE_MILLIS = 5 * 60_000L

/**
 * What asking a server once found out, kept so signing in does not ask it all again: the sign-in
 * screen resolves the well-known and reads the login details, and password and browser sign-in
 * then resolved and re-read the same answers before doing anything. [ways] is null until the
 * login details have actually been read, and [browser] null when the server offers no browser
 * sign-in or that has not been read yet; each is filled in only by the ask that read it.
 */
internal data class CachedDiscovery(
    val url: String,
    val ways: SignInWays? = null,
    val browser: BrowserSignIn? = null,
    val storedAtMillis: Long,
)

/**
 * The last few servers' [CachedDiscovery], by the exact input that was typed: no case-folding or
 * tidying, so a different spelling is a different server and is asked afresh. An entry lives
 * [DISCOVERY_CACHE_MILLIS] from when it was stored; a hit does not extend it, so a delegation
 * that moves is picked up within five minutes however often it is used meanwhile, and a failure
 * on a cached entry drops it ([invalidate]) so the retry asks again. Only answers a server
 * actually gave are put here: the `https://<server>` fallback for a name with no well-known
 * delegation is never cached, because it is also what a failed lookup looks like.
 */
internal class DiscoveryCache(
    private val ttlMillis: Long = DISCOVERY_CACHE_MILLIS,
    private val maxEntries: Int = 4,
) {
    private val entries = LinkedHashMap<String, CachedDiscovery>()

    fun get(input: String, nowMillis: Long): CachedDiscovery? = synchronized(entries) {
        val entry = entries[input] ?: return null
        if (nowMillis - entry.storedAtMillis !in 0 until ttlMillis) {
            entries.remove(input)
            return null
        }
        entry
    }

    /**
     * Stores what was just read for [input]. A part not read this time ([ways] or [browser] left
     * null) keeps what an earlier ask found for the same [url]; a different [url] starts over.
     */
    fun put(input: String, url: String, ways: SignInWays? = null, browser: BrowserSignIn? = null, nowMillis: Long) {
        synchronized(entries) {
            val before = entries[input]?.takeIf { it.url == url && nowMillis - it.storedAtMillis in 0 until ttlMillis }
            entries.remove(input)
            entries[input] = CachedDiscovery(
                url = url,
                ways = ways ?: before?.ways,
                browser = browser ?: before?.browser,
                storedAtMillis = nowMillis,
            )
            while (entries.size > maxEntries) entries.remove(entries.keys.first())
        }
    }

    fun invalidate(input: String) {
        synchronized(entries) { entries.remove(input) }
    }

    fun clear() {
        synchronized(entries) { entries.clear() }
    }
}
