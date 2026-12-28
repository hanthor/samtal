package dev.send.matrix

import android.content.Context
import android.content.ContextWrapper
import androidx.work.workDataOf
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlainApplication::class)
class AccountsTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()

    /** What the released Send with one account leaves on a phone. */
    @Before
    fun anOlderSend() {
        put(File(app.filesDir, "matrix/data/matrix-sdk-crypto.sqlite3"), "room keys")
        put(File(app.filesDir, "matrix/data/matrix-sdk-state.sqlite3"), "state")
        put(File(app.filesDir, "matrix/search-index/meta"), "index")
        put(File(app.filesDir, "scheduled/one/0/photo.jpg"), "photo")
        preferences(app, "matrix_session_locator", "sdk_session" to "sealed session", "sdk_store_key" to "sealed key", "sealed_drafts" to "sealed drafts")
        preferences(app, "sealed_drafts", "value" to "sealed drafts")
        preferences(app, "sealed_room_marks", "value" to "sealed marks")
        preferences(app, "sealed_unread_threads", "value" to "sealed threads")
        preferences(app, "sealed_widget", "value" to "sealed widget")
        preferences(app, "scheduled_messages", "messages" to """[{"id":"one","roomId":"!a:x","text":"Later","sendAt":1}]""")
        preferences(app, "message_reminders", "reminders" to "[]")
        preferences(app, "live_location", "shares" to "[]")
        preferences(app, "send_push", "endpoint" to "https://push")
        preferences(app, "send_notifications", "notified_events" to "\$a")
        preferences(app, "quiet_hours", "@alice:example.org" to "{}")
        app.getSharedPreferences("nudges", Context.MODE_PRIVATE).edit().putBoolean("reply", false).putLong("dismissed:!a:x", 1).commit()
    }

    private fun put(file: File, text: String) {
        file.parentFile?.mkdirs()
        file.writeText(text)
    }

    private fun preferences(context: Context, name: String, vararg values: Pair<String, String>) {
        context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().apply { values.forEach { (key, value) -> putString(key, value) } }.commit()
    }

    /** Every file and preference of the first account, with its contents. */
    private fun firstAccount(): Map<String, String> {
        val files = listOf("matrix", "scheduled").flatMap { app.filesDir.resolve(it).walkTopDown().filter(File::isFile) }.associate { it.relativeTo(app.filesDir).path to it.readText() }
        val names = listOf("matrix_session_locator", "scheduled_messages", "message_reminders", "live_location", "send_push", "send_notifications", "quiet_hours", "nudges", "sealed_drafts", "sealed_room_marks", "sealed_unread_threads", "sealed_widget")
        return files + names.associateWith { app.getSharedPreferences(it, Context.MODE_PRIVATE).all.toSortedMap().toString() }
    }

    /** Data of another account, as signing it in and using it would leave. */
    private fun fill(id: String, session: Boolean = true) {
        val account = AccountContext(app, id)
        put(account.filesDir.resolve("matrix/data/matrix-sdk-crypto.sqlite3"), "keys of $id")
        put(accountMediaDir(app, id).resolve("abc/photo.jpg"), "photo of $id")
        preferences(account, "matrix_session_locator", "sdk_store_key" to "key of $id")
        if (session) preferences(account, "matrix_session_locator", "sdk_session" to "session of $id")
        preferences(account, "scheduled_messages", "messages" to "[]")
        // Each sealed value's own file, suffixed with the account like every other preferences file.
        preferences(account, "sealed_drafts", "value" to "drafts of $id")
        preferences(account, "sealed_widget", "value" to "widget of $id")
    }

    private fun leftOf(id: String): List<String> =
        app.dataDir.walkTopDown().filter { it.isFile && id in it.path }.map { it.path }.toList() +
            listOfNotNull(app.filesDir.resolve("accounts/$id").takeIf { it.exists() }?.path)

    @Test
    fun scheduledMessagesAndRemindersStayWithTheirAccount() {
        androidx.work.WorkManager.initialize(app, androidx.work.Configuration.Builder().build())
        val other = AccountContext(app, "0123456789ab")
        val later = System.currentTimeMillis() + 3_600_000
        val mine = ScheduledMessages.get(app).also { it.clear() }
        val theirs = ScheduledMessages.get(other)
        assertTrue("nothing of the first account shows", theirs.messages.value.isEmpty())
        val photo = File(app.cacheDir, "photo.jpg").also { put(it, "theirs") }
        mine.schedule("!a:x", "from me", later)
        val sent = theirs.schedule("!a:x", "from them", later, listOf(SharedFile(photo, "photo.jpg", "image/jpeg")))
        assertEquals(listOf("from me"), mine.forRoom("!a:x").map { it.text })
        assertEquals(listOf("from them"), theirs.forRoom("!a:x").map { it.text })
        assertTrue("0123456789ab" in sent.attachments.single().path)
        // An ID of the other account is nobody's here.
        mine.cancel(sent.id)
        assertEquals(1, theirs.messages.value.size)

        val reminder = MessageReminder("!a:x", "\$e", "Maya", "Call back", later)
        MessageReminders.get(app).set(reminder)
        assertTrue(MessageReminders.get(other).reminders.value.isEmpty())
        MessageReminders.get(other).set(reminder.copy(text = "Theirs"))
        MessageReminders.get(other).clear()
        theirs.clear()
        assertEquals(listOf("Call back"), MessageReminders.get(app).reminders.value.map { it.text })
        assertEquals(listOf("from me"), mine.messages.value.map { it.text })
    }

    private class Killed : RuntimeException()

    /**
     * Runs [change] with the process ending after its first, second, … durable step, and after none; [check] then
     * sees what the next start of the app makes of it.
     */
    private fun interruptedEverywhere(prepare: (AccountRegistry) -> Unit = {}, change: (AccountRegistry) -> Unit, check: (AccountRegistry, killedAt: Int?) -> Unit): Int {
        for (at in 1..100) {
            app.filesDir.resolve("accounts").deleteRecursively()
            app.getSharedPreferences(AccountRegistry.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
            anOlderSend()
            prepare(AccountRegistry(app))
            var steps = 0
            val killed = try {
                change(AccountRegistry(app) { if (++steps == at) throw Killed() })
                false
            } catch (_: Killed) {
                true
            }
            check(AccountRegistry(app), at.takeIf { killed })
            if (!killed) return at - 1
        }
        error("The change never finished")
    }

    @Test
    fun anUpdateLeavesTheAccountWhereItIs() {
        val before = firstAccount()
        val files = app.dataDir.walkTopDown().filter(File::isFile).toSet()
        val state = AccountRegistry(app).state.value
        assertEquals(listOf(FIRST_ACCOUNT), state.accounts.map { it.id })
        assertEquals(FIRST_ACCOUNT, state.activeId)
        assertEquals(before, firstAccount())
        assertEquals("nothing is moved, copied or written", files, app.dataDir.walkTopDown().filter(File::isFile).toSet())
        // The first account's names are those the older Send used.
        val first = AccountContext(app, FIRST_ACCOUNT)
        assertEquals(app.filesDir, first.filesDir)
        assertEquals("sealed session", first.getSharedPreferences("matrix_session_locator", Context.MODE_PRIVATE).getString("sdk_session", null))
        assertEquals("send.matrix.store-key", storeKeyAlias(FIRST_ACCOUNT))
        assertEquals(app.cacheDir.resolve("media"), accountMediaDir(app, FIRST_ACCOUNT))
    }

    @Test
    fun addingAnAccountCanBeInterruptedAnywhere() {
        val before = firstAccount()
        var added = ""
        val steps = interruptedEverywhere(change = { registry ->
            added = ""
            val id = registry.prepare()
            added = id
            fill(id)
            registry.signedIn(id, "@work:example.org")
        }) { registry, killedAt ->
            assertEquals("the first account, killed at $killedAt", before, firstAccount())
            val state = registry.state.value
            assertEquals(emptySet<String>(), state.joining)
            assertTrue(state.accounts.any { it.id == FIRST_ACCOUNT })
            if (added.isNotEmpty()) {
                // Signed in as far as the homeserver is concerned: the account is there.
                assertEquals(listOf(FIRST_ACCOUNT, added), state.accounts.map { it.id })
                assertTrue(AccountContext(app, added).filesDir.resolve("matrix/data/matrix-sdk-crypto.sqlite3").isFile)
            } else assertEquals(listOf(FIRST_ACCOUNT), state.accounts.map { it.id })
        }
        assertEquals(2, steps)
    }

    @Test
    fun aSignInThatNeverFinishedIsClearedAway() {
        val before = firstAccount()
        val id = AccountRegistry(app).prepare()
        fill(id, session = false)
        val next = AccountRegistry(app).state.value
        assertEquals(listOf(FIRST_ACCOUNT), next.accounts.map { it.id })
        assertEquals(emptySet<String>(), next.joining)
        assertEquals(emptyList<String>(), leftOf(id))
        assertEquals(before, firstAccount())
    }

    @Test
    fun signingOutOneAccountCanBeInterruptedAnywhere() {
        val before = firstAccount()
        var id = ""
        val steps = interruptedEverywhere(
            prepare = { registry -> id = registry.prepare(); fill(id); registry.signedIn(id, "@work:example.org") },
            change = { registry -> registry.leaving(id); registry.left(id) },
        ) { registry, killedAt ->
            assertEquals("killed at $killedAt", listOf(FIRST_ACCOUNT), registry.state.value.accounts.map { it.id })
            assertEquals(FIRST_ACCOUNT, registry.state.value.activeId)
            assertEquals(emptySet<String>(), registry.state.value.leaving)
            assertEquals("killed at $killedAt", emptyList<String>(), leftOf(id))
            assertEquals("the first account, killed at $killedAt", before, firstAccount())
        }
        assertTrue("every deletion was interrupted, $steps", steps >= 7)
    }

    @Test
    fun signingOutTheFirstAccountLeavesTheOther() {
        var id = ""
        interruptedEverywhere(
            prepare = { registry -> id = registry.prepare(); fill(id); registry.signedIn(id, "@work:example.org") },
            change = { registry -> registry.leaving(FIRST_ACCOUNT); registry.left(FIRST_ACCOUNT) },
        ) { registry, killedAt ->
            assertEquals("killed at $killedAt", listOf(id), registry.state.value.accounts.map { it.id })
            assertEquals(id, registry.state.value.activeId)
            assertFalse(app.filesDir.resolve("matrix").exists())
            assertTrue(app.getSharedPreferences("matrix_session_locator", Context.MODE_PRIVATE).all.isEmpty())
            assertTrue(app.getSharedPreferences("sealed_drafts", Context.MODE_PRIVATE).all.isEmpty())
            assertTrue(app.getSharedPreferences("sealed_room_marks", Context.MODE_PRIVATE).all.isEmpty())
            assertTrue(app.getSharedPreferences("sealed_unread_threads", Context.MODE_PRIVATE).all.isEmpty())
            assertTrue(app.getSharedPreferences("sealed_widget", Context.MODE_PRIVATE).all.isEmpty())
            assertTrue("killed at $killedAt", app.getSharedPreferences("quiet_hours", Context.MODE_PRIVATE).all.isEmpty())
            assertEquals("the phone's switch stays, killed at $killedAt", setOf("reply"), app.getSharedPreferences("nudges", Context.MODE_PRIVATE).all.keys)
            assertTrue(app.getSharedPreferences("send_notifications", Context.MODE_PRIVATE).all.isEmpty())
            val account = AccountContext(app, id)
            assertEquals("keys of $id", account.filesDir.resolve("matrix/data/matrix-sdk-crypto.sqlite3").readText())
            assertEquals("session of $id", account.getSharedPreferences("matrix_session_locator", Context.MODE_PRIVATE).getString("sdk_session", null))
            assertTrue(accountMediaDir(app, id).resolve("abc/photo.jpg").isFile)
        }
    }

    @Test
    fun theLastSignOutMakesRoomForANewFirstAccount() {
        val registry = AccountRegistry(app)
        val id = registry.prepare()
        fill(id)
        registry.signedIn(id, "@work:example.org")
        registry.leaving(FIRST_ACCOUNT)
        registry.left(FIRST_ACCOUNT)
        registry.leaving(id)
        registry.left(id)
        assertEquals(AccountsState(listOf(SavedAccount(FIRST_ACCOUNT)), FIRST_ACCOUNT), registry.state.value)
        assertEquals(registry.state.value, AccountRegistry(app).state.value)
    }

    @Test
    fun aLostListIsFoundAgainFromTheSessions() {
        val before = firstAccount()
        val registry = AccountRegistry(app)
        val id = registry.prepare()
        fill(id)
        registry.signedIn(id, "@work:example.org")
        for (damage in listOf(null, "{", """{"accounts":[]}""")) {
            app.getSharedPreferences(AccountRegistry.PREFS, Context.MODE_PRIVATE).edit().putString("state", damage).commit()
            assertEquals("$damage", listOf(FIRST_ACCOUNT, id), AccountRegistry(app).state.value.accounts.map { it.id })
            assertEquals(before, firstAccount())
            assertTrue(AccountContext(app, id).filesDir.resolve("matrix/data/matrix-sdk-crypto.sqlite3").isFile)
        }
    }

    @Test
    fun theListIsReadBackAsItWasWritten() {
        val registry = AccountRegistry(app)
        val id = registry.prepare()
        registry.signedIn(id, "@work:example.org")
        registry.setProfile(id, "Work", "mxc://example.org/a")
        registry.setNotifies(id, false)
        assertEquals(id, registry.state.value.activeId)
        registry.activate(FIRST_ACCOUNT)
        registry.activate("nobody")
        assertEquals(registry.state.value, AccountRegistry(app).state.value)
        assertEquals(SavedAccount(id, "@work:example.org", "Work", "mxc://example.org/a", notifies = false), registry.account(id))
        assertFalse("a finished sign-in isn't given up", registry.abandon(id))
        repeat(MAX_ACCOUNTS - 2) { registry.signedIn(registry.prepare(), "@$it:example.org") }
        assertThrows(IllegalStateException::class.java) { registry.prepare() }
    }

    @Test
    fun whatIsAskedForBelongsToTheRightAccount() {
        val registry = AccountRegistry.get(app)
        val id = registry.prepare()
        registry.signedIn(id, "@work:example.org")
        registry.activate(FIRST_ACCOUNT)
        val work = AccountContext(app, id)
        assertEquals(FIRST_ACCOUNT, app.accountId())
        assertEquals(id, ContextWrapper(work).accountId())
        val window = object : ContextWrapper(app), AccountWindow { override val shownAccountId get() = id }
        assertEquals(id, window.accountId())
        assertSame(MatrixRepository.get(work), MatrixRepository.get(window))
        assertNotEquals(MatrixRepository.get(work), MatrixRepository.get(app))
        registry.activate(id)
        assertSame(MatrixRepository.get(work), MatrixRepository.get(app))
        // The app's own context is found behind an account's, for libraries and app-wide settings.
        assertSame(app, work.applicationContext)

        // Jobs an older Send queued name no account.
        assertEquals(FIRST_ACCOUNT, app.forWork(workDataOf("roomId" to "!a:x")).accountId)
        assertEquals(id, app.forWork(workDataOf(WORK_ACCOUNT to id)).accountId)
    }

    @Test
    fun theSameRoomInTwoAccountsHasTwoKeys() {
        val id = AccountRegistry(app).prepare()
        assertEquals("!a:x", accountKey(FIRST_ACCOUNT, "!a:x"))
        assertEquals(FIRST_ACCOUNT to "!a:x", splitAccountKey("!a:x"))
        assertEquals(id to "!a:x", splitAccountKey(accountKey(id, "!a:x")))
        assertEquals("a bar in a room ID is no account", FIRST_ACCOUNT to "!a|b:x", splitAccountKey("!a|b:x"))
    }

    @Test
    fun keptPreferencesAreApart() {
        val id = AccountRegistry(app).prepare()
        val scheduled = AccountContext(app, id).getSharedPreferences("scheduled_messages", Context.MODE_PRIVATE)
        assertNull(scheduled.getString("messages", null))
        scheduled.edit().putString("messages", "[]").commit()
        assertTrue(app.getSharedPreferences("scheduled_messages", Context.MODE_PRIVATE).getString("messages", null).orEmpty().contains("Later"))
    }

    /** As the SDK does to its store while a sync it had begun comes to its end. */
    @Test
    fun aStoreStillWrittenToIsDeletedAllTheSame() {
        val store = File(app.filesDir, "matrix/data").apply { mkdirs() }
        repeat(500) { File(store, "$it.sqlite3").writeText("state") }
        val until = System.nanoTime() + 300_000_000
        val writer = kotlin.concurrent.thread {
            var written = 0
            while (System.nanoTime() < until) runCatching { File(store, "late-${written++}").writeText("state") }
        }
        app.filesDir.resolve("matrix").deleteStore()
        writer.join()
        assertFalse(app.filesDir.resolve("matrix").exists())
    }

    /** As the SDK's search index does for a room's first message, also when that comes after the client was closed. */
    @Test
    fun aStoreMadeAnewRightAfterItsDeletionIsDeletedAgain() {
        val root = app.filesDir.resolve("matrix")
        File(root, "data").mkdirs()
        val indexer = kotlin.concurrent.thread {
            while (root.exists()) Thread.sleep(1)
            Thread.sleep(120)
            File(root, "search/!a:x").mkdirs()
        }
        root.deleteStore()
        indexer.join()
        assertFalse(root.exists())
    }
}
