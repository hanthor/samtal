package dev.send.matrix

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import dev.send.matrix.notifications.ParsedNotification
import dev.send.matrix.notifications.withContactName
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** People on iMessage by the names and pictures the phone's contacts have for them. Every number here is made up. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class)
class BridgedContactsTest {
    @get:Rule val compose = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()

    class Contacts : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor =
            MatrixCursor(projection).apply {
                if (args?.contains(Phone.CONTENT_ITEM_TYPE) != true) return@apply
                fun row(type: String, value: String, normalized: String?, name: String, photo: String?, id: Long) = addRow(arrayOf<Any?>(type, value, normalized, name, photo, id, "key$id"))
                row(Phone.CONTENT_ITEM_TYPE, "+1 202-555-0143", "+12025550143", "Maya Chen", PHOTO, 1)
                row(Phone.CONTENT_ITEM_TYPE, "+1 (202) 555-0177", null, "Noor", null, 2)
                row(Email.CONTENT_ITEM_TYPE, "Sam@Example.org", null, "Sam", null, 3)
                row(Phone.CONTENT_ITEM_TYPE, "+1 202-555-0143", "+12025550143", "Chen family", null, 4)
            }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            opened += uri.toString()
            val file = File.createTempFile("photo", ".png")
            file.outputStream().use { Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
        companion object { val opened = mutableListOf<String>() }
    }

    @Before
    fun allow() {
        Contacts.opened.clear()
        Robolectric.setupContentProvider(Contacts::class.java, ContactsContract.AUTHORITY)
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
    }

    @After
    fun forget() {
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
        runBlocking { PhoneContacts.refresh(app) }
    }

    @Test
    fun aNumberOrEmailAddressIsReadFromTheIdsOfBeepersIMessageBridges() {
        for ((id, address) in listOf(
            "@sh-imessage_12025550143:beeper.local" to "+12025550143",
            "@imessagego_12025550143:beeper.local" to "+12025550143",
            "@sh-imessage_tel=3a=2b12025550143:beeper.local" to "+12025550143",
            "@sh-imessage_sam=40example.org:beeper.local" to "sam@example.org",
            "@sh-imessage_mailto=3a_sam__s=40example.org:beeper.local" to "sam_s@example.org",
        )) assertEquals(id, address, contactAddress(id))
        for (id in listOf(
            // Anybody could register these.
            "@sh-imessage_12025550143:example.org", "@sh-imessage_12025550143:beeper.com", "@sh-imessage_12025550143:beeper.local.example.org",
            // Numbers that aren't phone numbers, a service's, and the bot.
            "@telegram_12025550143:beeper.local", "@sh-imessage_55501:beeper.local", "@sh-imessagebot:beeper.local", "@maya:example.org",
        )) assertNull(id, contactAddress(id))
    }

    @Test
    fun peopleGoByWhatTheContactsCallThem() {
        assertEquals("Maya Chen", BridgedContacts.find(app, MAYA)!!.name)
        assertEquals("without Android's own reading of the number", "Noor", BridgedContacts.name("@sh-imessage_12025550177:beeper.local", "+12025550177"))
        assertEquals("Sam", BridgedContacts.name("@sh-imessage_sam=40example.org:beeper.local", null))
        assertEquals("+12025550199", BridgedContacts.name("@sh-imessage_12025550199:beeper.local", "+12025550199"))
        assertEquals("mxc://example.org/a", BridgedContacts.picture("@sh-imessage_12025550177:beeper.local", "mxc://example.org/a"))
        assertEquals(PHOTO, BridgedContacts.picture(MAYA, "mxc://example.org/a"))
        assertNotNull(PhoneContacts.find(app, MAYA)!!.lookupUri)
    }

    @Test
    fun withoutPermissionNothingIsReadAndTakingItBackForgetsThem() = runBlocking {
        assertNotNull(BridgedContacts.find(app, MAYA))
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
        PhoneContacts.refresh(app)
        assertNull(BridgedContacts.byAddress.value)
        assertEquals("+12025550143", BridgedContacts.name(MAYA, "+12025550143"))
    }

    @Test
    fun aContactsNameIsNeverPutInWhatIsSent() {
        val maya = RoomPerson(MAYA, "+12025550143", null, contactName = "Maya Chen")
        assertEquals("Maya Chen", maya.name)
        assertEquals("found by either", listOf(maya), mentionMatches(listOf(maya), "Chen"))
        val text = "Hi ${mentionLabel(maya)}"
        assertEquals("Hi @+12025550143", text)
        assertEquals(listOf(maya), mentionsIn(text, listOf(maya)))
        assertFalse(mentionHtml(text, listOf(maya)).contains("Maya"))
        assertTrue(mentionHtml(text, listOf(maya)).contains("$MAYA\">@+12025550143</a>"))
    }

    @Test
    fun onlyPicturesOfContactsAreOpened() {
        BridgedContacts.find(app, MAYA)
        assertNotNull(BridgedContacts.photo(app, PHOTO, 32))
        assertEquals(listOf(PHOTO), Contacts.opened)
        // A picture's address may come from someone else.
        assertNull(BridgedContacts.photo(app, "content://com.android.contacts/display_photo/99", 32))
        assertEquals(listOf(PHOTO), Contacts.opened)
    }

    @Test
    fun notificationsNameThemToo() {
        val message = ParsedNotification.Message("!a:beeper.local", "\$1", MAYA, "+12025550143", "+12025550143", isGroup = false, body = "Hi", timestampMillis = 0)
        assertEquals("Maya Chen" to "Maya Chen", message.withContactName(app).let { it.senderName to it.roomName })
        assertEquals("Maya Chen" to "Hikes", message.copy(isGroup = true, roomName = "Hikes").withContactName(app).let { it.senderName to it.roomName })
        assertEquals("Sam", message.copy(senderId = "@sam:example.org", senderName = "Sam").withContactName(app).senderName)
    }

    @Test
    fun addingSomeoneSavesTheirNumber() {
        val intent = PhoneContacts.addIntent("@sh-imessage_12025550199:beeper.local", "+12025550199")
        assertEquals("+12025550199", intent.getStringExtra(ContactsContract.Intents.Insert.PHONE))
        assertNull("a number is no name", intent.getStringExtra(ContactsContract.Intents.Insert.NAME))
        assertFalse(intent.hasExtra(ContactsContract.Intents.Insert.DATA))
        val mail = PhoneContacts.addIntent("@sh-imessage_ana=40example.org:beeper.local", "Ana")
        assertEquals("ana@example.org" to "Ana", mail.getStringExtra(ContactsContract.Intents.Insert.EMAIL) to mail.getStringExtra(ContactsContract.Intents.Insert.NAME))
    }

    @Test
    fun aPersonsCardShowsTheContactAndTheirNumber() {
        BridgedContacts.find(app, MAYA)
        compose.setContent { SendTheme(ThemeChoice.Light) { PersonCard(RoomPerson(MAYA, "+12025550143", null, contactName = "Maya Chen"), onMessage = {}, onBlock = {}) } }
        compose.onNodeWithText("Maya Chen").assertIsDisplayed()
        compose.onNodeWithText("+12025550143").assertIsDisplayed()
        compose.onNodeWithText("Contact").assertIsDisplayed()
        compose.onNodeWithText("Add contact").assertDoesNotExist()
    }

    @Test
    fun aPersonsCardAsksForTheirBridgeIdentifierWhenOpened() {
        var asks = 0
        compose.setContent {
            SendTheme(ThemeChoice.Light) {
                PersonCard(
                    RoomPerson("@sh-signal_maya:beeper.local", "Maya", null),
                    onMessage = {}, onBlock = {},
                    loadIdentifiers = { asks++; listOf("@maya-remote") },
                )
            }
        }
        // The card itself is there at once; the identifier fills in behind it.
        compose.onNodeWithText("Maya").assertIsDisplayed()
        compose.onNodeWithText("@maya-remote").assertIsDisplayed()
        assertEquals("asked once, for this person alone", 1, asks)
    }

    @Test
    fun aPersonsCardOffersToLookInTheContacts() {
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
        runBlocking { PhoneContacts.refresh(app) }
        compose.setContent { SendTheme(ThemeChoice.Light) { PersonCard(RoomPerson(MAYA, "+12025550143", null), onMessage = {}, onBlock = {}) } }
        compose.onNodeWithText("Show their name from your contacts").assertIsDisplayed()
        compose.onNodeWithText("Add contact").assertIsDisplayed()
    }

    private companion object {
        const val MAYA = "@sh-imessage_12025550143:beeper.local"
        const val PHOTO = "content://com.android.contacts/display_photo/5"
    }
}
