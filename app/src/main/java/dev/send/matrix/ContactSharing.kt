package dev.send.matrix

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.activity.result.contract.ActivityResultContract
import java.io.File

internal const val VCARD_MIMETYPE = "text/x-vcard"

/** Whether an attachment is a contact card. */
internal fun isContactCard(mimetype: String?, filename: String): Boolean =
    mimetype?.substringBefore(';')?.lowercase() in setOf("text/x-vcard", "text/vcard", "text/directory") || filename.endsWith(".vcf", ignoreCase = true)

/** Picks one phone number in the contacts app, which grants reading just that entry: no contacts permission needed. */
internal class PickPhoneNumber : ActivityResultContract<Unit, Uri?>() {
    override fun createIntent(context: Context, input: Unit): Intent = Intent(Intent.ACTION_PICK).setType(Phone.CONTENT_TYPE)
    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = intent?.data?.takeIf { resultCode == Activity.RESULT_OK }
}

/** A vCard 3.0 with [name] and [number]. */
internal fun vCard(name: String, number: String): String {
    fun escape(value: String) = value.replace("\\", "\\\\").replace("\r\n", "\\n").replace("\n", "\\n").replace(";", "\\;").replace(",", "\\,")
    return listOf("BEGIN:VCARD", "VERSION:3.0", "N:;${escape(name)};;;", "FN:${escape(name)}", "TEL;TYPE=CELL:${escape(number)}", "END:VCARD")
        .joinToString("\r\n", postfix = "\r\n")
}

/** Writes the picked contact as a card into the composer's cache, ready to send as an attachment. */
internal fun contactCard(context: Context, picked: Uri): SharedFile {
    val (name, number) = context.contentResolver.query(picked, arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER), null, null, null)?.use { row ->
        if (row.moveToFirst()) row.getString(0).orEmpty() to row.getString(1).orEmpty() else null
    } ?: error(str(R.string.this_contact_couldnt_be_read))
    check(number.isNotBlank()) { str(R.string.this_contact_has_no_phone_number) }
    val shown = name.ifBlank { number }
    val dir = context.cacheDir.resolve("composer/${java.util.UUID.randomUUID()}").apply { mkdirs() }
    val file = File(dir, "${safeFileName(shown.replace('/', ' '))}.vcf").apply { writeText(vCard(shown, number)) }
    return SharedFile(file, file.name, VCARD_MIMETYPE)
}
