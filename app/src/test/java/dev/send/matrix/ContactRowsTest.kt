package dev.send.matrix

import android.accounts.Account
import android.accounts.AccountManager
import android.app.Application
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.AggregationExceptions
import android.provider.ContactsContract.CommonDataKinds.Im
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.CommonDataKinds.Website
import android.provider.ContactsContract.RawContacts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.xmlpull.v1.XmlPullParser

/**
 * "Message on Samtal" in the phone's contacts. The storage is a stand-in that knows raw contacts, their fields and who
 * writes; that Android joins and deletes as described is for ContactRowsDeviceTest, which has the real one.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class)
class ContactRowsTest {
    @get:Rule val compose = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val settings = SendSettings.get(app)
    private val manager = AccountManager.get(app)
    private lateinit var contacts: Contacts

    /** Contacts in SQLite, as far as Send asks: selections are really evaluated. */
    class Contacts : ContentProvider() {
        val db: SQLiteDatabase = SQLiteDatabase.create(null)
        val writes = mutableListOf<String>()
        var fails = false

        override fun onCreate(): Boolean {
            db.execSQL("CREATE TABLE raw (_id INTEGER PRIMARY KEY AUTOINCREMENT, account_type TEXT, account_name TEXT, sourceid TEXT, sync1 TEXT, sync2 TEXT, deleted INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("CREATE TABLE field (_id INTEGER PRIMARY KEY AUTOINCREMENT, raw_contact_id INTEGER, mimetype TEXT, data1 TEXT, data2 TEXT, data3 TEXT)")
            db.execSQL("CREATE TABLE joined (type INTEGER, raw_contact_id1 INTEGER, raw_contact_id2 INTEGER)")
            db.execSQL("CREATE VIEW raws AS SELECT raw.*, (SELECT data1 FROM field WHERE raw_contact_id = raw._id AND mimetype = '${StructuredName.CONTENT_ITEM_TYPE}') AS display_name FROM raw")
            db.execSQL("CREATE VIEW fields AS SELECT field.*, account_type, account_name, display_name, raws._id AS contact_id, 'key' || raws._id AS lookup FROM field JOIN raws ON raws._id = raw_contact_id WHERE deleted = 0")
            return true
        }

        private fun table(uri: Uri) = when (uri.pathSegments.first()) { "raw_contacts" -> "raw"; "data" -> "field"; else -> "joined" }
        private fun own(id: Any?) = id != null && db.rawQuery("SELECT 1 FROM raw WHERE _id = ? AND account_type = ?", arrayOf("$id", ContactRows.ACCOUNT_TYPE)).use { it.count > 0 }

        /** Send may change its own raw contacts and what joins one of them; and always as the sync adapter it is. */
        private fun check(uri: Uri, what: String, values: ContentValues? = null) {
            writes += "$what ${table(uri)}"
            if (table(uri) == "joined") check(own(values!!["raw_contact_id1"]) != own(values["raw_contact_id2"])) { "joins others: $values" }
            else check(uri.getQueryParameter(RawContacts.ACCOUNT_TYPE) == ContactRows.ACCOUNT_TYPE && uri.getQueryParameter(RawContacts.ACCOUNT_NAME) == ContactRows.ACCOUNT_NAME) { "$uri" }
            check(uri.getBooleanQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, false)) { "$uri" }
        }

        private fun touched(uri: Uri, selection: String?, args: Array<out String>?): List<Long> =
            db.rawQuery("SELECT _id, ${if (table(uri) == "raw") "_id" else "raw_contact_id"} FROM ${table(uri)} WHERE $selection", args).use { rows ->
                buildList { while (rows.moveToNext()) { check(own(rows.getLong(1))) { "not Send's: $uri $selection" }; add(rows.getLong(0)) } }
            }

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor? {
            if (fails) return null
            val view = if (table(uri) == "raw") "raws" else "fields"
            val one = uri.pathSegments.getOrNull(1)?.let { "_id = ${it.toLong()}" }
            return db.query(view, projection, listOfNotNull(selection, one).joinToString(" AND ").ifEmpty { null }, args, null, null, sort?.replace("COLLATE LOCALIZED", "COLLATE NOCASE"))
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri {
            check(uri, "add")
            if (table(uri) == "raw") check(values!!["account_type"] == ContactRows.ACCOUNT_TYPE) else check(own(values!!["raw_contact_id"]))
            return ContentUris.withAppendedId(uri, db.insertOrThrow(table(uri), null, values))
        }
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int {
            check(uri, "delete")
            check(!fails) { "storage is broken" }
            return touched(uri, selection, args).onEach { db.delete(table(uri), "_id = $it", null) }.size
        }
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int {
            check(uri, "update", values)
            if (table(uri) == "joined") return if (db.insertOrThrow("joined", null, values) > 0) 1 else 0
            return touched(uri, selection, args).onEach { db.update(table(uri), values, "_id = $it", null) }.size
        }

        /** A contact as another app has it; null [type] is one kept only on the phone. */
        fun person(name: String?, address: String?, type: String? = null, mimetype: String = Im.CONTENT_ITEM_TYPE): Long {
            val id = db.insertOrThrow("raw", null, ContentValues().apply { put("account_type", type); put("account_name", type?.let { "me" }) })
            if (name != null) field(id, StructuredName.CONTENT_ITEM_TYPE, name)
            if (address != null) field(id, mimetype, address)
            return id
        }
        fun field(raw: Long, mimetype: String, value: String): Long =
            db.insertOrThrow("field", null, ContentValues().apply { put("raw_contact_id", raw); put("mimetype", mimetype); put("data1", value) })

        fun rows(sql: String): List<List<String?>> = db.rawQuery(sql, null).use { rows -> buildList { while (rows.moveToNext()) add(List(rows.columnCount) { rows.getString(it) }) } }
        /** Send's raw contacts: ID, source ID, name. */
        fun sends() = rows("SELECT _id, sourceid, display_name FROM raws WHERE account_type = '${ContactRows.ACCOUNT_TYPE}' ORDER BY _id")
        fun ids() = sends().map { it[1] }
        fun others() = rows("SELECT * FROM fields WHERE account_type IS NOT '${ContactRows.ACCOUNT_TYPE}'") + rows("SELECT * FROM raw WHERE account_type IS NOT '${ContactRows.ACCOUNT_TYPE}'")
    }

    @Before
    fun contacts() {
        contacts = Robolectric.setupContentProvider(Contacts::class.java, ContactsContract.AUTHORITY)
        forget()
    }

    @After
    fun forget() {
        ContactRows.turnOff(app)
        settings.setContactRowsLost(false)
        shadowOf(app).denyPermissions(*ContactRows.PERMISSIONS)
        runBlocking { PhoneContacts.refresh(app) }
    }

    private fun allow() = shadowOf(app).grantPermissions(*ContactRows.PERMISSIONS)
    private fun turnOn() = runBlocking { allow(); assertTrue(ContactRows.turnOn(app)) }
    private fun pass() = runBlocking { contacts.writes.clear(); ContactRows.reconcile(app) }
    private fun accounts() = manager.getAccountsByType(ContactRows.ACCOUNT_TYPE).toList()

    @Test
    fun itIsOffAtFirstAndThenNothingIsTouched() {
        contacts.person("Maya", MAYA)
        allow()
        assertFalse(settings.contactRows.value)
        pass()
        assertEquals(emptyList<String>(), contacts.writes)
        assertEquals(emptyList<Account>(), accounts())
    }

    @Test
    fun withoutPermissionItStaysOff() {
        contacts.person("Maya", MAYA)
        assertFalse(runBlocking { ContactRows.turnOn(app) })
        shadowOf(app).grantPermissions(android.Manifest.permission.READ_CONTACTS)
        assertFalse("reading alone isn't enough", runBlocking { ContactRows.turnOn(app) })
        assertFalse(settings.contactRows.value)
        assertEquals(emptyList<Account>(), accounts())
        assertEquals(emptyList<String>(), contacts.writes)
    }

    @Test
    fun whoeverHasAMatrixIdGetsARowJoinedToTheirContact() {
        val maya = contacts.person("Maya", MAYA)
        val noor = contacts.person("Noor", "https://matrix.to/#/$NOOR", "com.google", Website.CONTENT_ITEM_TYPE)
        contacts.person("Sam", "sam@example.org", "com.google")
        val before = contacts.others()
        turnOn()
        assertEquals("one account, which tells nobody who is signed in", listOf(Account("Samtal", ContactRows.ACCOUNT_TYPE)), accounts())
        assertEquals("contacts without an account are found too", listOf(MAYA to "Maya", NOOR to "Noor"), contacts.sends().map { it[1] to it[2] })
        assertEquals(
            listOf(listOf(MAYA, "Samtal", "Message on Samtal"), listOf(NOOR, "Samtal", "Message on Samtal")),
            contacts.rows("SELECT data1, data2, data3 FROM fields WHERE mimetype = '${ContactRows.ROW_TYPE}' ORDER BY _id"),
        )
        val (mine, theirs) = contacts.sends().map { it[0] }
        val together = "${AggregationExceptions.TYPE_KEEP_TOGETHER}"
        assertEquals(listOf(listOf(together, "$maya", mine), listOf(together, "$noor", theirs)), contacts.rows("SELECT type, raw_contact_id1, raw_contact_id2 FROM joined"))
        assertEquals("their contacts are as they were", before, contacts.others())
        pass()
        assertEquals("nothing is written twice, nor joined again", emptyList<String>(), contacts.writes)
    }

    @Test
    fun theRowsFollowTheLanguage() {
        contacts.person("Maya", MAYA)
        fun texts() = contacts.rows("SELECT data3 FROM fields WHERE mimetype = '${ContactRows.ROW_TYPE}'").map { it.single() }
        turnOn()
        RuntimeEnvironment.setQualifiers("+de")
        pass()
        assertEquals(listOf("Nachricht über Samtal"), texts())
        pass()
        assertEquals("written once", emptyList<String>(), contacts.writes)
    }

    @Test
    fun manyContactsTakeSeveralBatches() {
        val people = (1..120).map { "@p$it:example.org" }
        val raws = people.map { contacts.person("P $it", it) }
        turnOn()
        assertEquals(people.toSet(), contacts.ids().toSet())
        assertEquals("each joined to its own", raws.zip(people).toSet(), contacts.rows("SELECT raw_contact_id1, sourceid FROM joined JOIN raw ON raw._id = raw_contact_id2").map { it[0]!!.toLong() to it[1] }.toSet())
        assertEquals(120, contacts.rows("SELECT 1 FROM fields WHERE mimetype = '${ContactRows.ROW_TYPE}' AND data1 = (SELECT sourceid FROM raw WHERE raw._id = raw_contact_id)").size)
    }

    @Test
    fun aRowGoesWithTheMatrixIdAndANewOneComes() {
        val maya = contacts.person("Maya", MAYA)
        contacts.person("Noor", NOOR)
        turnOn()
        val noors = contacts.sends().last()
        contacts.db.execSQL("DELETE FROM field WHERE raw_contact_id = $maya AND data1 = '$MAYA'")
        contacts.person("Mo", "@mo:example.org")
        pass()
        assertEquals("Send's own row kept nobody", listOf(NOOR, "@mo:example.org"), contacts.ids())
        assertEquals("the others are left alone", noors, contacts.sends().first())
    }

    @Test
    fun sendsOwnRowsAreNoSource() {
        contacts.person("Maya", MAYA)
        turnOn()
        contacts.field(contacts.sends().single()[0]!!.toLong(), Im.CONTENT_ITEM_TYPE, NOOR)
        pass()
        assertEquals(setOf(MAYA), PhoneContacts.people.value!!.keys)
        assertEquals(listOf(MAYA), contacts.ids())
    }

    @Test
    fun whenTheIdMovesToAnotherContactTheRowIsMadeAnew() {
        val old = contacts.person("Maya", MAYA)
        turnOn()
        val before = contacts.sends().single()[0]
        contacts.db.execSQL("DELETE FROM field WHERE raw_contact_id = $old AND data1 = '$MAYA'")
        val new = contacts.person("Maya Chen", MAYA)
        pass()
        val after = contacts.sends().single()
        assertNotEquals("one joined to both would make one contact of two", before, after[0])
        assertEquals("Maya Chen", after[2])
        assertEquals(listOf(listOf("$new")), contacts.rows("SELECT raw_contact_id1 FROM joined WHERE raw_contact_id2 = ${after[0]}"))
    }

    @Test
    fun aNewNameIsCopiedWithoutJoiningAgain() {
        val maya = contacts.person("Maya", MAYA)
        turnOn()
        val before = contacts.sends().single()[0]
        contacts.db.execSQL("UPDATE field SET data1 = 'Maya Chen' WHERE raw_contact_id = $maya AND mimetype = '${StructuredName.CONTENT_ITEM_TYPE}'")
        pass()
        assertEquals(listOf(before, MAYA, "Maya Chen"), contacts.sends().single())
        assertFalse("${contacts.writes}", contacts.writes.any { "joined" in it })
        pass()
        assertEquals(emptyList<String>(), contacts.writes)
    }

    @Test
    fun aRowDeletedInTheContactsAppIsMadeAnewWhileThePersonIsThere() {
        contacts.person("Maya", MAYA)
        turnOn()
        contacts.db.execSQL("UPDATE raw SET deleted = 1 WHERE account_type = '${ContactRows.ACCOUNT_TYPE}'")
        pass()
        assertEquals(listOf("0"), contacts.rows("SELECT deleted FROM raw WHERE account_type = '${ContactRows.ACCOUNT_TYPE}'").map { it[0] })
    }

    @Test
    fun contactsThatCannotBeReadTakeNoRowAway() {
        contacts.person("Maya", MAYA)
        turnOn()
        contacts.fails = true
        pass()
        contacts.fails = false
        assertEquals(emptyList<String>(), contacts.writes)
        assertEquals(listOf(MAYA), contacts.ids())
        assertTrue(settings.contactRows.value)
    }

    @Test
    fun turningItOffRemovesTheRowsAndTheAccount() {
        contacts.person("Maya", MAYA)
        val before = contacts.others()
        turnOn()
        assertEquals(listOf(MAYA), contacts.ids())
        ContactRows.turnOff(app)
        // The stand-in doesn't look at accounts; Android's storage misses one that came and went quickly.
        assertEquals("Send doesn't leave them to Android", emptyList<String>(), contacts.ids())
        assertEquals("only Send's part is gone", before, contacts.others())
        assertEquals(emptyList<Account>(), accounts())
        assertFalse(settings.contactRows.value)
        assertFalse("nobody needs telling", settings.contactRowsLost.value)
    }

    @Test
    fun theAccountGoesAlsoWhenTheRowsCannotBeDeleted() {
        contacts.person("Maya", MAYA)
        turnOn()
        contacts.fails = true
        ContactRows.turnOff(app)
        contacts.fails = false
        assertEquals("Android deletes them with it", emptyList<Account>(), accounts())
        assertFalse(settings.contactRows.value)
    }

    @Test
    fun turningOffWhatIsNotOnTouchesNoContacts() {
        allow()
        ContactRows.turnOff(app)
        assertEquals(emptyList<String>(), contacts.writes)
    }

    @Test
    fun takingThePermissionBackTurnsItOffAndSaysWhy() {
        turnOn()
        shadowOf(app).denyPermissions(android.Manifest.permission.WRITE_CONTACTS)
        pass()
        assertEquals(emptyList<Account>(), accounts())
        assertFalse(settings.contactRows.value)
        assertTrue(settings.contactRowsLost.value)
        turnOn()
        assertFalse("that is over once it is on again", settings.contactRowsLost.value)
    }

    @Test
    fun anAccountRemovedInThePhonesSettingsStaysRemoved() {
        contacts.person("Maya", MAYA)
        turnOn()
        manager.removeAccountExplicitly(accounts().single())
        Robolectric.buildActivity(MainActivity::class.java).use { controller ->
            controller.create().start().resume()
            awaitThat { !settings.contactRows.value }
        }
        assertEquals("nor do its rows stay", emptyList<String>(), contacts.ids())
        assertEquals(emptyList<Account>(), accounts())
        assertFalse(settings.contactRowsLost.value)
    }

    @Test
    fun comingToTheFrontLooksAtContactsAgain() {
        turnOn()
        contacts.person("Maya", MAYA)
        Robolectric.buildActivity(MainActivity::class.java).use { controller ->
            controller.create().start().resume()
            awaitThat { contacts.ids() == listOf<String?>(MAYA) }
        }
    }

    @Test
    fun onlyTheLastSignOutTakesTheRowsAway() {
        turnOn()
        val registry = AccountRegistry(app)
        registry.signedIn(FIRST_ACCOUNT, "@alice:example.org")
        val second = registry.prepare().also { registry.signedIn(it, "@alice:work.example.com") }
        registry.leaving(FIRST_ACCOUNT)
        registry.left(FIRST_ACCOUNT)
        assertEquals("another account is still signed in", 1, accounts().size)
        assertTrue(settings.contactRows.value)
        registry.leaving(second)
        // The process ends here; the next start finishes it.
        assertEquals(1, accounts().size)
        AccountRegistry(app)
        assertEquals(emptyList<Account>(), accounts())
        assertFalse(settings.contactRows.value)
    }

    @Test
    fun aSignOutKilledAfterCleaningUpContactsIsStillFinished() {
        class Killed : RuntimeException()
        turnOn()
        AccountRegistry(app).signedIn(FIRST_ACCOUNT, "@alice:example.org")
        val registry = AccountRegistry(app) { if (it == "key") throw Killed() }
        registry.leaving(FIRST_ACCOUNT)
        try { registry.left(FIRST_ACCOUNT) } catch (_: Killed) { }
        assertEquals("not there yet", 1, accounts().size)
        AccountRegistry(app)
        assertEquals(emptyList<Account>(), accounts())
    }

    // --- Tapping the row

    private fun tap(uri: Uri?) = Intent(Intent.ACTION_VIEW).setDataAndType(uri, ContactRows.ROW_TYPE).setPackage(app.packageName)
    private fun field(id: Long) = ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, id)
    private fun rowOfMaya(): Uri = field(contacts.rows("SELECT _id FROM fields WHERE mimetype = '${ContactRows.ROW_TYPE}'").single()[0]!!.toLong())

    private fun awaitThat(what: () -> Boolean) {
        for (attempt in 0 until 500) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            if (what()) return
            Thread.sleep(10)
        }
        throw AssertionError("It never happened")
    }

    @Test
    fun tappingTheRowAsksForThatPersonAndOpensNothingYet() {
        contacts.person("Maya", MAYA)
        turnOn()
        val intent = tap(rowOfMaya())
        assertEquals(listOf(MainActivity::class.java.name), app.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY).map { it.activityInfo.name })
        Robolectric.buildActivity(MainActivity::class.java, intent).use { controller ->
            val activity = controller.create().get()
            awaitThat { activity.pendingContact.value == MAYA }
            assertFalse("it is decided once a session is open, behind the lock", activity.pendingNewChat.value)
            assertNull(activity.pendingConversation.value)
        }
        // Send is open already.
        Robolectric.buildActivity(MainActivity::class.java).use { controller ->
            val activity = controller.create().newIntent(intent).get()
            awaitThat { activity.pendingContact.value == MAYA }
        }
    }

    @Test
    fun aRowThatIsNotSendsOwnDoesNothing() {
        val maya = contacts.person("Maya", MAYA)
        turnOn()
        val mine = contacts.sends().single()[0]!!.toLong()
        val broken = contacts.field(mine, ContactRows.ROW_TYPE, "maya")
        val foreign = contacts.field(maya, ContactRows.ROW_TYPE, MAYA)
        val otherField = contacts.field(mine, Im.CONTENT_ITEM_TYPE, MAYA)
        val row = rowOfMayaAmong(mine)
        val uris = listOf(
            null, field(broken), field(foreign), field(otherField), field(9999), Uri.parse("content://com.android.contacts/data/x"),
            Uri.parse("$row".replace("com.android.contacts", "org.example.contacts")), Uri.parse("$row".replace("com.android.contacts", "10@com.android.contacts")),
            Uri.parse("https://matrix.to/#/$MAYA"), Uri.parse("matrix:u/maya:example.org"),
        )
        runBlocking {
            assertEquals("the row itself is fine", MAYA, ContactRows.personIn(app, row))
            for (uri in uris) assertNull("$uri", ContactRows.personIn(app, uri))
        }
        for (uri in uris) Robolectric.buildActivity(MainActivity::class.java, tap(uri)).use { controller ->
            val activity = controller.create().get()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertNull("$uri", activity.pendingContact.value)
            assertNull("$uri", activity.pendingNewChatWith)
            assertFalse("$uri", activity.pendingNewChat.value)
        }
    }

    private fun rowOfMayaAmong(raw: Long) = field(contacts.rows("SELECT _id FROM fields WHERE raw_contact_id = $raw AND mimetype = '${ContactRows.ROW_TYPE}' AND data1 = '$MAYA'").single()[0]!!.toLong())

    @Test
    fun theAccountOnScreenComesFirstThenTheOthersInOrder() = runBlocking {
        val asked = mutableListOf<String>()
        suspend fun opens(shown: String, vararg chats: Pair<String, String>): Pair<String, String>? {
            asked.clear()
            return chatOfContact(MAYA, shown, listOf("a", "b", "c")) { account, person ->
                assertEquals(MAYA, person)
                asked += account
                if (account == "a" && chats.none { it.first == "a" }) error("offline")
                chats.toMap()[account]
            }
        }
        assertEquals("b" to "!b", opens("b", "a" to "!a", "b" to "!b"))
        assertEquals(listOf("b"), asked)
        assertEquals("a" to "!a", opens("b", "a" to "!a", "c" to "!c"))
        assertEquals("one that can't be asked is passed over", "c" to "!c", opens("b", "c" to "!c"))
        assertNull(opens("c"))
        assertEquals(listOf("c", "a", "b"), asked)
    }

    // --- What Android is told, and the switch

    @Test
    fun theDescriptionsForAndroidMatchTheCode() {
        fun attributes(xml: Int, tag: String): Map<String, String> = app.resources.getXml(xml).use { parser ->
            while (parser.next() != XmlPullParser.END_DOCUMENT) if (parser.eventType == XmlPullParser.START_TAG && parser.name == tag) return@use (0 until parser.attributeCount).associate { parser.getAttributeName(it) to parser.getAttributeValue(it) }
            error("no $tag")
        }
        assertEquals(ContactRows.ACCOUNT_TYPE, attributes(R.xml.contacts_authenticator, "account-authenticator")["accountType"])
        val sync = attributes(R.xml.contacts_sync_adapter, "sync-adapter")
        assertEquals(listOf(ContactRows.ACCOUNT_TYPE, ContactsContract.AUTHORITY, "false", "true"), listOf("accountType", "contentAuthority", "supportsUploading", "isAlwaysSyncable").map { sync[it] })
        val row = attributes(R.xml.contacts_structure, "ContactsDataKind")
        assertEquals(listOf(ContactRows.ROW_TYPE, "data2", "data3"), listOf("mimeType", "summaryColumn", "detailColumn").map { row[it] })
    }

    @Test
    fun addAccountInThePhonesSettingsLeadsToSendsSettings() {
        val answer = ContactsAuthenticator(app).addAccount(null, ContactRows.ACCOUNT_TYPE, null, null, null)
        assertEquals(Place.Settings, placeIn(answer.getParcelable(AccountManager.KEY_INTENT, Intent::class.java)))
        assertEquals("nothing is added there", emptyList<Account>(), accounts())
    }

    @Test
    fun theSwitchIsInSettings() {
        var on by mutableStateOf(false)
        compose.setContent {
            SendTheme {
                SettingsScreen(
                    notificationSummary = "", onNotifications = {}, sounds = true, onSounds = {}, theme = ThemeChoice.System, onTheme = {}, linkPreviews = true, onLinkPreviews = {},
                    contactRows = on, onContactRows = { on = it }, securitySummary = "", onSecurity = {}, onDevices = {}, onBlocked = {}, onArchived = {}, onAbout = {}, onBack = {},
                )
            }
        }
        compose.onNodeWithText("Chat & messaging").performScrollTo().performClick()
        compose.onNodeWithText("Show Samtal in your contacts").performScrollTo().assertIsOff().performClick()
        compose.onNodeWithText("Show Samtal in your contacts").assertIsOn()
    }

    @Test
    fun whyItWentOffIsSaidOnce() {
        var shown by mutableStateOf(true)
        compose.setContent { SendTheme { if (shown) ContactRowsDialog(takenBack = true, onDismiss = { shown = false }) } }
        compose.onNodeWithText("OK").performClick()
        compose.onAllNodesWithText("Samtal is no longer in your contacts").assertCountEquals(0)
    }

    private companion object {
        const val MAYA = "@maya:example.org"
        const val NOOR = "@noor:example.org"
    }
}
