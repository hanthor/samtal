package dev.send.matrix

/**
 * What an edit changes that the SDK shows without reading the event's JSON: its words, their formatted
 * form, whether it was edited at all, and the file it carries. Two conversions of one event with the
 * same fingerprint read the same extras out of its JSON, so the second need not read it again. An edit
 * that changes only what bridges added, leaving all of these as they were after an earlier edit, is the
 * one case this cannot see; it is read again once the entry is pushed out of the cache.
 */
internal data class EditFingerprint(
    val edited: Boolean,
    val body: String,
    val html: String?,
    val attachmentSource: String?,
)

/**
 * The parts of a timeline event that only its raw JSON holds — what bridges added, the media the SDK
 * can't read, a call-membership change — kept by event ID, so reopening a conversation, a timeline
 * reset, or a side timeline over the same messages reuses them instead of asking the SDK for every
 * event's JSON (`latestJson`, an FFI read) and parsing it again. The caches this replaces were keyed
 * by the SDK's item objects, which are new objects after any of those, and one of them grew without
 * bound for as long as a conversation stayed open.
 *
 * Bounded, least recently used first out: a miss only reads the JSON again, so eviction costs time,
 * never correctness. One fetch serves every part of an event that is asked for together. What is kept
 * is the parsed part, not the JSON itself.
 *
 * A fingerprint that differs from the one an entry was read under is an edit: the entry is dropped
 * and read afresh. An event that shows nothing an edit would change (the SDK couldn't parse it) is
 * not kept at all: its caller reads it afresh every conversion, with one fetch for both its parts.
 */
internal class LatestJsonCache(private val capacity: Int = DEFAULT_CAPACITY) {
    private class Entry(val fingerprint: Any?) {
        var extras: MessageExtras? = null
        var callChange: CallMemberChange? = null
        var callChangeRead = false
    }

    private val entries = object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>): Boolean = size > capacity
    }

    /** Drops everything, as on sign-out: another account's messages are not this one's to keep. */
    fun clear() = synchronized(this) { entries.clear() }

    /** How many events are kept; for tests. */
    internal val size: Int get() = synchronized(this) { entries.size }

    private fun entry(eventId: String, fingerprint: Any?): Entry {
        val kept = entries[eventId]
        if (kept != null && kept.fingerprint == fingerprint) return kept
        return Entry(fingerprint).also { entries[eventId] = it }
    }

    /** What bridges added to [eventId], read through [fetch] only on a miss. */
    fun extras(eventId: String?, fingerprint: Any?, fetch: () -> String?): MessageExtras {
        if (eventId == null) return fetch()?.let(::parseMessageExtras) ?: MessageExtras.NONE
        return synchronized(this) {
            val entry = entry(eventId, fingerprint)
            entry.extras ?: (fetch()?.let(::parseMessageExtras) ?: MessageExtras.NONE).also { entry.extras = it }
        }
    }

    /** A call-membership change, read through [fetch] only on a miss. State events are never edited. */
    fun callChange(eventId: String, fetch: () -> String?): CallMemberChange? = synchronized(this) {
        val entry = entry(eventId, fingerprint = CALL_MEMBER)
        if (!entry.callChangeRead) {
            entry.callChange = fetch()?.let(::callMemberChange)
            entry.callChangeRead = true
        }
        entry.callChange
    }

    companion object {
        /**
         * Events kept: a few screens of a conversation and the rooms either side of it. Modelled at
         * well under a kilobyte of parsed parts per plain message (most hold `MessageExtras.NONE`,
         * the shared empty value), so the bound is on count, not a memory risk.
         */
        const val DEFAULT_CAPACITY = 1024
        private const val CALL_MEMBER = "call-member"
    }
}
