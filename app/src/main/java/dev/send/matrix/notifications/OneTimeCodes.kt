package dev.send.matrix.notifications

private val CODE_WORDS = Regex("""\b(?:code|passcode|otp|pin|2fa|tan|verification|verify)\b""", RegexOption.IGNORE_CASE)
/** 4 to 8 digits, in one piece or as 123-456 / 123 456, or Google's G-123456. Not part of a price, a date, a time, a number or a link. */
private val CODE = Regex("""(?<![\w.,:/+#$€£=&?-])(?:[A-Z]-)?(\d{3}[- ]\d{3}|\d{4,8})(?![\w/%€$£]|[.,:-]\d)""")

/**
 * The one-time code in [text], as the notification offers to copy it; null when it has none, or several numbers that
 * could be it. Bots and bridged text messages send them.
 */
internal fun oneTimeCode(text: String): String? {
    if (!CODE_WORDS.containsMatchIn(text)) return null
    return CODE.findAll(text).map { match -> match.groupValues[1].filter(Char::isDigit) }.distinct().singleOrNull()
}
