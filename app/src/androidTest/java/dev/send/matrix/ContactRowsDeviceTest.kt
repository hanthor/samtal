package dev.send.matrix

import android.accounts.AccountManager
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.graphics.Bitmap
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Im
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.Photo
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** [ContactRows] in the device's own contacts and accounts: what Android itself joins and deletes. Needs no homeserver. */
@RunWith(AndroidJUnit4::class)
class ContactRowsDeviceTest {
    @get:Rule val permissions: GrantPermissionRule = GrantPermissionRule.grant(*ContactRows.PERMISSIONS)
    private val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
    private val resolver = context.contentResolver
    private val added = mutableListOf<Long>()

    @After
    fun tearDown() {
        ContactRows.turnOff(context)
        val uri = RawContacts.CONTENT_URI.buildUpon().appendQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, "true").build()
        for (id in added) resolver.delete(uri, "${RawContacts._ID} = ?", arrayOf("$id"))
        runBlocking { PhoneContacts.refresh(context) }
    }

    /** A contact kept only on the phone, with [userId] as its chat address. */
    @Suppress("DEPRECATION")
    private fun person(name: String, userId: String): Long {
        fun field(type: String) = ContentProviderOperation.newInsert(Data.CONTENT_URI).withValueBackReference(Data.RAW_CONTACT_ID, 0).withValue(Data.MIMETYPE, type)
        val results = resolver.applyBatch(
            ContactsContract.AUTHORITY,
            arrayListOf(
                ContentProviderOperation.newInsert(RawContacts.CONTENT_URI).withValue(RawContacts.ACCOUNT_TYPE, null).withValue(RawContacts.ACCOUNT_NAME, null).build(),
                field(StructuredName.CONTENT_ITEM_TYPE).withValue(StructuredName.DISPLAY_NAME, name).build(),
                field(Im.CONTENT_ITEM_TYPE).withValue(Im.DATA, userId).withValue(Im.PROTOCOL, Im.PROTOCOL_CUSTOM).withValue(Im.CUSTOM_PROTOCOL, "Matrix").build(),
            ),
        )
        return ContentUris.parseId(results[0].uri!!).also { added += it }
    }

    /** A contact kept only on the phone, with whatever [fields] say it has: type, value and, for a picture, its bytes. */
    private fun known(name: String, vararg fields: Pair<String, Any>) {
        fun field(type: String) = ContentProviderOperation.newInsert(Data.CONTENT_URI).withValueBackReference(Data.RAW_CONTACT_ID, 0).withValue(Data.MIMETYPE, type)
        val results = resolver.applyBatch(
            ContactsContract.AUTHORITY,
            arrayListOf(
                ContentProviderOperation.newInsert(RawContacts.CONTENT_URI).withValue(RawContacts.ACCOUNT_TYPE, null).withValue(RawContacts.ACCOUNT_NAME, null).build(),
                field(StructuredName.CONTENT_ITEM_TYPE).withValue(StructuredName.DISPLAY_NAME, name).build(),
            ).apply { fields.forEach { (type, value) -> add(field(type).withValue(if (value is ByteArray) Photo.PHOTO else Data.DATA1, value).build()) } },
        )
        added += ContentUris.parseId(results[0].uri!!)
    }

    @Test
    fun peopleOnIMessageAreFoundByNumberAndEmailAddress() {
        val picture = java.io.ByteArrayOutputStream().also { Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        known("Ana Numbertest", Phone.CONTENT_ITEM_TYPE to "+1 202-555-0143", Photo.CONTENT_ITEM_TYPE to picture)
        known("Ben Mailtest", Email.CONTENT_ITEM_TYPE to "Ben@Example.org")
        val ana = "@sh-imessage_12025550143:beeper.local"
        BridgedContacts.find(context, ana)
        runBlocking { PhoneContacts.refresh(context) }
        assertEquals("Ana Numbertest", BridgedContacts.name(ana, "+12025550143"))
        assertEquals("Ben Mailtest", BridgedContacts.name("@sh-imessage_ben=40example.org:beeper.local", null))
        val photo = checkNotNull(BridgedContacts.picture(ana, null))
        assertTrue(checkNotNull(BridgedContacts.photo(context, photo, 96)).width >= 90)
    }

    private fun rows(uri: android.net.Uri, columns: List<String>, where: String, vararg args: String): List<List<String?>> =
        resolver.query(uri, columns.toTypedArray(), where, args, "_id")!!.use { row -> buildList { while (row.moveToNext()) add(List(columns.size) { row.getString(it) }) } }

    /** Send's raw contacts for the people of this test: ID, contact, Matrix ID, version. */
    private fun sends() = rows(
        RawContacts.CONTENT_URI, listOf(RawContacts._ID, RawContacts.CONTACT_ID, RawContacts.SOURCE_ID, RawContacts.VERSION),
        "${RawContacts.ACCOUNT_TYPE} = ? AND ${RawContacts.SOURCE_ID} IN (?, ?)", ContactRows.ACCOUNT_TYPE, MAYA, NOOR,
    )

    private fun contactOf(raw: Long) = rows(RawContacts.CONTENT_URI, listOf(RawContacts.CONTACT_ID), "${RawContacts._ID} = ?", "$raw").single().single()
    private fun fields(raw: Long) = rows(Data.CONTENT_URI, listOf(Data._ID, Data.MIMETYPE, Data.DATA1, Data.DATA2, Data.DATA3, Data.DATA5, Data.DATA6), "${Data.RAW_CONTACT_ID} = ?", "$raw")

    @Test
    fun aContactGetsARowOfItsOwnAndKeepsEverythingElse() = runBlocking {
        val maya = person("Maya Rowtest", MAYA)
        val noor = person("Noor Rowtest", NOOR)
        val before = listOf(maya, noor).map(::fields)

        assertTrue(ContactRows.turnOn(context))
        val first = sends()
        assertEquals(setOf(MAYA, NOOR), first.map { it[2] }.toSet())
        assertEquals("joined to the contact that has the Matrix ID", contactOf(maya), first.single { it[2] == MAYA }[1])
        assertEquals(contactOf(noor), first.single { it[2] == NOOR }[1])
        assertNotEquals("two people stay two contacts", contactOf(maya), contactOf(noor))
        val row = rows(Data.CONTENT_URI, listOf(Data._ID, Data.DATA1, Data.DATA3), "${Data.CONTACT_ID} = ? AND ${Data.MIMETYPE} = ?", contactOf(maya)!!, ContactRows.ROW_TYPE).single()
        assertEquals(listOf(MAYA, str(R.string.message_on_samtal)), row.drop(1))
        assertEquals("a tap on it is understood", MAYA, ContactRows.personIn(context, ContentUris.withAppendedId(Data.CONTENT_URI, row[0]!!.toLong())))

        ContactRows.reconcile(context)
        assertEquals("a second pass changes nothing", first, sends())
        assertEquals("their fields are as they were", before, listOf(maya, noor).map(::fields))

        ContactRows.turnOff(context)
        assertEquals(0, AccountManager.get(context).getAccountsByType(ContactRows.ACCOUNT_TYPE).size)
        // At once: Android's contacts storage may never have noticed an account that was there this briefly.
        assertEquals(emptyList<List<String?>>(), sends())
        assertEquals("only Send's part is gone", before, listOf(maya, noor).map(::fields))
    }

    private companion object {
        const val MAYA = "@maya.rowtest:example.org"
        const val NOOR = "@noor.rowtest:example.org"
    }
}
