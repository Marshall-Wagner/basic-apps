package dev.montb.basicsms.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.Telephony
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.zip.ZipInputStream

/**
 * Imports SMS *and* MMS from a backup .zip made by the F-Droid app
 * "SMS Import / Export" (package com.github.tmo1.sms_ie).
 *
 * Format inside the zip:
 *  - NDJSON file(s) (one JSON object per line). SMS and MMS are interleaved.
 *      SMS row:  { address, body, date (millis, string), type (1=inbox,2=sent),
 *                  read, sub_id }
 *      MMS row:  { date / date_sent, msg_box (1=inbox,2=sent), sub_id,
 *                  "__recipient_addresses__"/"addresses": [...],
 *                  "__parts__": [ { ct, text, _data, ... }, ... ] }
 *  - a "data/" folder with attachment files referenced by each part's "_data".
 *
 * SMS rows go into the system SMS store, de-duplicated and batched off the main thread.
 * The MMS parsing below is kept (and unit-tested) for when MMS import is added.
 */
object SmsImporter {

    /** [mms]: picture messages found in the backup and not imported (see [importFromZip]). */
    data class Result(val imported: Int, val skipped: Int, val errors: Int, val mms: Int = 0)

    private const val BATCH = 300

    /** Identifies a message for de-duplication: same number, same moment, same text. */
    private data class Key(val address: String, val date: Long, val bodyHash: Int)

    /**
     * Import the SMS in a backup into the SYSTEM SMS store, which is what the app shows.
     *
     * It used to write into the app's own Room database, which the screens stopped reading when
     * they moved to the system store, so an import reported "Imported 5000 messages" and none of
     * them ever appeared. Duplicates are checked against the system store and against earlier
     * lines of the same file.
     *
     * Picture messages (MMS) are counted and reported, not imported: storing an MMS means
     * rebuilding its parts in the system MMS store, and the thread view shows SMS only, so they
     * would be stored without ever being visible.
     */
    suspend fun importFromZip(context: Context, zipUri: Uri): Result = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val seen = existingKeys(context)
        var imported = 0
        var skipped = 0
        var errors = 0
        var mms = 0
        val batch = ArrayList<ContentValues>(BATCH)

        fun flush() {
            if (batch.isEmpty()) return
            imported += resolver.bulkInsert(Telephony.Sms.CONTENT_URI, batch.toTypedArray())
            batch.clear()
        }

        val stream = resolver.openInputStream(zipUri) ?: throw IOException("Couldn't open the backup file")
        stream.use { raw ->
            ZipInputStream(raw).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory && entry.name.lowercase().endsWith(".ndjson")) {
                        val reader = zip.bufferedReader(Charsets.UTF_8)
                        var line = reader.readLine()
                        while (line != null) {
                            val text = line.trim()
                            if (text.isNotEmpty()) {
                                val o = runCatching { JSONObject(text) }.getOrNull()
                                when {
                                    o == null -> if (looksLikeMessage(text)) errors++
                                    isMms(o) -> mms++
                                    else -> {
                                        val e = runCatching { parseSms(o) }.getOrNull()
                                        if (e == null) {
                                            // Count only genuine parse failures (best-effort).
                                            if (looksLikeMessage(text)) errors++
                                        } else if (!seen.add(Key(e.address, e.timestamp, e.body.hashCode()))) {
                                            skipped++
                                        } else {
                                            batch += valuesOf(e)
                                            if (batch.size >= BATCH) flush()
                                        }
                                    }
                                }
                            }
                            line = reader.readLine()
                        }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
        }
        flush()
        Result(imported, skipped, errors, mms)
    }

    /** Every SMS already in the system store, as de-duplication keys. */
    private fun existingKeys(context: Context): HashSet<Key> {
        val out = HashSet<Key>()
        context.contentResolver.query(
            Telephony.Sms.CONTENT_URI,
            arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.DATE, Telephony.Sms.BODY),
            null, null, null
        )?.use { c ->
            val a = c.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
            val d = c.getColumnIndexOrThrow(Telephony.Sms.DATE)
            val b = c.getColumnIndexOrThrow(Telephony.Sms.BODY)
            while (c.moveToNext()) {
                out += Key(c.getString(a) ?: "", c.getLong(d), (c.getString(b) ?: "").hashCode())
            }
        }
        return out
    }

    private fun valuesOf(e: MessageEntity) = ContentValues().apply {
        put(Telephony.Sms.ADDRESS, e.address)
        put(Telephony.Sms.BODY, e.body)
        put(Telephony.Sms.DATE, e.timestamp)
        put(Telephony.Sms.TYPE, if (e.incoming) Telephony.Sms.MESSAGE_TYPE_INBOX else Telephony.Sms.MESSAGE_TYPE_SENT)
        put(Telephony.Sms.READ, if (e.read) 1 else 0)
        // Old messages: never counted as new by any app.
        put(Telephony.Sms.SEEN, 1)
        if (e.subId >= 0) put(Telephony.Sms.SUBSCRIPTION_ID, e.subId)
    }

    /** An MMS row (parts or a message box), as opposed to a plain SMS. */
    internal fun isMms(o: JSONObject): Boolean =
        o.has("__parts__") || o.has("parts") || o.has("msg_box")

    // internal (not private) so unit tests can exercise the NDJSON parsing directly.
    internal fun looksLikeMessage(line: String): Boolean =
        line.startsWith("{") && (line.contains("\"date\"") || line.contains("\"body\"") ||
            line.contains("\"msg_box\"") || line.contains("\"__parts__\""))

    /** Parse one NDJSON line (SMS or MMS) into a MessageEntity, or null if not usable.
     *  internal (not private) so unit tests can drive it with sample lines. */
    internal fun parseLine(line: String, attachments: Map<String, File>): MessageEntity? {
        val o = JSONObject(line)
        val parts = o.optJSONArray("__parts__") ?: o.optJSONArray("parts")
        return if (isMms(o)) {
            parseMms(o, parts, attachments)
        } else {
            parseSms(o)
        }
    }

    private fun parseSms(o: JSONObject): MessageEntity? {
        val body = o.optString("body").takeIf { it.isNotBlank() } ?: return null
        val address = o.optString("address").takeIf { it.isNotBlank() } ?: return null
        val timestamp = o.opt("date")?.toString()?.toLongOrNull() ?: return null
        val type = o.opt("type")?.toString()?.toIntOrNull() ?: 1
        val read = o.opt("read")?.toString()?.let { it == "1" || it.equals("true", true) } ?: true
        val subId = o.opt("sub_id")?.toString()?.toIntOrNull() ?: -1
        val incoming = type != 2
        return MessageEntity(
            address = address, body = body, timestamp = timestamp,
            incoming = incoming, read = read || !incoming, subId = subId
        )
    }

    private fun parseMms(
        o: JSONObject,
        parts: JSONArray?,
        attachments: Map<String, File>
    ): MessageEntity? {
        // msg_box: 1 = inbox (received), 2 = sent.
        val msgBox = o.opt("msg_box")?.toString()?.toIntOrNull()
            ?: o.opt("m_type")?.toString()?.toIntOrNull() ?: 1
        val incoming = msgBox != 2
        // MMS date is often in SECONDS; SMS is millis. Normalize to millis.
        val rawDate = (o.opt("date") ?: o.opt("date_sent"))?.toString()?.toLongOrNull() ?: return null
        val timestamp = if (rawDate < 100_000_000_000L) rawDate * 1000 else rawDate
        val subId = o.opt("sub_id")?.toString()?.toIntOrNull() ?: -1
        val address = pickAddress(o, incoming) ?: "MMS"

        var textBody = ""
        var attachPath: String? = null
        var attachMime: String? = null

        if (parts != null) {
            for (i in 0 until parts.length()) {
                val p = parts.optJSONObject(i) ?: continue
                val ct = p.optString("ct").lowercase()
                when {
                    ct.startsWith("text/") -> {
                        val t = p.optString("text")
                        if (t.isNotBlank() && t != "null") {
                            if (textBody.isNotEmpty()) textBody += "\n"
                            textBody += t
                        }
                    }
                    ct.startsWith("image/") || ct.startsWith("video/") || ct.startsWith("audio/") -> {
                        // Resolve the saved attachment file via the part's "_data" path.
                        val dataPath = p.optString("_data").takeIf { it.isNotBlank() && it != "null" }
                        val file = dataPath?.let { dp ->
                            attachments[dp] ?: attachments[dp.substringAfterLast('/')]
                        }
                        if (file != null && attachPath == null) {
                            attachPath = file.absolutePath
                            attachMime = ct
                        }
                    }
                }
            }
        }

        // Skip the SMIL/presentation parts; if there's no text and no attachment, mark it.
        val body = when {
            textBody.isNotBlank() -> textBody
            attachPath != null -> ""          // image-only MMS
            else -> "[MMS]"
        }
        return MessageEntity(
            address = address, body = body, timestamp = timestamp,
            incoming = incoming, read = true, subId = subId,
            attachmentPath = attachPath, attachmentMime = attachMime
        )
    }

    /** Best-effort: the other party's number. Handles group MMS by taking the first
     *  address that isn't ourselves (type 137 = "from"/sender in the MMS spec). */
    private fun pickAddress(o: JSONObject, incoming: Boolean): String? {
        // Some exports flatten a single address.
        o.optString("address").takeIf { it.isNotBlank() && it != "null" }?.let { return it }

        val addrs = o.optJSONArray("__recipient_addresses__")
            ?: o.optJSONArray("addresses")
            ?: o.optJSONArray("__addresses__")
            ?: return null

        var firstOther: String? = null
        for (i in 0 until addrs.length()) {
            val a = addrs.optJSONObject(i) ?: continue
            val number = a.optString("address").takeIf { it.isNotBlank() && it != "null" } ?: continue
            val type = a.opt("type")?.toString()?.toIntOrNull()
            // 137 = FROM (sender). For an incoming MMS that's the other party.
            if (incoming && type == 137) return number
            // 151 = TO. For a sent MMS the recipient is the other party.
            if (!incoming && type == 151) return number
            if (firstOther == null && number != "insert-address-token") firstOther = number
        }
        return firstOther
    }
}
