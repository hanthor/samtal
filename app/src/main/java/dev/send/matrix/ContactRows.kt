package dev.send.matrix

import android.Manifest
import android.accounts.AbstractAccountAuthenticator
import android.accounts.Account
import android.accounts.AccountAuthenticatorResponse
import android.accounts.AccountManager
import android.app.Service
import android.content.AbstractThreadedSyncAdapter
import android.content.ContentProviderClient
import android.content.ContentProviderOperation
import android.content.Context
import android.content.Intent
import android.content.SyncResult
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.provider.ContactsContract
import android.provider.ContactsContract.AggregationExceptions
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import android.util.Log
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * "Message on Samtal" in the contacts app, for contacts with a Matrix ID (docs/rfcs/0007-send-in-contacts.md). Off
 * until it is turned on in Settings. Android ties such rows to an account of the phone, so there is one, without
 * anything to sign in to; removing it removes every row, and nothing else.
 *
 * Send writes only raw contacts of that account, and the entries that join each to the raw contact its Matrix ID is in.
 */
internal object ContactRows {
    /** Also in res/xml: contacts_authenticator, contacts_sync_adapter. */
    const val ACCOUNT_TYPE = "io.github.hanthor.samtal.contacts"
    /** Shown in the phone's settings and to other apps, so it never says who is signed in. */
    const val ACCOUNT_NAME = "Samtal"
    /** Also in res/xml/contacts_structure and the manifest. */
    const val ROW_TYPE = "vnd.android.cursor.item/vnd.io.github.hanthor.samtal.message"
    const val ROW_TITLE = "Samtal"

    val PERMISSIONS = arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

    /** The raw contact that Send's own was joined to. */
    private const val SOURCE = RawContacts.SYNC1
    /** The name as it was copied; Android may put a name together differently. */
    private const val NAME = RawContacts.SYNC2
    /** People per transaction, well below what Android takes at once. */
    private const val BATCH = 50
    private const val TAG = "ContactRows"

    /** One change at a time: passes, turning it on, and cleaning up. */
    private val lock = Any()

    /** What is written for one person, together; it is told its place in the batch, for references within it. */
    private fun interface Change {
        fun operations(first: Int): List<ContentProviderOperation>
    }

    private class Own(val id: Long, val userId: String?, val source: Long?, val name: String?, val deleted: Boolean)

    fun allowed(context: Context): Boolean = PERMISSIONS.all { context.checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED }

    private fun accounts(context: Context): List<Account> = AccountManager.get(context).getAccountsByType(ACCOUNT_TYPE).toList()

    /** Adds Send's account and the rows; false, and everything as before, where Android doesn't let it. */
    suspend fun turnOn(context: Context): Boolean = withContext(Dispatchers.IO) {
        synchronized(lock) {
            if (!allowed(context)) return@withContext false
            if (accounts(context).isEmpty() && !AccountManager.get(context).addAccountExplicitly(Account(ACCOUNT_NAME, ACCOUNT_TYPE), null, null)) return@withContext false
            SendSettings.get(context).setContactRowsLost(false)
            SendSettings.get(context).setContactRows(true)
            pass(context)
        }
        true
    }

    /**
     * Takes every row away: the switch was turned off, or the last account signed out. The account goes before the
     * switch, so that a process killed in between finds the switch on without it, and turns it off ([pass]).
     */
    fun turnOff(context: Context) = synchronized(lock) {
        val accounts = accounts(context)
        if (accounts.isNotEmpty() || SendSettings.get(context).contactRows.value) deleteRows(context)
        for (account in accounts) {
            if (!AccountManager.get(context).removeAccountExplicitly(account)) Log.w(TAG, "The account for contacts could not be removed")
        }
        SendSettings.get(context).setContactRowsLost(false)
        SendSettings.get(context).setContactRows(false)
    }

    /**
     * Android deletes the rows of an account that is gone, but only if its contacts storage noticed the account while
     * it was there: one added and soon removed leaves them behind. Without access to contacts it is left to Android.
     */
    private fun deleteRows(context: Context) {
        if (!allowed(context)) return
        try {
            context.contentResolver.delete(
                mine(RawContacts.CONTENT_URI, Account(ACCOUNT_NAME, ACCOUNT_TYPE)),
                "${RawContacts.ACCOUNT_TYPE} = ? AND ${RawContacts.ACCOUNT_NAME} = ?", arrayOf(ACCOUNT_TYPE, ACCOUNT_NAME),
            )
        } catch (failure: Exception) {
            Log.w(TAG, "The rows could not be deleted; they go with the account", failure)
        }
    }

    /** Makes the rows match the contacts as they are now; does nothing while the switch is off. */
    suspend fun reconcile(context: Context) = withContext(Dispatchers.IO) { reconcileNow(context) }

    /** [reconcile] for a thread that may wait. */
    fun reconcileNow(context: Context) = synchronized(lock) { pass(context) }

    private fun pass(context: Context) {
        val settings = SendSettings.get(context)
        if (!settings.contactRows.value) return
        if (!allowed(context)) {
            // Taken back in Android's settings. Removing Send's own account needs no permission.
            turnOff(context)
            settings.setContactRowsLost(true)
            PhoneContacts.readNow(context)
            return
        }
        // Removed in Android's settings.
        val account = accounts(context).firstOrNull() ?: return turnOff(context)
        // Unread isn't empty: no row goes because the contacts couldn't be looked at.
        val people = PhoneContacts.readNow(context) ?: return
        try {
            write(context, account, people)
        } catch (failure: Exception) {
            // Tried again when Send comes to the front.
            Log.w(TAG, "Contacts could not be updated", failure)
        }
    }

    private fun write(context: Context, account: Account, people: Map<String, PhoneContact>) {
        val wanted = people.values.filter { it.rawContactId != null }.associateBy { it.userId }
        val names = names(context, wanted.values.mapNotNull { it.rawContactId })
        val changes = mutableListOf<Change>()
        val kept = HashSet<String>()
        for (own in own(context, account)) {
            val person = wanted[own.userId]
            // One whose Matrix ID moved to another contact is made anew: joined to both, it would make one contact of two.
            if (person == null || own.deleted || own.source != person.rawContactId || !kept.add(person.userId)) {
                changes += Change { listOf(ContentProviderOperation.newDelete(mine(RawContacts.CONTENT_URI, account)).withSelection("${RawContacts._ID} = ?", arrayOf("${own.id}")).build()) }
            } else if (own.name != names[own.source]) {
                changes += Change { renamed(own, names[own.source], account) }
            }
        }
        for (row in inAnotherLanguage(context, account)) changes += Change { listOf(ContentProviderOperation.newUpdate(mine(Data.CONTENT_URI, account)).withSelection("${Data._ID} = ?", arrayOf("$row")).withValue(Data.DATA3, str(R.string.message_on_samtal)).build()) }
        for (person in wanted.values) if (person.userId !in kept) changes += Change { first -> added(person, names[person.rawContactId], account, first) }
        for (batch in changes.chunked(BATCH)) {
            val operations = ArrayList<ContentProviderOperation>()
            for (change in batch) operations += change.operations(operations.size)
            context.contentResolver.applyBatch(ContactsContract.AUTHORITY, operations)
        }
    }

    /** Send's raw contacts, also those the contacts app only marked as deleted. */
    private fun own(context: Context, account: Account): List<Own> = buildList {
        val rows = context.contentResolver.query(
            RawContacts.CONTENT_URI, arrayOf(RawContacts._ID, RawContacts.SOURCE_ID, SOURCE, NAME, RawContacts.DELETED),
            "${RawContacts.ACCOUNT_TYPE} = ? AND ${RawContacts.ACCOUNT_NAME} = ?", arrayOf(account.type, account.name), RawContacts._ID,
        ) ?: error("Contacts gave no answer")
        rows.use { while (it.moveToNext()) add(Own(it.getLong(0), it.getString(1), it.getString(2)?.toLongOrNull(), it.getString(3), it.getInt(4) != 0)) }
    }

    /** Rows written before Samtal's language was changed. */
    private fun inAnotherLanguage(context: Context, account: Account): List<Long> = buildList {
        val rows = context.contentResolver.query(
            Data.CONTENT_URI, arrayOf(Data._ID),
            "${RawContacts.ACCOUNT_TYPE} = ? AND ${RawContacts.ACCOUNT_NAME} = ? AND ${Data.MIMETYPE} = ? AND ${Data.DATA3} != ?",
            arrayOf(account.type, account.name, ROW_TYPE, str(R.string.message_on_samtal)), Data._ID,
        ) ?: error("Contacts gave no answer")
        rows.use { while (it.moveToNext()) add(it.getLong(0)) }
    }

    /** What each raw contact itself is called, whatever it is joined to. */
    private fun names(context: Context, rawContactIds: List<Long>): Map<Long, String> = buildMap {
        for (some in rawContactIds.distinct().chunked(500)) {
            val rows = context.contentResolver.query(
                RawContacts.CONTENT_URI, arrayOf(RawContacts._ID, RawContacts.DISPLAY_NAME_PRIMARY),
                "${RawContacts._ID} IN (${some.joinToString()})", null, null,
            ) ?: error("Contacts gave no answer")
            rows.use { while (it.moveToNext()) it.getString(1)?.ifBlank { null }?.let { name -> put(it.getLong(0), name) } }
        }
    }

    private fun added(person: PhoneContact, name: String?, account: Account, first: Int): List<ContentProviderOperation> = buildList {
        fun row(type: String) = ContentProviderOperation.newInsert(mine(Data.CONTENT_URI, account)).withValueBackReference(Data.RAW_CONTACT_ID, first).withValue(Data.MIMETYPE, type)
        add(
            ContentProviderOperation.newInsert(mine(RawContacts.CONTENT_URI, account)).withYieldAllowed(true)
                .withValue(RawContacts.ACCOUNT_TYPE, account.type).withValue(RawContacts.ACCOUNT_NAME, account.name)
                .withValue(RawContacts.SOURCE_ID, person.userId).withValue(SOURCE, "${person.rawContactId}").withValue(NAME, name).build(),
        )
        // Android warns that joining may go wrong without a name.
        if (name != null) add(row(StructuredName.CONTENT_ITEM_TYPE).withValue(StructuredName.DISPLAY_NAME, name).build())
        add(row(ROW_TYPE).withValue(Data.DATA1, person.userId).withValue(Data.DATA2, ROW_TITLE).withValue(Data.DATA3, str(R.string.message_on_samtal)).build())
        // Only here: someone who separates the two by hand means it.
        add(
            ContentProviderOperation.newUpdate(syncing(AggregationExceptions.CONTENT_URI))
                .withValue(AggregationExceptions.TYPE, AggregationExceptions.TYPE_KEEP_TOGETHER)
                .withValue(AggregationExceptions.RAW_CONTACT_ID1, person.rawContactId)
                .withValueBackReference(AggregationExceptions.RAW_CONTACT_ID2, first).build(),
        )
    }

    /** The contact has another name now; what joins the two stays as it is. */
    private fun renamed(own: Own, name: String?, account: Account): List<ContentProviderOperation> = buildList {
        add(
            ContentProviderOperation.newDelete(mine(Data.CONTENT_URI, account)).withYieldAllowed(true)
                .withSelection("${Data.RAW_CONTACT_ID} = ? AND ${Data.MIMETYPE} = ?", arrayOf("${own.id}", StructuredName.CONTENT_ITEM_TYPE)).build(),
        )
        if (name != null) {
            add(
                ContentProviderOperation.newInsert(mine(Data.CONTENT_URI, account)).withValue(Data.RAW_CONTACT_ID, own.id)
                    .withValue(Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE).withValue(StructuredName.DISPLAY_NAME, name).build(),
            )
        }
        add(ContentProviderOperation.newUpdate(mine(RawContacts.CONTENT_URI, account)).withSelection("${RawContacts._ID} = ?", arrayOf("${own.id}")).withValue(NAME, name).build())
    }

    private fun syncing(uri: Uri): Uri = uri.buildUpon().appendQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, "true").build()

    /** [uri] for writing as Send's account, which Android then keeps the change to. */
    private fun mine(uri: Uri, account: Account): Uri = syncing(uri).buildUpon()
        .appendQueryParameter(RawContacts.ACCOUNT_NAME, account.name).appendQueryParameter(RawContacts.ACCOUNT_TYPE, account.type).build()

    /** Whether [intent] is a tap on one of the rows, or says so: any app can send one. */
    fun isTap(intent: Intent?): Boolean = intent?.action == Intent.ACTION_VIEW && intent.type == ROW_TYPE

    /** Whose row [uri] is; null unless it is one of Send's own in the phone's contacts. */
    suspend fun personIn(context: Context, uri: Uri?): String? = withContext(Dispatchers.IO) {
        if (uri?.scheme != "content" || uri.authority != ContactsContract.AUTHORITY) return@withContext null
        try {
            context.contentResolver.query(uri, arrayOf(Data.MIMETYPE, RawContacts.ACCOUNT_TYPE, Data.DATA1), null, null, null)?.use { row ->
                if (row.moveToFirst() && row.getString(0) == ROW_TYPE && row.getString(1) == ACCOUNT_TYPE) matrixIdIn(row.getString(2)) else null
            }
        } catch (failure: Exception) {
            // Gone since, not a row's address at all, or no access to contacts.
            Log.w(TAG, "The contact's row could not be read", failure)
            null
        }
    }
}

/**
 * The direct chat a tap on [userId]'s row opens: the one of the account on screen, or else of the first other account
 * that has one, as its account and room. None is ever created for it.
 */
internal suspend fun chatOfContact(userId: String, shown: String, accounts: List<String>, existing: suspend (accountId: String, userId: String) -> String?): Pair<String, String>? {
    for (id in listOf(shown) + (accounts - shown)) {
        try {
            existing(id, userId)?.let { return id to it }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // Its session may not open while offline; another account may still have the chat.
            Log.w("ContactRows", "An account's chats could not be looked at", failure)
        }
    }
    return null
}

/** Why Send is not in the contacts app: access wasn't given, or was taken back. */
@Composable
internal fun ContactRowsDialog(takenBack: Boolean, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (takenBack) str(R.string.samtal_is_no_longer_in_your_contacts) else str(R.string.samtal_cant_show_in_your_contacts)) },
        text = {
            Text(
                if (takenBack) str(R.string.it_may_not_use_your_contacts_any)
                else str(R.string.it_needs_access_to_your_contacts_for),
            )
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("OK") } },
    )
}

/** There is nothing to sign in to: "Add account" in the phone's settings leads to the switch in Send's. */
internal class ContactsAuthenticator(private val context: Context) : AbstractAccountAuthenticator(context) {
    override fun addAccount(response: AccountAuthenticatorResponse?, accountType: String?, authTokenType: String?, requiredFeatures: Array<out String>?, options: Bundle?) = Bundle().apply {
        putParcelable(
            AccountManager.KEY_INTENT,
            Intent(context, MainActivity::class.java).setAction(Intent.ACTION_APPLICATION_PREFERENCES).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    override fun editProperties(response: AccountAuthenticatorResponse?, accountType: String?): Bundle = unsupported()
    override fun confirmCredentials(response: AccountAuthenticatorResponse?, account: Account?, options: Bundle?): Bundle = unsupported()
    override fun getAuthToken(response: AccountAuthenticatorResponse?, account: Account?, authTokenType: String?, options: Bundle?): Bundle = unsupported()
    override fun getAuthTokenLabel(authTokenType: String?): String? = null
    override fun updateCredentials(response: AccountAuthenticatorResponse?, account: Account?, authTokenType: String?, options: Bundle?): Bundle = unsupported()
    override fun hasFeatures(response: AccountAuthenticatorResponse?, account: Account?, features: Array<out String>?) = Bundle().apply { putBoolean(AccountManager.KEY_BOOLEAN_RESULT, false) }

    private fun unsupported() = Bundle().apply {
        putInt(AccountManager.KEY_ERROR_CODE, AccountManager.ERROR_CODE_UNSUPPORTED_OPERATION)
        putString(AccountManager.KEY_ERROR_MESSAGE, "There is nothing to sign in to")
    }
}

class ContactsAuthenticatorService : Service() {
    override fun onBind(intent: Intent?): IBinder? = ContactsAuthenticator(this).iBinder
}

/** Talks to no server: Android asking for a sync only makes the rows match the contacts. */
internal class ContactsSyncAdapter(context: Context) : AbstractThreadedSyncAdapter(context, true) {
    override fun onPerformSync(account: Account?, extras: Bundle?, authority: String?, provider: ContentProviderClient?, syncResult: SyncResult?) = ContactRows.reconcileNow(context)
}

class ContactsSyncService : Service() {
    override fun onBind(intent: Intent?): IBinder? = adapter(this).syncAdapterBinder

    private companion object {
        private var adapter: ContactsSyncAdapter? = null

        /** One for the process, as Android asks for. */
        @Synchronized
        fun adapter(context: Context) = adapter ?: ContactsSyncAdapter(context.applicationContext).also { adapter = it }
    }
}
