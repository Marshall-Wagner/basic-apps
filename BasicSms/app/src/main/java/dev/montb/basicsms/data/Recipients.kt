package dev.montb.basicsms.data

/**
 * Turns what was typed or handed over (an "smsto:" link, a share) into numbers SMS can be sent
 * to. Pure, so it is unit-tested (RecipientsTest).
 *
 * SmsManager throws on an empty or malformed destination, and that exception used to crash the
 * app on Send. A link can also carry several numbers ("smsto:+1555;+1666"), which SmsManager
 * rejects as one address; each is sent to separately instead.
 */
object Recipients {

    private val ALLOWED = Regex("[0-9+#*() .\\-]+")

    /** The sendable numbers in [address], in order, without duplicates. Empty if none. */
    fun parse(address: String): List<String> =
        address.split(';', ',')
            .map { it.trim() }
            .filter { isSendable(it) }
            .distinct()

    /** Digits with the usual phone punctuation, and at least one digit. */
    fun isSendable(number: String): Boolean =
        number.isNotEmpty() && ALLOWED.matches(number) && number.any { it.isDigit() }
}
