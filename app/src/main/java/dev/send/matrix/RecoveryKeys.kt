package dev.send.matrix

import java.math.BigInteger
import org.matrix.rustcomponents.sdk.RecoveryException

/**
 * What password managers can know the recovery key's field by: Element Web's ID for it, which people already have in
 * theirs. Those that only know logins see a password field.
 */
internal const val RECOVERY_KEY_HINT = "mx_securityKey"

internal enum class RecoveryKeyShape { Whole, Mistyped, NotAKey }

private const val BASE58 = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"

/**
 * Whether [text] can be a recovery key at all: base58 of 0x8B 0x01, 32 bytes and one that makes all of them XOR to 0
 * (https://spec.matrix.org/latest/client-server-api/#key-representation). Older accounts may have a phrase instead.
 */
internal fun recoveryKeyShape(text: String): RecoveryKeyShape {
    val key = text.filterNot { it.isWhitespace() }
    var number = BigInteger.ZERO
    for (letter in key) {
        val digit = BASE58.indexOf(letter)
        if (digit < 0) return if (looksLikeKey(key)) RecoveryKeyShape.Mistyped else RecoveryKeyShape.NotAKey
        number = number * BigInteger.valueOf(58) + BigInteger.valueOf(digit.toLong())
    }
    // The first byte is above 0x7F, so BigInteger puts a zero before it.
    val bytes = number.toByteArray().let { if (it.size == 36 && it[0] == 0.toByte()) it.copyOfRange(1, 36) else it }
    val whole = bytes.size == 35 && bytes[0] == 0x8B.toByte() && bytes[1] == 1.toByte() && bytes.fold(0) { all, byte -> all xor byte.toInt() } == 0
    return if (whole) RecoveryKeyShape.Whole else if (looksLikeKey(key)) RecoveryKeyShape.Mistyped else RecoveryKeyShape.NotAKey
}

private fun looksLikeKey(key: String) = key.startsWith("Es") && key.length in 40..56 && key.all { it.isLetterOrDigit() }

/** Why [key] didn't open this account's recovery, and what to do about it. */
internal fun recoveryFailure(key: String, failure: Throwable): String {
    val reason = when (failure) {
        is RecoveryException.SecretStorage -> failure.errorMessage
        is RecoveryException.Import -> failure.errorMessage
        else -> failure.message.orEmpty()
    }
    if (failure !is RecoveryException.SecretStorage) return if (reason.isBlank()) "That didn't work. Try again." else "That didn't work: $reason"
    val shape = recoveryKeyShape(key)
    return when {
        shape == RecoveryKeyShape.Mistyped -> "A character of that recovery key is wrong or missing. Compare it with the one you saved, or paste it."
        "MAC check" !in reason -> "That didn't work: $reason"
        shape == RecoveryKeyShape.Whole ->
            "That's a recovery key, but not the one this account uses now. It may be from before the key was changed, or from another account. " +
                "Look for a newer one, or verify with another device and make a new key there."
        else -> "That isn't this account's recovery key or security phrase."
    }
}
