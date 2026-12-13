package dev.montb.basiccontacts.data

import android.content.Context
import android.net.Uri
import android.util.Base64
import dev.montb.basiccontacts.util.Images
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset

/**
 * Minimal self-contained vCard reader/writer, no external library. Handles the fields people
 * actually keep in a phone book: FN/N (name), TEL (phones), EMAIL, NOTE, PHOTO.
 *
 * Reads vCard 2.1 as well as 3.0/4.0, since 2.1 is what stock Android and many Chinese ROM
 * contact apps export: QUOTED-PRINTABLE values with a CHARSET (and their "=" soft line breaks),
 * bare type parameters ("TEL;HOME:"), and grouped properties ("item1.TEL", as iCloud and macOS
 * write). Each of those used to import as garbage or not at all. Writes vCard 3.0.
 * Run off the main thread (does file + provider I/O).
 */
object VCard {

    data class ImportResult(val imported: Int, val failed: Int)

    // --- import ---

    fun import(context: Context, uri: Uri, repo: ContactsRepository): ImportResult {
        // Read as UTF-8. Quoted-printable values are plain ASCII on disk and are decoded per
        // property in their own CHARSET (see text()).
        val text = context.contentResolver.openInputStream(uri)?.use { input ->
            input.bufferedReader(Charsets.UTF_8).use(BufferedReader::readText)
        } ?: return ImportResult(0, 0)

        var imported = 0
        var failed = 0
        for (card in splitCards(unfold(text))) {
            val contact = parseCard(card) ?: continue
            // Skip empty cards (no name and no data).
            if (contact.displayName.isBlank() &&
                contact.phones.all { it.value.isBlank() } &&
                contact.emails.isEmpty()
            ) continue
            // A photo the provider won't take must not cost the whole contact: retry without it.
            val ok = repo.insert(contact) ||
                (contact.newPhoto != null && repo.insert(contact.copy(newPhoto = null)))
            if (ok) imported++ else failed++
        }
        return ImportResult(imported, failed)
    }

    // The parse/escape helpers below are internal (not private) so unit tests in src/test
    // can exercise them directly, the public import/export entry points need a Context/Uri.

    /**
     * Rejoin folded lines. vCard folds long lines by starting a continuation with a space/tab;
     * a QUOTED-PRINTABLE value instead ends a line with "=" (a soft line break) and carries on
     * at the start of the next one.
     */
    internal fun unfold(text: String): String {
        val lines = text.replace("\r\n", "\n").replace("\r", "\n")
            .replace(Regex("\n[ \t]"), "")
            .split("\n")
        val out = StringBuilder()
        var i = 0
        while (i < lines.size) {
            var line = lines[i]
            while (isQuotedPrintable(line.substringBefore(':')) && line.endsWith("=") && i + 1 < lines.size) {
                i++
                line = line.dropLast(1) + lines[i]
            }
            out.append(line)
            if (i < lines.size - 1) out.append('\n')
            i++
        }
        return out.toString()
    }

    internal fun splitCards(text: String): List<String> {
        val cards = ArrayList<String>()
        val current = StringBuilder()
        var inside = false
        for (line in text.split("\n")) {
            when {
                line.startsWith("BEGIN:VCARD", ignoreCase = true) -> {
                    inside = true; current.clear()
                }
                line.startsWith("END:VCARD", ignoreCase = true) -> {
                    if (inside) cards.add(current.toString())
                    inside = false
                }
                inside -> current.append(line).append("\n")
            }
        }
        return cards
    }

    /** The property name of [key] without its group prefix: "item1.TEL;type=pref" is TEL. */
    internal fun propertyName(key: String): String =
        key.substringBefore(';').substringAfterLast('.').uppercase()

    private fun parseCard(card: String): EditableContact? {
        var fn = ""
        var structuredName = ""
        val phones = ArrayList<LabeledValue>()
        val emails = ArrayList<LabeledValue>()
        var note = ""
        var photo: ByteArray? = null

        for (raw in card.split("\n")) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val colon = line.indexOf(':')
            if (colon < 0) continue
            val key = line.substring(0, colon)
            val rawValue = line.substring(colon + 1)
            when (propertyName(key)) {
                "FN" -> fn = value(key, rawValue)
                "N" -> structuredName = displayNameFromN(text(key, rawValue))
                "TEL" -> value(key, rawValue).takeIf { it.isNotBlank() }
                    ?.let { phones.add(LabeledValue(it, labelFrom(key, "Mobile"))) }
                "EMAIL" -> value(key, rawValue).takeIf { it.isNotBlank() }
                    ?.let { emails.add(LabeledValue(it, labelFrom(key, "Home"))) }
                "NOTE" -> note = value(key, rawValue)
                // Embedded base64 photo (vCard 2.1 ENCODING=BASE64, 3.0 ENCODING=b). URI-valued
                // photos (VALUE=uri) are ignored: only inline data is portable offline. Shrunk to
                // contact size: a full-size camera photo made the whole contact fail to import.
                "PHOTO" -> if (key.contains("BASE64", true) || key.contains("ENCODING=b", true)) {
                    photo = runCatching {
                        Base64.decode(rawValue.replace(Regex("\\s"), ""), Base64.DEFAULT)
                    }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { Images.shrinkForContact(it) }
                }
            }
        }
        val displayName = fn.ifBlank { structuredName }
        return EditableContact(
            displayName = displayName,
            phones = phones.ifEmpty { listOf(LabeledValue("", EditableContact.PHONE_MOBILE)) },
            emails = emails,
            note = note,
            newPhoto = photo
        )
    }

    /** N is "Family;Given;Middle;Prefix;Suffix": read it in the order a name is said. */
    internal fun displayNameFromN(raw: String): String {
        val p = splitUnescaped(raw, ';').map { unescape(it).trim() }
        fun part(i: Int) = p.getOrNull(i).orEmpty()
        return listOf(part(3), part(1), part(2), part(0), part(4)).filter { it.isNotBlank() }.joinToString(" ")
    }

    /**
     * A friendly label from the type parameters: "TYPE=CELL", "type=work,voice", or vCard 2.1's
     * bare "TEL;HOME;VOICE". Generic types (VOICE, PREF, INTERNET, X-...) say nothing about which
     * number it is, so they fall back to [default].
     */
    internal fun labelFrom(key: String, default: String): String {
        val types = key.split(';').drop(1).flatMap { param ->
            val eq = param.indexOf('=')
            when {
                eq < 0 -> listOf(param)
                param.substring(0, eq).equals("TYPE", ignoreCase = true) -> param.substring(eq + 1).split(',')
                else -> emptyList()
            }
        }.map { it.trim().uppercase() }.filter { it.isNotEmpty() }
        for (t in types) {
            when (t) {
                "CELL", "MOBILE" -> return "Mobile"
                "HOME" -> return "Home"
                "WORK" -> return "Work"
            }
        }
        val other = types.firstOrNull { it !in GENERIC && !it.startsWith("X-") && it !in ENCODING_PARAMS }
        return other?.lowercase()?.replaceFirstChar { it.uppercase() } ?: default
    }

    private val GENERIC = setOf("VOICE", "PREF", "INTERNET", "OTHER", "MSG", "TEXT")
    private val ENCODING_PARAMS = setOf("QUOTED-PRINTABLE", "BASE64", "8BIT", "7BIT", "B")

    /** A property's value as text: quoted-printable and charset decoded, escapes undone. */
    private fun value(key: String, raw: String): String = unescape(text(key, raw)).trim()

    /** A property's value decoded from QUOTED-PRINTABLE / its CHARSET, escapes still in place. */
    private fun text(key: String, raw: String): String {
        if (!isQuotedPrintable(key)) return raw
        val charset = charsetOf(key) ?: Charsets.UTF_8
        return String(quotedPrintable(raw), charset)
    }

    internal fun isQuotedPrintable(key: String): Boolean = key.contains("QUOTED-PRINTABLE", ignoreCase = true)

    private fun charsetOf(key: String): Charset? =
        Regex("CHARSET=([^;:]+)", RegexOption.IGNORE_CASE).find(key)?.groupValues?.get(1)
            ?.let { runCatching { Charset.forName(it.trim()) }.getOrNull() }

    /** Decode "=E5=BC=A0" style quoted-printable into the bytes it stands for. */
    internal fun quotedPrintable(raw: String): ByteArray {
        val out = ByteArrayOutputStream(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '=' && i + 2 < raw.length) {
                val b = raw.substring(i + 1, i + 3).toIntOrNull(16)
                if (b != null) {
                    out.write(b)
                    i += 3
                    continue
                }
            }
            // Not an escape: the character itself (QP text is ASCII; anything else is kept as UTF-8).
            out.write(c.toString().toByteArray(Charsets.UTF_8))
            i++
        }
        return out.toByteArray()
    }

    /** Split [s] on [sep] where it isn't escaped with a backslash. */
    internal fun splitUnescaped(s: String, sep: Char): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                cur.append(c).append(s[i + 1]); i += 2; continue
            }
            if (c == sep) { out.add(cur.toString()); cur.clear() } else cur.append(c)
            i++
        }
        out.add(cur.toString())
        return out
    }

    /** Undo vCard escaping in one pass: \\ \n \N \, \; . Doing it as separate replaces read the
     *  "\n" inside an escaped backslash ("C:\\new") as a newline. */
    internal fun unescape(value: String): String {
        val out = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '\\' && i + 1 < value.length) {
                when (val n = value[i + 1]) {
                    'n', 'N' -> out.append('\n')
                    '\\', ',', ';', ':' -> out.append(n)
                    else -> out.append(c).append(n)
                }
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    /** Escapes undone and trimmed: the value as it should be stored. */
    internal fun decode(value: String): String = unescape(value).trim()

    // --- export ---

    /** [photoBytes] supplies the full-size photo for a contact id (or null = no photo);
     *  the caller wires it to ContactsRepository.readPhotoBytes. */
    fun export(
        context: Context,
        uri: Uri,
        contacts: List<ContactDetail>,
        photoBytes: (Long) -> ByteArray?
    ): Int {
        var written = 0
        val stream = context.contentResolver.openOutputStream(uri)
            ?: throw java.io.IOException("Couldn't open the file to write")
        stream.use { out ->
            out.bufferedWriter().use { w ->
                for (c in contacts) {
                    w.write("BEGIN:VCARD\r\n")
                    w.write("VERSION:3.0\r\n")
                    w.write("FN:${escape(c.displayName)}\r\n")
                    w.write("N:${escape(c.displayName)};;;;\r\n")
                    c.phones.forEach { p ->
                        w.write("TEL;TYPE=${typeParam(p.label)}:${escape(p.value)}\r\n")
                    }
                    c.emails.forEach { e ->
                        w.write("EMAIL;TYPE=${typeParam(e.label)}:${escape(e.value)}\r\n")
                    }
                    c.note?.takeIf { it.isNotBlank() }?.let {
                        w.write("NOTE:${escape(it)}\r\n")
                    }
                    if (c.photoUri != null) photoBytes(c.contactId)?.let { bytes ->
                        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                        w.write("PHOTO;ENCODING=b;TYPE=JPEG:$b64\r\n")
                    }
                    w.write("END:VCARD\r\n")
                    written++
                }
            }
        }
        return written
    }

    internal fun typeParam(label: String): String = when (label.uppercase()) {
        "MOBILE" -> "CELL"
        "HOME" -> "HOME"
        "WORK" -> "WORK"
        else -> "VOICE"
    }

    internal fun escape(value: String): String =
        value.replace("\\", "\\\\").replace(";", "\\;")
            .replace(",", "\\,").replace("\n", "\\n")
}
