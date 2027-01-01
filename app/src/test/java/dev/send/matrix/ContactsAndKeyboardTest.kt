package dev.send.matrix

import android.Manifest
import android.app.Application
import android.content.ClipDescription
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Im
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputContentInfo
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Contacts with a Matrix address, pictures from the keyboard, searching packs and wallpaper photos. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class)
class ContactsAndKeyboardTest {
    @get:Rule val compose = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()

    class Contacts : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor =
            MatrixCursor(projection).apply {
                addRow(arrayOf<Any>("https://matrix.to/#/@maya:example.org", "Maya Chen", 7L, "key7", 70L))
                addRow(arrayOf<Any>("https://example.org/blog", "Sam", 8L, "key8", 80L))
                addRow(arrayOf<Any>("@noor:example.org", "Noor", 9L, "key9", 90L))
            }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    }

    @After
    fun forget() {
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
        runBlocking { PhoneContacts.refresh(app) }
    }

    @Test
    fun matrixAddressesAreFoundInWhateverFormAContactHasThem() {
        for (text in listOf("@maya:example.org", " https://matrix.to/#/@maya:example.org", "matrix.to/#/%40maya%3Aexample.org?via=x", "matrix:u/maya:example.org?action=chat", "imto://matrix/%40maya%3Aexample.org", "IMTO://Matrix/@maya:example.org")) {
            assertEquals(text, "@maya:example.org", matrixIdIn(text))
        }
        for (text in listOf(null, "", "maya@example.org", "https://example.org/@maya:example.org", "https://matrix.to/#/#room:example.org", "matrix:r/room:example.org", "imto://matrix/%23room%3Aexample.org", "imto://jabber/%40maya%3Aexample.org")) {
            assertNull(text, matrixIdIn(text))
        }
    }

    @Test
    fun contactsAreOnlyReadWithPermission() = runBlocking {
        Robolectric.setupContentProvider(Contacts::class.java, ContactsContract.AUTHORITY)
        PhoneContacts.refresh(app)
        assertNull(PhoneContacts.people.value)
        assertNull(PhoneContacts.find(app, "@maya:example.org"))
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        PhoneContacts.refresh(app)
        assertEquals(listOf("Maya Chen", "Noor"), PhoneContacts.people.value!!.values.map { it.name })
        assertNotNull(PhoneContacts.find(app, "@maya:example.org")!!.lookupUri)
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
        PhoneContacts.refresh(app)
        assertNull("taking the permission back forgets them", PhoneContacts.people.value)
    }

    @Test
    @Suppress("DEPRECATION")
    fun addingOpensTheContactsAppWithTheAddressFilledIn() {
        val intent = PhoneContacts.addIntent("@maya:example.org", "Maya")
        assertEquals(Intent.ACTION_INSERT_OR_EDIT, intent.action)
        assertEquals("Maya", intent.getStringExtra(ContactsContract.Intents.Insert.NAME))
        val row = intent.getParcelableArrayListExtra(ContactsContract.Intents.Insert.DATA, ContentValues::class.java)!!.single()
        assertEquals(Im.CONTENT_ITEM_TYPE, row.getAsString(ContactsContract.Data.MIMETYPE))
        assertEquals("the plain Matrix ID, not a link", "@maya:example.org", row.getAsString(Im.DATA))
        assertEquals(Im.PROTOCOL_CUSTOM, row.getAsInteger(Im.PROTOCOL))
        assertEquals("Matrix", row.getAsString(Im.CUSTOM_PROTOCOL))
        assertEquals("@maya:example.org", matrixIdIn(row.getAsString(Im.DATA)))
    }

    @Test
    @Suppress("DEPRECATION")
    fun tappingTheAddressInTheContactsAppOpensNewChatWithThem() {
        val row = PhoneContacts.addIntent("@maya:example.org", "Maya").getParcelableArrayListExtra(ContactsContract.Intents.Insert.DATA, ContentValues::class.java)!!.single()
        // What Android's contacts app makes of a chat address (ContactsUtils.getCustomImIntent).
        val fromCard = Uri.Builder().scheme("imto").authority(row.getAsString(Im.CUSTOM_PROTOCOL).lowercase()).appendPath(row.getAsString(Im.DATA)).build()
        for (intent in listOf(
            Intent(Intent.ACTION_SENDTO, fromCard),
            // Contacts that Send saved before hold a link.
            Intent(Intent.ACTION_VIEW, Uri.parse("https://matrix.to/#/@maya:example.org")),
            Intent(Intent.ACTION_VIEW, Uri.parse("matrix:u/maya:example.org")),
        )) {
            val opens = app.packageManager.queryIntentActivities(intent.setPackage(app.packageName), PackageManager.MATCH_DEFAULT_ONLY).map { it.activityInfo.name }
            assertEquals("$intent", listOf(MainActivity::class.java.name), opens)
            Robolectric.buildActivity(MainActivity::class.java, intent).use { controller ->
                val activity = controller.create().get()
                assertEquals("$intent", "@maya:example.org", activity.pendingNewChatWith)
                assertTrue("$intent", activity.pendingNewChat.value)
            }
        }
    }

    @Test
    fun newChatFindsContactsByNameAndLeavesOutWhoIsPicked() {
        val people = listOf(PhoneContact("@maya:example.org", "Maya Chen", null), PhoneContact("@noor:example.org", "Noor", null), PhoneContact("@mo:example.org", "Mo Chen", null))
        val picked = mutableListOf<String>()
        compose.setContent { SendTheme { PhoneContactList(people, "chen", leaveOut = listOf("@mo:example.org"), enabled = true, onPick = { picked += it.userId }, onAllow = {}) } }
        compose.onAllNodesWithText("Noor").assertCountEquals(0)
        compose.onAllNodesWithText("Mo Chen").assertCountEquals(0)
        compose.onNodeWithText("Maya Chen").performClick()
        assertEquals(listOf("@maya:example.org"), picked)
    }

    @Test
    fun newChatAsksBeforeLookingAtContacts() {
        var asked = 0
        compose.setContent { SendTheme { PhoneContactList(null, "", leaveOut = emptyList(), enabled = true, onPick = {}, onAllow = { asked++ }) } }
        compose.onNodeWithText("Find people in your contacts").performClick()
        assertEquals(1, asked)
    }

    @Test
    fun theKeyboardMayPutInPicturesAndNothingElse() {
        val received = mutableListOf<Uri>()
        val info = EditorInfo()
        val plain = BaseInputConnection(View(app), true)
        val connection = withKeyboardImages(plain, info) { { uri, done -> received += uri; done() } }
        assertTrue("image/gif" in EditorInfoCompat.getContentMimeTypes(info))
        fun commit(type: String) = connection.commitContent(InputContentInfo(Uri.parse("content://keyboard/$type"), ClipDescription("", arrayOf(type))), 0, null)
        assertTrue(commit("image/gif"))
        assertFalse(commit("application/pdf"))
        assertEquals(listOf(Uri.parse("content://keyboard/image/gif")), received)
        val editing = EditorInfo()
        assertEquals("no pictures while editing a message", plain, withKeyboardImages(plain, editing) { null })
        assertEquals(0, EditorInfoCompat.getContentMimeTypes(editing).size)
    }

    @Test
    fun packsAreSearchedByNameAndPack() {
        val image = PackImage(shortcode = "party_cat", body = "Dancing cat", url = "mxc://x/y", sourceJson = "", mimetype = "image/gif", width = 1, height = 1, sizeBytes = 1, animated = true, sticker = true)
        for (query in listOf("", "cat", "PARTY", "office cat")) assertTrue(query, matchesSearch(image, "Office pets", query))
        assertFalse(matchesSearch(image, "Office pets", "dog"))
        // The grid splits the search once and matches every image against the same words.
        assertEquals(emptyList<String>(), searchWords("  "))
        assertEquals(listOf("office", "cat"), searchWords(" office\tcat "))
        assertTrue(matchesSearch(image, "Office pets", searchWords("office cat")))
        assertFalse(matchesSearch(image, "Office pets", searchWords("office dog")))

        // The grid's precomputed search answers exactly what the three ignore-case scans did, including
        // where it must not: a word spanning the name into the shortcode, and non-ASCII text, which keeps
        // the old scans (its haystack is null) rather than a lowercasing that asks a different question.
        fun packImage(body: String, shortcode: String) =
            PackImage(shortcode = shortcode, body = body, url = "mxc://x/y", sourceJson = "", mimetype = "image/gif", width = 1, height = 1, sizeBytes = 1, animated = true, sticker = true)
        val cases = listOf(
            Triple(image, "Office pets", listOf("", "cat", "PARTY", "office cat", "dog", "catparty", "dancing_cat", "pets party")),
            Triple(packImage("Café cat", "cafe_cat"), "İstanbul", listOf("café", "CAFÉ", "istanbul", "İSTANBUL", "cat", "dog")),
            Triple(packImage("Straße", "strasse"), "Wege", listOf("straße", "STRASSE", "strasse", "wege")),
        )
        for ((img, pack, queries) in cases) {
            val haystack = searchHaystack(img, pack)
            assertEquals("$pack haystack", pack.all { it.code < 128 } && img.body.all { it.code < 128 }, haystack != null)
            for (query in queries) {
                assertEquals(
                    "'$query' in '${img.body}'/'${img.shortcode}'/'$pack'",
                    matchesSearch(img, pack, query),
                    PackSearch(searchWords(query)).matches(img, pack, haystack),
                )
            }
        }
        println("sticker search: 500 images, 1 word: 3 ignore-case scans each (1500) -> 1 plain scan of a haystack built once per pack load (500)")
    }

    @Test
    fun aWallpaperPhotoIsKeptSmallAndGoesWhenUnused() = runBlocking {
        val source = File(app.cacheDir, "big.png").apply {
            outputStream().use { Bitmap.createBitmap(3000, 1500, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val photos = WallpaperPhotos(app)
        val name = photos.keep(Uri.fromFile(source))
        assertTrue(name.startsWith(PHOTO_WALLPAPER) && photos.file(name)!!.length() > 0)
        assertNull(photos.file(PHOTO_WALLPAPER + "../big"))
        assertNull(photos.file("Ocean"))
        photos.keepOnly(listOf(name, "Ocean"))
        assertNotNull(photos.file(name))
        photos.keepOnly(emptyList())
        assertNull(photos.file(name))
    }

    @Test
    fun aWallpaperIsKeptWithTheChatsSettings() {
        val settings = mapOf("!a:x" to ChatSettings(theme = "Teal", wallpaper = "Night"), "!b:x" to ChatSettings(wallpaper = "photo:1"))
        assertEquals(settings, parseChatSettings(chatSettingsJson(settings)))
    }
}
