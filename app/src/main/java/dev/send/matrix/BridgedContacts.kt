package dev.send.matrix

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Someone in the phone's contacts, by a phone number or an email address there. */
internal data class AddressContact(val name: String, val photo: String?, val lookupUri: Uri?)

/**
 * The bridged person's phone number (`+31612345678`) or email address (in lower case), where their Matrix ID is made of
 * it: iMessage, on the bridges of a Beeper account. Nobody else has an address on beeper.local, so no other server's
 * user can pass for a contact this way. Other networks number their people in ways of their own.
 *
 * `@sh-imessage_31612345678:beeper.local`, `…_maya=40example.org:…`, and `…_tel=3a=2b31612345678:…` by newer bridges.
 */
internal fun contactAddress(userId: String): String? {
    // Asked of every sender, hero and member converted, nearly none of them bridged: the suffix and the
    // network's name settle those without the regex.
    if (!userId.endsWith(":beeper.local") || "imessage" !in userId) return null
    val written = IMESSAGE_USER.matchEntire(userId)?.groupValues?.get(1) ?: return null
    val address = decodeLocalpart(written).removePrefix("tel:").removePrefix("mailto:")
    val digits = address.removePrefix("+")
    return when {
        // Shorter ones are the numbers of services, which belong to one country's network.
        digits.length in 8..15 && digits[0] != '0' && digits.all { it in '0'..'9' } -> "+$digits"
        address.indexOf('@') > 0 -> address.lowercase(Locale.ROOT)
        else -> null
    }
}

private val IMESSAGE_USER = Regex("""@[a-z0-9-]*imessage[a-z0-9-]*_(.+):beeper\.local""")

/** Undoes how bridges put other characters into a Matrix ID: `=40` for "@", `_a` for "A", `__` for "_". */
private val ESCAPED_LOCALPART = Regex("=([0-9a-fA-F]{2})|_([a-z_])")

private fun decodeLocalpart(text: String): String =
    ESCAPED_LOCALPART.replace(text) { found ->
        val (hex, letter) = found.destructured
        if (hex.isNotEmpty()) hex.toInt(16).toChar().toString() else letter.uppercase(Locale.ROOT)
    }

/**
 * The contacts behind bridged people ([contactAddress]): their name and picture there stand in for what the bridge knows,
 * often a bare number. Read once such a person is seen, and only if Send may see the contacts. For showing only: what is
 * sent from here, such as a mention, never has a contact's name in it.
 */
internal object BridgedContacts {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val _byAddress = MutableStateFlow<Map<String, AddressContact>?>(null)
    /** The pictures among [_byAddress], for [photo] to ask without walking every contact per picture. */
    @Volatile private var photoUrls: Set<String> = emptySet()
    /** By phone number or email address; null while they haven't been read, or may not be. */
    val byAddress: StateFlow<Map<String, AddressContact>?> = _byAddress.asStateFlow()
    /** Someone who may be in the contacts was seen. Before that, there is no reason to read them. */
    @Volatile private var wanted = false

    /** The contact of a bridged person, from what was read; the first time it is asked for, that is looked up meanwhile. */
    fun of(userId: String): AddressContact? {
        val address = contactAddress(userId) ?: return null
        if (!wanted) {
            wanted = true
            AppText.context.applicationContext.let { context -> scope.launch { read(context) } }
        }
        return _byAddress.value?.get(address)
    }

    /** Everyone read from the contacts, reading them first if need be; null if Send may not. Not for the main thread. */
    fun all(context: Context): Map<String, AddressContact>? {
        wanted = true
        return _byAddress.value ?: read(context)
    }

    /** As [of], but waits for them to be read. Not for the main thread. */
    fun find(context: Context, userId: String): AddressContact? {
        val address = contactAddress(userId) ?: return null
        wanted = true
        return (_byAddress.value ?: read(context))?.get(address)
    }

    /** What [userId] is shown as; [name] is what the network calls them. */
    fun name(userId: String, name: String?): String? = of(userId)?.name ?: name

    /** The picture [userId] is shown with; [url] is the network's. */
    fun picture(userId: String, url: String?): String? = of(userId)?.photo ?: url

    /** Reads them again where they are needed: contacts may have changed, or the permission been given or taken back. */
    fun refresh(context: Context) { if (wanted) read(context) }

    private fun read(context: Context): Map<String, AddressContact>? = query(context).also { found ->
        photoUrls = found?.values?.mapNotNullTo(HashSet()) { it.photo }.orEmpty()
        _byAddress.value = found
    }

    private fun query(context: Context): Map<String, AddressContact>? {
        if (!PhoneContacts.allowed(context)) return null
        return try {
            val found = HashMap<String, AddressContact>()
            val country by lazy { country(context) }
            context.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(ContactsContract.Data.MIMETYPE, ContactsContract.Data.DATA1, Phone.NORMALIZED_NUMBER, ContactsContract.Data.DISPLAY_NAME, ContactsContract.Data.PHOTO_URI, ContactsContract.Data.CONTACT_ID, ContactsContract.Data.LOOKUP_KEY),
                "${ContactsContract.Data.MIMETYPE} IN (?, ?)",
                arrayOf(Phone.CONTENT_ITEM_TYPE, Email.CONTENT_ITEM_TYPE),
                // The contact settles ties, so that the same one is found every time.
                "${ContactsContract.Data.CONTACT_ID} ASC",
            )?.use { row ->
                while (row.moveToNext()) {
                    val value = row.getString(1)?.trim().orEmpty()
                    val name = row.getString(3)?.trim()?.ifEmpty { null } ?: continue
                    val address = if (row.getString(0) == Email.CONTENT_ITEM_TYPE) value.lowercase(Locale.ROOT)
                        // Android has worked out most of them, by the country the phone was in when they were saved.
                        else row.getString(2)?.takeIf { it.startsWith("+") } ?: phoneNumber(value) ?: PhoneNumberUtils.formatNumberToE164(value, country) ?: continue
                    if (address.isEmpty() || address in found) continue
                    found[address] = AddressContact(name, row.getString(4), row.getString(6)?.let { ContactsContract.Contacts.getLookupUri(row.getLong(5), it) })
                }
            } ?: return null
            found
        } catch (failure: Exception) {
            android.util.Log.w("Send", "Contacts could not be read", failure)
            null
        }
    }

    /** Whose numbers are written without a country code; asking the SIM card for it needs no permission. */
    private fun country(context: Context): String {
        val phone = context.getSystemService(TelephonyManager::class.java)
        return (phone?.simCountryIso?.ifEmpty { null } ?: phone?.networkCountryIso?.ifEmpty { null } ?: Locale.getDefault().country).uppercase(Locale.ROOT)
    }

    /**
     * The picture of a contact at [url], about [sizePx] square; null when it is none of those read here. A picture's
     * address can come from the network too, and must not make Send open anything else on the phone.
     */
    fun photo(context: Context, url: String, sizePx: Int): Bitmap? {
        if (url !in photoUrls) return null
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, Uri.parse(url))) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val shorter = minOf(info.size.width, info.size.height)
            if (shorter > sizePx) decoder.setTargetSampleSize(shorter / sizePx)
        }
    }
}
