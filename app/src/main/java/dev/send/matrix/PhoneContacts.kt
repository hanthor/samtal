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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Someone in the phone's contacts who has a Matrix address there. */
internal data class PhoneContact(val userId: String, val name: String, val lookupUri: Uri?)

/**
 * The phone's own contacts, where one has a Matrix address: kept as a matrix.to web address, which every contacts app
 * shows and syncs. Adding someone needs no permission (the contacts app does it); finding them asks for it first.
 * What is read stays in memory on the phone.
 */
internal object PhoneContacts {
    private val _people = MutableStateFlow<Map<String, PhoneContact>?>(null)
    /** By Matrix ID; null while they haven't been read, or may not be. */
    val people: StateFlow<Map<String, PhoneContact>?> = _people.asStateFlow()

    fun allowed(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /** Reads them again: contacts may have changed, or the permission been taken back. */
    suspend fun refresh(context: Context) = withContext(Dispatchers.IO) { _people.value = read(context) }

    /** The contact with [userId], also in a process that has only just started. Not for the main thread. */
    fun find(context: Context, userId: String): PhoneContact? = (_people.value ?: read(context).also { _people.value = it })?.get(userId)

    private fun read(context: Context): Map<String, PhoneContact>? {
        if (!allowed(context)) return null
        return try {
            val found = linkedMapOf<String, PhoneContact>()
            context.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(ContactsContract.Data.DATA1, ContactsContract.Data.DISPLAY_NAME, ContactsContract.Data.CONTACT_ID, ContactsContract.Data.LOOKUP_KEY),
                "${ContactsContract.Data.MIMETYPE} IN (?, ?)",
                arrayOf(Website.CONTENT_ITEM_TYPE, Im.CONTENT_ITEM_TYPE),
                "${ContactsContract.Data.DISPLAY_NAME} COLLATE LOCALIZED ASC",
            )?.use { row ->
                while (row.moveToNext()) {
                    val userId = matrixIdIn(row.getString(0)) ?: continue
                    val lookup = row.getString(3)?.let { ContactsContract.Contacts.getLookupUri(row.getLong(2), it) }
                    found.getOrPut(userId) { PhoneContact(userId, row.getString(1)?.ifBlank { null } ?: userId, lookup) }
                }
            }
            found
        } catch (failure: Exception) {
            android.util.Log.w("Send", "Contacts could not be read", failure)
            null
        }
    }

    /** Opens the contacts app to add [userId] to a new contact or one that is there already. */
    fun addIntent(userId: String, name: String): Intent =
        Intent(Intent.ACTION_INSERT_OR_EDIT)
            .setType(ContactsContract.Contacts.CONTENT_ITEM_TYPE)
            .putExtra(ContactsContract.Intents.Insert.NAME, name.takeIf { it != userId })
            .putParcelableArrayListExtra(
                ContactsContract.Intents.Insert.DATA,
                arrayListOf(
                    ContentValues().apply {
                        put(ContactsContract.Data.MIMETYPE, Website.CONTENT_ITEM_TYPE)
                        put(Website.URL, matrixLink(userId))
                        put(Website.TYPE, Website.TYPE_CUSTOM)
                        put(Website.LABEL, "Matrix")
                    },
                ),
            )
}

internal fun matrixLink(userId: String): String = "https://matrix.to/#/$userId"

/** The Matrix ID that a contact's field or a link holds: plain, as a matrix.to link or as a matrix: address. */
internal fun matrixIdIn(text: String?): String? {
    val value = text?.trim().orEmpty()
    val lower = value.lowercase()
    val id = when {
        value.startsWith("@") -> value
        lower.startsWith("matrix:u/") -> "@" + Uri.decode(value.substring("matrix:u/".length).substringBefore('?').substringBefore('/'))
        else -> Regex("^(https?://)?(www\\.)?matrix\\.to/#/").find(lower)?.let { Uri.decode(value.substring(it.range.last + 1).substringBefore('?')) }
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

/** New chat: contacts with a Matrix address, or the offer to look for them. */
@Composable
internal fun PhoneContactPicker(typed: String, leaveOut: Collection<String>, enabled: Boolean, onPick: (PhoneContact) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val people by PhoneContacts.people.collectAsState()
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scope.launch { PhoneContacts.refresh(context) }
    }
    PhoneContactList(people?.values?.toList(), typed, leaveOut, enabled, onPick, onAllow = { permission.launch(Manifest.permission.READ_CONTACTS) }, modifier)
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
) {
    val colors = MaterialTheme.colorScheme
    val row = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
    if (people == null) {
        if (typed.isBlank()) Row(
            modifier.then(row).clickable(enabled = enabled, onClick = onAllow).padding(horizontal = 4.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Icon(Icons.Outlined.Contacts, contentDescription = null, tint = colors.primary, modifier = Modifier.padding(12.dp))
            Column {
                Text("Find people in your contacts", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                Text("Shows contacts with a Matrix address. Your contacts stay on this phone.", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
        }
        return
    }
    val shown = people.filter { it.userId !in leaveOut && it.userId != typed.trim() && matchesContact(it, typed) }
    if (people.isEmpty() && typed.isBlank()) Text(
        "None of your contacts has a Matrix address yet. Tap someone's picture in a chat to add them.",
        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, modifier = modifier.padding(vertical = 12.dp),
    )
    LazyColumn(modifier) {
        if (shown.isNotEmpty()) item(key = "header") {
            Text("Contacts", style = MaterialTheme.typography.titleSmall, color = colors.primary, modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp))
        }
        items(shown, key = { it.userId }) { contact ->
            Row(
                row.clickable(enabled = enabled) { onPick(contact) }.padding(horizontal = 4.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Avatar(name = contact.name, size = 48.dp)
                Column {
                    Text(contact.name, style = MaterialTheme.typography.titleMedium, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(contact.userId, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
