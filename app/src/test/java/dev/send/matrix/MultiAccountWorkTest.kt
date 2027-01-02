package dev.send.matrix

import dev.send.matrix.notifications.accountsNeedingBackgroundSync
import dev.send.matrix.notifications.accountsNeedingPushCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The multi-account fan-outs: periodic workers open only the accounts that need them, chat settings of an account
 * that isn't on screen back off, and keeping other accounts up coalesces instead of queueing.
 */
class MultiAccountWorkTest {
    private data class Account(val id: String, val signedIn: Boolean, val endpoint: Boolean)

    // One of five accounts has no push; the other four are woken by theirs.
    private val accounts = listOf(
        Account("shown", signedIn = true, endpoint = true),
        Account("work", signedIn = true, endpoint = true),
        Account("club", signedIn = true, endpoint = true),
        Account("family", signedIn = true, endpoint = true),
        Account("beeper", signedIn = true, endpoint = false),
    )

    @Test
    fun backgroundSyncOpensOnlyAccountsWithoutPush() {
        val needing = accountsNeedingBackgroundSync(accounts, signedIn = { it.signedIn }, hasEndpoint = { it.endpoint })
        assertEquals(listOf("beeper"), needing.map { it.id })
    }

    @Test
    fun backgroundSyncOpensNobodyWhenEveryAccountHasPush() {
        val all = accounts.map { it.copy(endpoint = true) }
        assertTrue(accountsNeedingBackgroundSync(all, signedIn = { it.signedIn }, hasEndpoint = { it.endpoint }).isEmpty())
    }

    @Test
    fun pushCheckOpensOnlyAccountsWithAnEndpoint() {
        val needing = accountsNeedingPushCheck(accounts, signedIn = { it.signedIn }, hasEndpoint = { it.endpoint })
        assertEquals(listOf("shown", "work", "club", "family"), needing.map { it.id })
    }

    @Test
    fun signedOutAccountsAreOpenedByNeitherWorker() {
        val signedOut = listOf(
            Account("gone-with-endpoint", signedIn = false, endpoint = true),
            Account("gone-without", signedIn = false, endpoint = false),
        )
        assertTrue(accountsNeedingBackgroundSync(signedOut, signedIn = { it.signedIn }, hasEndpoint = { it.endpoint }).isEmpty())
        assertTrue(accountsNeedingPushCheck(signedOut, signedIn = { it.signedIn }, hasEndpoint = { it.endpoint }).isEmpty())
    }

    @Test
    fun chatSettingsOnScreenNeverBackOff() {
        var wait = CHAT_SETTINGS_FOLLOW_MS
        repeat(10) { wait = chatSettingsFollowDelay(wait, changed = false, onScreen = true) }
        assertEquals(CHAT_SETTINGS_FOLLOW_MS, wait)
    }

    @Test
    fun chatSettingsOffScreenDoubleToTheCapAndResetOnChange() {
        var wait = CHAT_SETTINGS_FOLLOW_MS
        val waits = mutableListOf<Long>()
        repeat(6) {
            wait = chatSettingsFollowDelay(wait, changed = false, onScreen = false)
            waits += wait
        }
        assertEquals(listOf(20_000L, 40_000L, 80_000L, 120_000L, 120_000L, 120_000L), waits)
        assertEquals(CHAT_SETTINGS_FOLLOW_MS, chatSettingsFollowDelay(wait, changed = true, onScreen = false))
    }

    @Test
    fun chatSettingsFailuresBackOffOnScreenToo() {
        // A failed reading used to start the wait over, on screen and off: 360 readings an hour per
        // account for as long as it kept failing. It now doubles to the cap (30 an hour), and the first
        // reading that works again is back at the on-screen rate, so recovery shows at once.
        var wait = CHAT_SETTINGS_FOLLOW_MS
        val waits = mutableListOf<Long>()
        repeat(6) {
            wait = chatSettingsFollowDelay(wait, changed = false, onScreen = true, failed = true)
            waits += wait
        }
        assertEquals(listOf(20_000L, 40_000L, 80_000L, 120_000L, 120_000L, 120_000L), waits)
        assertEquals(CHAT_SETTINGS_FOLLOW_MS, chatSettingsFollowDelay(wait, changed = false, onScreen = true))
        assertEquals(CHAT_SETTINGS_FOLLOW_MS, chatSettingsFollowDelay(wait, changed = true, onScreen = false))
    }

    @Test
    fun widgetRowsAreWorkedOutOnlyForTheAccountThatChanged() {
        // The all-accounts widget re-worked-out (and re-sealed) every account's rows whenever any one
        // changed. Unchanged inputs — the same objects the state flows hold — keep their rows.
        val cache = WidgetAccountCache()
        val roomsA = listOf("a")
        val roomsB = listOf("b")
        var computed = 0
        fun rows(id: String, rooms: List<String>) = cache.rows(id, rooms, emptySet<String>()) {
            computed++
            listOf(WidgetConversation("!$id:x", id, "", null, 0))
        }
        // Note: emptySet() is one shared object, as the flows' initial values are.
        assertEquals("a", rows("a", roomsA).single().name)
        assertEquals("b", rows("b", roomsB).single().name)
        assertEquals(2, computed)
        // A changes; B's rows come from the cache, and A's are worked out anew.
        assertEquals("b", rows("b", roomsB).single().name)
        assertEquals(2, computed)
        rows("a", listOf("a", "new"))
        assertEquals(3, computed)
        // An equal but new list is a change as far as identity can tell, so it is worked out anew:
        // the flows replace their values rather than changing them in place.
        rows("b", listOf("b"))
        assertEquals(4, computed)
    }

    @Test
    fun keepUpCoalescesABurstIntoOneOwedRun() {
        val gate = KeepUpGate()
        assertTrue(gate.tryStart("work"))
        // Resumes and switches while that run is going: one more run is owed, not one per ask.
        assertFalse(gate.tryStart("work"))
        assertFalse(gate.tryStart("work"))
        assertFalse(gate.tryStart("work"))
        assertTrue("the owed run goes now", gate.finish("work"))
        assertFalse("and nothing further is owed", gate.finish("work"))
        assertTrue("a later ask starts afresh", gate.tryStart("work"))
    }

    @Test
    fun keepUpRunsAccountsIndependentlyAndForgetsACancelledRun() {
        val gate = KeepUpGate()
        assertTrue(gate.tryStart("work"))
        assertTrue(gate.tryStart("club"))
        assertFalse(gate.finish("club"))
        gate.abandon("work")
        assertTrue(gate.tryStart("work"))
        assertFalse(gate.finish("work"))
    }
}
