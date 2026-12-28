package dev.send.matrix

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Im
import android.provider.ContactsContract.CommonDataKinds.Website
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Someone in the phone's contacts who has a Matrix address there. */
internal data class PhoneContact(
    val userId: String,
    val name: String,
    val lookupUri: Uri?,
    /** The raw contact that holds the Matrix ID; Send's own is joined to it ([ContactRows]). */
    val rawContactId: Long? = null,
)

/**
 * The phone's own contacts, where one has a Matrix address: kept as the plain Matrix ID in a chat (IM) field
 * named "Matrix", which the contacts app opens in Send (imto://matrix/…). Matrix links saved as a website, as Send
 * did before, are found too. Adding someone needs no permission (the contacts app does it); finding them asks for it first.
 * What is read stays in memory on the phone, unless [ContactRows] is on.
 */
internal object PhoneContacts {
    private val _people = MutableStateFlow<Map<String, PhoneContact>?>(null)
    /** By Matrix ID; null while they haven't been read, or may not be. */
    val people: StateFlow<Map<String, PhoneContact>?> = _people.asStateFlow()

    fun allowed(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /** Reads them again: contacts may have changed, or the permission been taken back. */
    suspend fun refresh(context: Context) = withContext(Dispatchers.IO) { readNow(context).also { BridgedContacts.refresh(context) } }

    /** [refresh] for a thread that may wait: what it found, or null when Send may not look or couldn't. */
    fun readNow(context: Context): Map<String, PhoneContact>? = read(context).also { _people.value = it }

    /** The contact with [userId], also in a process that has only just started. Not for the main thread. */
    fun find(context: Context, userId: String): PhoneContact? =
        (_people.value ?: readNow(context))?.get(userId) ?: BridgedContacts.find(context, userId)?.let { PhoneContact(userId, it.name, it.lookupUri) }

    /** The contact with [userId], as far as contacts have been read; followed while it is on screen. */
    @Composable
    fun shown(userId: String): PhoneContact? {
        val people by people.collectAsState()
        val bridged by BridgedContacts.byAddress.collectAsState()
        return people?.get(userId) ?: remember(bridged, userId) { BridgedContacts.of(userId)?.let { PhoneContact(userId, it.name, it.lookupUri) } }
    }

    private fun read(context: Context): Map<String, PhoneContact>? {
        if (!allowed(context)) return null
        return try {
            val found = linkedMapOf<String, PhoneContact>()
            val rows = context.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(ContactsContract.Data.DATA1, ContactsContract.Data.DISPLAY_NAME, ContactsContract.Data.CONTACT_ID, ContactsContract.Data.LOOKUP_KEY, ContactsContract.Data.RAW_CONTACT_ID),
                // Send's own rows are no source, or they would keep themselves; a contact kept only on the phone has no account type.
                "${ContactsContract.Data.MIMETYPE} IN (?, ?) AND (${ContactsContract.RawContacts.ACCOUNT_TYPE} IS NULL OR ${ContactsContract.RawContacts.ACCOUNT_TYPE} != ?)",
                arrayOf(Website.CONTENT_ITEM_TYPE, Im.CONTENT_ITEM_TYPE, ContactRows.ACCOUNT_TYPE),
                // The raw contact settles ties, so that the same one is found every time.
                "${ContactsContract.Data.DISPLAY_NAME} COLLATE LOCALIZED ASC, ${ContactsContract.Data.RAW_CONTACT_ID} ASC",
            ) ?: return null
            rows.use { row ->
                while (row.moveToNext()) {
                    val userId = matrixIdIn(row.getString(0)) ?: continue
                    val lookup = row.getString(3)?.let { ContactsContract.Contacts.getLookupUri(row.getLong(2), it) }
                    found.getOrPut(userId) { PhoneContact(userId, row.getString(1)?.ifBlank { null } ?: userId, lookup, row.getLong(4)) }
                }
            }
            found
        } catch (failure: Exception) {
            android.util.Log.w("Send", "Contacts could not be read", failure)
            null
        }
    }

    /** Opens the contacts app to add [userId] to a new contact or one that is there already. */
    fun addIntent(userId: String, name: String): Intent {
        // Someone on iMessage is found again by their number or email address; their Matrix ID says nothing to anybody else.
        val address = contactAddress(userId) ?: return addMatrixIntent(userId, name)
        return Intent(Intent.ACTION_INSERT_OR_EDIT)
            .setType(ContactsContract.Contacts.CONTENT_ITEM_TYPE)
            .putExtra(ContactsContract.Intents.Insert.NAME, name.takeIf { it != userId && !it.equals(address, ignoreCase = true) && phoneNumber(it) != address })
            .putExtra(if (address.startsWith("+")) ContactsContract.Intents.Insert.PHONE else ContactsContract.Intents.Insert.EMAIL, address)
    }

    @Suppress("DEPRECATION") // Contacts have no other field for a chat address.
    private fun addMatrixIntent(userId: String, name: String): Intent =
        Intent(Intent.ACTION_INSERT_OR_EDIT)
            .setType(ContactsContract.Contacts.CONTENT_ITEM_TYPE)
            .putExtra(ContactsContract.Intents.Insert.NAME, name.takeIf { it != userId })
            .putParcelableArrayListExtra(
                ContactsContract.Intents.Insert.DATA,
                arrayListOf(
                    ContentValues().apply {
                        put(ContactsContract.Data.MIMETYPE, Im.CONTENT_ITEM_TYPE)
                        put(Im.DATA, userId)
                        put(Im.PROTOCOL, Im.PROTOCOL_CUSTOM)
                        // Lower-cased, the host of the imto: address that the manifest has Send open.
                        put(Im.CUSTOM_PROTOCOL, "Matrix")
                    },
                ),
            )
}

private val MATRIX_TO_LINK = Regex("^(https?://)?(www\\.)?matrix\\.to/#/")

/** The Matrix ID that a contact's field or a link holds: plain, or as a matrix.to, matrix: or imto://matrix/ address. */
internal fun matrixIdIn(text: String?): String? {
    val value = text?.trim().orEmpty()
    val lower = value.lowercase()
    val id = when {
        value.startsWith("@") -> value
        lower.startsWith("matrix:u/") -> "@" + Uri.decode(value.substring("matrix:u/".length).substringBefore('?').substringBefore('/'))
        lower.startsWith("imto://matrix/") -> Uri.decode(value.substring("imto://matrix/".length).substringBefore('?'))
        else -> MATRIX_TO_LINK.find(lower)?.let { Uri.decode(value.substring(it.range.last + 1).substringBefore('?')) }
    }
    return id?.takeIf(::isMatrixUserId)
}

/** Whether [contact] is meant by what was [typed] so far. */
internal fun matchesContact(contact: PhoneContact, typed: String): Boolean =
    typed.isBlank() || contact.name.contains(typed.trim(), ignoreCase = true) || contact.userId.contains(typed.trim(), ignoreCase = true)

/** Shows someone in the contacts app, or adds them there. False when there is no such app. */
internal fun openContact(context: Context, userId: String, name: String, known: PhoneContact?): Boolean = try {
    context.startActivity(known?.lookupUri?.let { Intent(Intent.ACTION_VIEW, it) } ?: PhoneContacts.addIntent(userId, name))
    true
} catch (_: ActivityNotFoundException) {
    false
}

/** Asks to see the contacts, where [userId] may be one of them and Send may not look; null otherwise. */
@Composable
internal fun rememberContactsAccess(userId: String): (() -> Unit)? {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val bridged by BridgedContacts.byAddress.collectAsState()
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scope.launch { PhoneContacts.refresh(context.applicationContext) }
    }
    if (bridged != null || contactAddress(userId) == null || PhoneContacts.allowed(context)) return null
    return { ask.launch(Manifest.permission.READ_CONTACTS) }
}

/** New chat: contacts with a Matrix address, or the offer to look for them; [others] come below. */
@Composable
internal fun PhoneContactPicker(typed: String, leaveOut: Collection<String>, enabled: Boolean, onPick: (PhoneContact) -> Unit, modifier: Modifier = Modifier, others: LazyListScope.() -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val people by PhoneContacts.people.collectAsState()
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scope.launch { PhoneContacts.refresh(context) }
    }
    PhoneContactList(people?.values?.toList(), typed, leaveOut, enabled, onPick, onAllow = { permission.launch(Manifest.permission.READ_CONTACTS) }, modifier, others)
}

@Composable
internal fun PhoneContactList(
    /** Null when Send may not look. */
    people: List<PhoneContact>?,
    typed: String,
    leaveOut: Collection<String>,
    enabled: Boolean,
    onPick: (PhoneContact) -> Unit,
    onAllow: () -> Unit,
    modifier: Modifier = Modifier,
    others: LazyListScope.() -> Unit = {},
) {
    val shown = people.orEmpty().filter { it.userId !in leaveOut && it.userId != typed.trim() && matchesContact(it, typed) }
    LazyColumn(modifier) {
        if (people == null && typed.isBlank()) item(key = "allow contacts") {
            val colors = MaterialTheme.colorScheme
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).clickable(enabled = enabled, onClick = onAllow).padding(horizontal = 4.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Icon(Icons.Outlined.Contacts, contentDescription = null, tint = colors.primary, modifier = Modifier.padding(12.dp))
                Column {
                    Text(str(R.string.find_people_in_your_contacts), style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                    Text(str(R.string.shows_contacts_with_a_matrix_address_your), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
            }
        }
        if (people?.isEmpty() == true && typed.isBlank()) item(key = "no contacts") {
            Text(
                str(R.string.none_of_your_contacts_has_a_matrix),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 12.dp),
            )
        }
        if (shown.isNotEmpty()) item(key = "header") {
            Text(str(R.string.contacts), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp))
        }
        items(shown, key = { it.userId }) { contact ->
            PersonRow(contact.name, contact.userId, enabled, onClick = { onPick(contact) }) { Avatar(name = contact.name, size = 48.dp) }
        }
        others()
    }
}
