package dev.send.matrix

/**
 * Which send-queue updates belong to the [expected] messages one caller is about to queue, so that caller waits for
 * its own messages and no others. Counting any `SentEvent` in the room — as this replaced — let a busy queue
 * draining older messages report success before the caller's message had gone anywhere (and a resend after that
 * false success sends it twice), and let another message's permanent failure fail the caller.
 *
 * The SDK gives the caller no transaction ID for what it queues (`SendHandle` exposes none), so ours are recognised
 * by elimination: subscribing replays a `NewLocalEvent` for every echo already queued, those are [onQueued] before
 * [arm], and the next [expected] new echoes after arming are taken as ours. A message queued by someone else in
 * that same moment can still be mistaken for ours; a queue that was already busy before we subscribed cannot.
 *
 * A send that fails before it is ever queued — answering in a conversation this account isn't in — reports its
 * error with no echo before it, so an unknown transaction that is not one of the already-queued ones is claimed
 * the same way when it errors or is sent, while a slot is still free.
 */
internal class SendConfirmation(private val expected: Int) {
    private val alreadyQueued = mutableSetOf<String>()
    private val ours = mutableSetOf<String>()
    private val sent = mutableSetOf<String>()
    private var armed = false

    /** A local echo appeared: one that was already queued before [arm], or one of the [expected] we are sending. */
    @Synchronized
    fun onQueued(transactionId: String) {
        if (!armed) alreadyQueued += transactionId
        else if (transactionId !in alreadyQueued && ours.size < expected) ours += transactionId
    }

    /** The subscription's replay of already-queued echoes is done; what is queued next is ours. */
    @Synchronized
    fun arm() {
        armed = true
    }

    /** Whether [transactionId] is one of ours, claiming it if it is new and a slot is still free (see above). */
    @Synchronized
    fun isOurs(transactionId: String): Boolean {
        if (transactionId in alreadyQueued) return false
        if (transactionId !in ours && ours.size < expected) ours += transactionId
        return transactionId in ours
    }

    /** One of ours reached the homeserver; true once all [expected] have. */
    @Synchronized
    fun onSent(transactionId: String): Boolean {
        if (isOurs(transactionId)) sent += transactionId
        return sent.size >= expected
    }
}
