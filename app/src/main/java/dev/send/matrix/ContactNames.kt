package dev.send.matrix

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

/*
 * BRG-10: the names the phone's contacts have for people on iMessage, for the account's other devices. A KaiOS phone
 * has no such contacts, so they go into the account data, which the homeserver stores and could read: they are
 * encrypted under a key made from the key backup's private key, which only verified devices and the holder of the
 * recovery key have. The same rules as the KaiOS app's rules/contacts.ts.
 */

internal const val CONTACT_NAMES_TYPE = "dev.send.contact_names"
private const val CONTACT_NAMES_INFO = "dev.send.contact_names.v1"
private const val MOST_NAMES = 5000
private const val LONGEST_NAME = 100

/** The plain text is a multiple of this long, so that its size says little about how many names there are. */
private const val PADDED_TO = 4096

/** What Settings can do about it; [on] is whether this device shares them. */
internal interface ContactNamesSharing {
    val on: StateFlow<Boolean>

    /** Throws with what to tell the user when it can't be turned on. */
    suspend fun turnOn(recoveryKeyOrPassphrase: String)

    /** Replaces what was uploaded with nothing. */
    suspend fun turnOff()
}

/** Of the [contacts], those for people in [userIds], by address: nothing else of the address book is shared. */
internal fun sharedNames(userIds: Collection<String>, contacts: Map<String, AddressContact>): Map<String, String> =
    userIds.asSequence()
        .mapNotNull(::contactAddress)
        .distinct()
        .sorted()
        .mapNotNull { address ->
            val name = contacts[address]?.name?.trim().orEmpty()
            if (name.isEmpty()) null else address to name.take(if (name.length > LONGEST_NAME && name[LONGEST_NAME - 1].isHighSurrogate()) LONGEST_NAME - 1 else LONGEST_NAME)
        }
        .take(MOST_NAMES)
        .toMap()

private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
    Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal(data)
    }

/** HKDF-SHA256 with 32 zero bytes of salt; [length] at most 64. */
private fun hkdf(input: ByteArray, info: String, length: Int): ByteArray {
    val extracted = hmac(ByteArray(32), input)
    val first = hmac(extracted, info.toByteArray() + 1.toByte())
    val second = hmac(extracted, first + info.toByteArray() + 2.toByte())
    return (first + second).copyOf(length)
}

internal fun contactNamesKey(backupKey: ByteArray): ByteArray = hkdf(backupKey, CONTACT_NAMES_INFO, 32)

private val base64 = java.util.Base64.getEncoder().withoutPadding()
private fun unbase64(text: String): ByteArray = java.util.Base64.getDecoder().decode(text)

private fun bound(userId: String) = "$CONTACT_NAMES_TYPE|1|$userId".toByteArray()

/** The content of the account data event: [names] under the [key] of [contactNamesKey], for [userId] alone. */
internal fun sealContactNames(key: ByteArray, userId: String, names: Map<String, String>, iv: ByteArray = ByteArray(12).also(SecureRandom()::nextBytes)): JSONObject {
    val text = JSONObject().put("names", JSONObject().also { all -> names.forEach { (address, name) -> all.put(address, name) } }).toString().toByteArray()
    // Spaces after the object are still the same JSON.
    val padded = text.copyOf((text.size / PADDED_TO + 1) * PADDED_TO).also { it.fill(' '.code.toByte(), text.size) }
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
    cipher.updateAAD(bound(userId))
    return JSONObject().put("v", 1).put("iv", base64.encodeToString(iv)).put("ciphertext", base64.encodeToString(cipher.doFinal(padded)))
}

/** The names in [content], or null when there are none to be had with this [backupKey]. */
internal fun openContactNames(backupKey: ByteArray, userId: String, content: JSONObject): Map<String, String>? = runCatching {
    if (content.getInt("v") != 1) return null
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(contactNamesKey(backupKey), "AES"), GCMParameterSpec(128, unbase64(content.getString("iv"))))
    cipher.updateAAD(bound(userId))
    val names = JSONObject(String(cipher.doFinal(unbase64(content.getString("ciphertext"))))).getJSONObject("names")
    names.keys().asSequence().mapNotNull { address -> (names.opt(address) as? String)?.takeIf { it.isNotEmpty() }?.let { address to it } }.toMap()
}.getOrNull()

// Secret storage (m.secret_storage.v1.aes-hmac-sha2), read here because the SDK hands out no secrets.

private const val BASE58_LETTERS = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"

/** The 32 bytes of a recovery key as written, or null when it isn't one. */
internal fun decodeRecoveryKey(text: String): ByteArray? {
    if (recoveryKeyShape(text) != RecoveryKeyShape.Whole) return null
    var number = BigInteger.ZERO
    for (letter in text.filterNot { it.isWhitespace() }) number = number * BigInteger.valueOf(58) + BigInteger.valueOf(BASE58_LETTERS.indexOf(letter).toLong())
    return number.toByteArray().takeLast(35).toByteArray().copyOfRange(2, 34)
}

private class SecretKeys(bytes: ByteArray) {
    val aes = bytes.copyOf(32)
    val mac = bytes.copyOfRange(32, 64)
}

private fun ctr(key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray =
    Cipher.getInstance("AES/CTR/NoPadding").run {
        init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        doFinal(data)
    }

private fun secretKeyFits(key: ByteArray, info: JSONObject): Boolean {
    val mac = info.optString("mac")
    // An account that says nothing to check against: the secret's own MAC still settles it.
    if (mac.isEmpty()) return true
    val keys = SecretKeys(hkdf(key, "", 64))
    return MessageDigest.isEqual(hmac(keys.mac, ctr(keys.aes, unbase64(info.getString("iv")), ByteArray(32))), unbase64(mac))
}

/** The secret storage key that [typed] (a recovery key or a passphrase) stands for, checked against [info]. */
internal fun secretStorageKey(typed: String, info: JSONObject): ByteArray? {
    decodeRecoveryKey(typed.trim())?.let { if (secretKeyFits(it, info)) return it }
    val phrase = info.optJSONObject("passphrase") ?: return null
    val spec = PBEKeySpec(typed.toCharArray(), phrase.getString("salt").toByteArray(), phrase.getInt("iterations"), phrase.optInt("bits", 256))
    val derived = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512").generateSecret(spec).encoded
    return derived.takeIf { secretKeyFits(it, info) }
}

/** The secret called [name], from its entry for this key; null when it was written with another. */
internal fun decryptSecret(key: ByteArray, name: String, encrypted: JSONObject): String? {
    val keys = SecretKeys(hkdf(key, name, 64))
    val ciphertext = unbase64(encrypted.getString("ciphertext"))
    if (!MessageDigest.isEqual(hmac(keys.mac, ciphertext), unbase64(encrypted.getString("mac")))) return null
    return String(ctr(keys.aes, unbase64(encrypted.getString("iv")), ciphertext))
}
