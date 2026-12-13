package dev.montb.basiccontacts.data

import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Note
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.Photo
import android.provider.ContactsContract.CommonDataKinds.StructuredName

/**
 * Reads and writes the system contacts provider (ContactsContract). These are the same
 * contacts BasicSms / BasicPhone resolve, so anything we add/edit here syncs everywhere.
 *
 * Writes use ContentProviderOperation batches (applyBatch), the standard, atomic way
 * to create/update a contact, which spans a RawContact row plus several Data rows.
 *
 * All methods touch the ContentResolver; call them off the main thread.
 */
class ContactsRepository(private val context: Context) {

    private val resolver get() = context.contentResolver

    // --- read: list + search ---

    /** All contacts that have a name, ordered by display name. [query] (optional) filters
     *  by name or number using the platform's dialer-style filter URI. */
    fun loadContacts(query: String = ""): List<ContactSummary> {
        val q = query.trim()
        val uri = if (q.isEmpty()) {
            ContactsContract.Contacts.CONTENT_URI
        } else {
            Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_FILTER_URI, Uri.encode(q))
        }
        val projection = arrayOf(
            ContactsContract.Contacts._ID,
            ContactsContract.Contacts.LOOKUP_KEY,
            ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
            ContactsContract.Contacts.PHOTO_THUMBNAIL_URI
        )
        // First numbers for ALL contacts in ONE query, then join in memory. This avoids
        // an N+1 query (one number lookup per row), which was the main list-load cost.
        val numbers = numbersByContact()

        val out = ArrayList<ContactSummary>()
        resolver.query(
            uri, projection,
            "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} IS NOT NULL",
            null,
            "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} COLLATE NOCASE ASC"
        )?.use { c ->
            val idIdx = c.getColumnIndexOrThrow(ContactsContract.Contacts._ID)
            val lookupIdx = c.getColumnIndexOrThrow(ContactsContract.Contacts.LOOKUP_KEY)
            val nameIdx = c.getColumnIndexOrThrow(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
            val photoIdx = c.getColumnIndexOrThrow(ContactsContract.Contacts.PHOTO_THUMBNAIL_URI)
            while (c.moveToNext()) {
                val id = c.getLong(idIdx)
                val name = c.getString(nameIdx)?.takeIf { it.isNotBlank() } ?: continue
                out.add(
                    ContactSummary(
                        contactId = id,
                        lookupKey = c.getString(lookupIdx) ?: "",
                        displayName = name,
                        primaryNumber = numbers[id],
                        photoUri = c.getString(photoIdx)
                    )
                )
            }
        }
        return out
    }

    /** Map of contactId -> first phone number, fetched in a single query (vs. one lookup
     *  per row). Pulling all numbers once is far cheaper than N per-contact queries. */
    private fun numbersByContact(): Map<Long, String> {
        val map = HashMap<Long, String>()
        resolver.query(
            Phone.CONTENT_URI,
            arrayOf(Phone.CONTACT_ID, Phone.NUMBER),
            null, null, null
        )?.use { c ->
            val idIdx = c.getColumnIndexOrThrow(Phone.CONTACT_ID)
            val numIdx = c.getColumnIndexOrThrow(Phone.NUMBER)
            while (c.moveToNext()) {
                val id = c.getLong(idIdx)
                // Keep the first number seen per contact.
                if (!map.containsKey(id)) {
                    c.getString(numIdx)?.takeIf { it.isNotBlank() }?.let { map[id] = it }
                }
            }
        }
        return map
    }

    // --- read: one contact's full detail ---

    fun loadDetail(contactId: Long): ContactDetail? {
        var name = ""
        var lookupKey = ""
        var photo: String? = null
        resolver.query(
            ContactsContract.Contacts.CONTENT_URI,
            arrayOf(
                ContactsContract.Contacts.LOOKUP_KEY,
                ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                ContactsContract.Contacts.PHOTO_URI
            ),
            "${ContactsContract.Contacts._ID} = ?",
            arrayOf(contactId.toString()),
            null
        )?.use { c ->
            if (!c.moveToFirst()) return null
            lookupKey = c.getString(0) ?: ""
            name = c.getString(1) ?: ""
            photo = c.getString(2)
        }

        val phones = ArrayList<LabeledValue>()
        resolver.query(
            Phone.CONTENT_URI,
            arrayOf(Phone.NUMBER, Phone.TYPE, Phone.LABEL, Phone._ID),
            "${Phone.CONTACT_ID} = ?", arrayOf(contactId.toString()), null
        )?.use { c ->
            while (c.moveToNext()) {
                val number = c.getString(0)?.takeIf { it.isNotBlank() } ?: continue
                val label = Phone.getTypeLabel(
                    context.resources, c.getInt(1), c.getString(2)
                ).toString()
                phones.add(LabeledValue(number, label, c.getLong(3)))
            }
        }

        val emails = ArrayList<LabeledValue>()
        resolver.query(
            Email.CONTENT_URI,
            arrayOf(Email.ADDRESS, Email.TYPE, Email.LABEL, Email._ID),
            "${Email.CONTACT_ID} = ?", arrayOf(contactId.toString()), null
        )?.use { c ->
            while (c.moveToNext()) {
                val addr = c.getString(0)?.takeIf { it.isNotBlank() } ?: continue
                val label = Email.getTypeLabel(
                    context.resources, c.getInt(1), c.getString(2)
                ).toString()
                emails.add(LabeledValue(addr, label, c.getLong(3)))
            }
        }

        val (noteId, note) = queryNote(contactId)

        return ContactDetail(contactId, lookupKey, name, photo, phones, emails, note, noteId)
    }

    private fun queryNote(contactId: Long): Pair<Long?, String?> {
        resolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(Note.NOTE, Note._ID),
            "${ContactsContract.Data.CONTACT_ID} = ? AND ${ContactsContract.Data.MIMETYPE} = ?",
            arrayOf(contactId.toString(), Note.CONTENT_ITEM_TYPE),
            null
        )?.use { c ->
            if (c.moveToFirst()) return c.getLong(1) to c.getString(0)?.takeIf { it.isNotBlank() }
        }
        return null to null
    }

    /**
     * Every contact with its phones, emails and note, in one pass over the data table, for export.
     * Export used to call loadDetail per contact, four queries each: about 8,000 round trips for a
     * 2,000-contact phone book.
     */
    fun loadAllDetails(): List<ContactDetail> {
        class Acc(val id: Long, val lookup: String, val name: String, val photo: String?) {
            val phones = ArrayList<LabeledValue>()
            val emails = ArrayList<LabeledValue>()
            var note: String? = null
            var noteId: Long? = null
        }
        val byId = LinkedHashMap<Long, Acc>()
        resolver.query(
            ContactsContract.Contacts.CONTENT_URI,
            arrayOf(
                ContactsContract.Contacts._ID,
                ContactsContract.Contacts.LOOKUP_KEY,
                ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                ContactsContract.Contacts.PHOTO_URI
            ),
            null, null, "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} COLLATE LOCALIZED ASC"
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                byId[id] = Acc(id, c.getString(1) ?: "", c.getString(2) ?: "", c.getString(3))
            }
        }
        val mimes = arrayOf(Phone.CONTENT_ITEM_TYPE, Email.CONTENT_ITEM_TYPE, Note.CONTENT_ITEM_TYPE)
        resolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(
                ContactsContract.Data.CONTACT_ID, ContactsContract.Data.MIMETYPE,
                ContactsContract.Data.DATA1, ContactsContract.Data.DATA2, ContactsContract.Data.DATA3,
                ContactsContract.Data._ID
            ),
            "${ContactsContract.Data.MIMETYPE} IN (?, ?, ?)", mimes, null
        )?.use { c ->
            while (c.moveToNext()) {
                val acc = byId[c.getLong(0)] ?: continue
                val value = c.getString(2)?.takeIf { it.isNotBlank() } ?: continue
                val type = if (c.isNull(3)) 0 else c.getInt(3)
                val custom = c.getString(4)
                when (c.getString(1)) {
                    Phone.CONTENT_ITEM_TYPE -> acc.phones += LabeledValue(
                        value, Phone.getTypeLabel(context.resources, type, custom).toString(), c.getLong(5)
                    )
                    Email.CONTENT_ITEM_TYPE -> acc.emails += LabeledValue(
                        value, Email.getTypeLabel(context.resources, type, custom).toString(), c.getLong(5)
                    )
                    Note.CONTENT_ITEM_TYPE -> if (acc.note == null) { acc.note = value; acc.noteId = c.getLong(5) }
                }
            }
        }
        return byId.values.map {
            ContactDetail(it.id, it.lookup, it.name, it.photo, it.phones, it.emails, it.note, it.noteId)
        }
    }

    /** The contact a "view contact" link points at (a contact or lookup URI), or null. */
    fun summaryFor(uri: Uri): ContactSummary? = runCatching {
        resolver.query(
            uri,
            arrayOf(
                ContactsContract.Contacts._ID,
                ContactsContract.Contacts.LOOKUP_KEY,
                ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                ContactsContract.Contacts.PHOTO_URI
            ),
            null, null, null
        )?.use { c ->
            if (!c.moveToFirst()) null
            else ContactSummary(c.getLong(0), c.getString(1) ?: "", c.getString(2) ?: "", null, c.getString(3))
        }
    }.getOrNull()

    /** The raw-contact id for editing. A contact may aggregate several raw contacts
     *  (multiple accounts); we edit the first, which is the common single-account case. */
    fun firstRawContactId(contactId: Long): Long? {
        resolver.query(
            ContactsContract.RawContacts.CONTENT_URI,
            arrayOf(ContactsContract.RawContacts._ID),
            "${ContactsContract.RawContacts.CONTACT_ID} = ?",
            arrayOf(contactId.toString()),
            null
        )?.use { c -> if (c.moveToFirst()) return c.getLong(0) }
        return null
    }

    /** Full-size photo bytes for a contact (for vCard export), or null if none. */
    fun readPhotoBytes(contactId: Long): ByteArray? {
        val contactUri = ContentUris.withAppendedId(
            ContactsContract.Contacts.CONTENT_URI, contactId
        )
        val photoUri = Uri.withAppendedPath(
            contactUri, ContactsContract.Contacts.Photo.DISPLAY_PHOTO
        )
        return runCatching {
            resolver.openInputStream(photoUri)?.use { it.readBytes() }
        }.getOrNull()
    }

    // --- write: insert ---

    /** Create a new contact. Returns true on success. Uses a local (account-less) raw
     *  contact so it always works even with no synced account. */
    fun insert(contact: EditableContact): Boolean {
        val ops = ArrayList<ContentProviderOperation>()
        // index 0 = the RawContact this batch creates; data rows back-reference it.
        ops.add(
            ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                .build()
        )
        ops.add(
            ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE)
                .withValue(StructuredName.DISPLAY_NAME, contact.displayName.trim())
                .build()
        )
        contact.phones.filter { it.value.isNotBlank() }.forEach { p ->
            ops.add(phoneRow(p).withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0).build())
        }
        contact.emails.filter { it.value.isNotBlank() }.forEach { e ->
            ops.add(emailRow(e).withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0).build())
        }
        if (contact.note.isNotBlank()) {
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(ContactsContract.Data.MIMETYPE, Note.CONTENT_ITEM_TYPE)
                    .withValue(Note.NOTE, contact.note.trim())
                    .build()
            )
        }
        contact.newPhoto?.let { bytes ->
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(ContactsContract.Data.MIMETYPE, Photo.CONTENT_ITEM_TYPE)
                    .withValue(Photo.PHOTO, bytes)
                    .build()
            )
        }
        return runCatching {
            resolver.applyBatch(ContactsContract.AUTHORITY, ops)
        }.isSuccess
    }

    /**
     * A new phone row of the right TYPE. "Mobile", "Home" and "Work" were all written as
     * TYPE_CUSTOM with the label as text, so dialers and SMS apps looking for the mobile number
     * didn't find it, and the label stayed frozen in whatever language it was saved in.
     */
    private fun phoneRow(p: LabeledValue): ContentProviderOperation.Builder {
        val type = when (p.label) {
            EditableContact.PHONE_MOBILE -> Phone.TYPE_MOBILE
            EditableContact.PHONE_HOME -> Phone.TYPE_HOME
            EditableContact.PHONE_WORK -> Phone.TYPE_WORK
            else -> Phone.TYPE_CUSTOM
        }
        return ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
            .withValue(ContactsContract.Data.MIMETYPE, Phone.CONTENT_ITEM_TYPE)
            .withValue(Phone.NUMBER, p.value.trim())
            .withValue(Phone.TYPE, type)
            .apply { if (type == Phone.TYPE_CUSTOM) withValue(Phone.LABEL, p.label) }
    }

    private fun emailRow(e: LabeledValue): ContentProviderOperation.Builder {
        val type = when (e.label) {
            EditableContact.EMAIL_HOME -> Email.TYPE_HOME
            EditableContact.EMAIL_WORK -> Email.TYPE_WORK
            "Mobile" -> Email.TYPE_MOBILE
            else -> Email.TYPE_CUSTOM
        }
        return ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
            .withValue(ContactsContract.Data.MIMETYPE, Email.CONTENT_ITEM_TYPE)
            .withValue(Email.ADDRESS, e.value.trim())
            .withValue(Email.TYPE, type)
            .apply { if (type == Email.TYPE_CUSTOM) withValue(Email.LABEL, e.label) }
    }

    // --- write: update ---

    /**
     * Save an edited contact by changing only what changed, in place.
     *
     * It used to delete every name, phone, email and note row on one raw contact and re-insert
     * the edited copy. But the editor shows the rows of ALL the raw contacts merged into this
     * contact (a local one plus an account's, say), so the other accounts' numbers were copied
     * onto the first on every save, and could never be edited or removed. Every save also turned
     * each number's type into custom text and dropped the name's parts (phonetic, prefix...).
     *
     * Now: a removed (or blanked) row is deleted where it lives; a changed value is updated in its
     * own row, keeping its type; a new value is added to [EditableContact.rawContactId].
     */
    fun update(contact: EditableContact): Boolean {
        val rawId = contact.rawContactId ?: return false
        val orig = contact.original ?: return false
        val ops = ArrayList<ContentProviderOperation>()
        fun row(id: Long) = ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, id)

        // Name: only when it changed. The provider splits the new display name into its parts.
        val name = contact.displayName.trim()
        if (name != orig.displayName.trim()) {
            if (hasNameRow(orig.contactId)) {
                ops.add(
                    ContentProviderOperation.newUpdate(ContactsContract.Data.CONTENT_URI)
                        .withSelection(
                            "${ContactsContract.Data.CONTACT_ID} = ? AND ${ContactsContract.Data.MIMETYPE} = ?",
                            arrayOf(orig.contactId.toString(), StructuredName.CONTENT_ITEM_TYPE)
                        )
                        .withValue(StructuredName.DISPLAY_NAME, name)
                        .build()
                )
            } else {
                ops.add(
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                        .withValue(ContactsContract.Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE)
                        .withValue(StructuredName.DISPLAY_NAME, name)
                        .build()
                )
            }
        }

        fun reconcile(
            before: List<LabeledValue>, after: List<LabeledValue>, column: String,
            newRow: (LabeledValue) -> ContentProviderOperation.Builder
        ) {
            val kept = after.filter { it.value.isNotBlank() }.mapNotNull { it.dataId }.toSet()
            before.forEach { b -> b.dataId?.let { if (it !in kept) ops.add(ContentProviderOperation.newDelete(row(it)).build()) } }
            after.forEach { a ->
                val v = a.value.trim()
                if (v.isEmpty()) return@forEach
                val id = a.dataId
                if (id == null) {
                    ops.add(newRow(a).withValue(ContactsContract.Data.RAW_CONTACT_ID, rawId).build())
                } else if (before.firstOrNull { it.dataId == id }?.value?.trim() != v) {
                    ops.add(ContentProviderOperation.newUpdate(row(id)).withValue(column, v).build())
                }
            }
        }
        reconcile(orig.phones, contact.phones, Phone.NUMBER, ::phoneRow)
        reconcile(orig.emails, contact.emails, Email.ADDRESS, ::emailRow)

        val note = contact.note.trim()
        if (note != orig.note?.trim().orEmpty()) {
            val noteId = orig.noteDataId
            when {
                noteId != null && note.isEmpty() -> ops.add(ContentProviderOperation.newDelete(row(noteId)).build())
                noteId != null -> ops.add(ContentProviderOperation.newUpdate(row(noteId)).withValue(Note.NOTE, note).build())
                else -> ops.add(
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                        .withValue(ContactsContract.Data.MIMETYPE, Note.CONTENT_ITEM_TYPE)
                        .withValue(Note.NOTE, note)
                        .build()
                )
            }
        }

        // Photo: only touch it when the user changed it. A new photo (or a clear) deletes the
        // existing Photo rows; a new photo then re-inserts.
        if (contact.newPhoto != null || contact.photoCleared) {
            ops.add(
                ContentProviderOperation.newDelete(ContactsContract.Data.CONTENT_URI)
                    .withSelection(
                        "${ContactsContract.Data.RAW_CONTACT_ID} = ? AND ${ContactsContract.Data.MIMETYPE} = ?",
                        arrayOf(rawId.toString(), Photo.CONTENT_ITEM_TYPE)
                    )
                    .build()
            )
        }
        contact.newPhoto?.let { bytes ->
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                    .withValue(ContactsContract.Data.MIMETYPE, Photo.CONTENT_ITEM_TYPE)
                    .withValue(Photo.PHOTO, bytes)
                    .build()
            )
        }
        if (ops.isEmpty()) return true
        return runCatching {
            resolver.applyBatch(ContactsContract.AUTHORITY, ops)
        }.isSuccess
    }

    private fun hasNameRow(contactId: Long): Boolean =
        resolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.Data._ID),
            "${ContactsContract.Data.CONTACT_ID} = ? AND ${ContactsContract.Data.MIMETYPE} = ?",
            arrayOf(contactId.toString(), StructuredName.CONTENT_ITEM_TYPE),
            null
        )?.use { it.count > 0 } ?: false

    // --- write: delete ---

    /** Delete the whole aggregated contact via its lookup URI (removes all raw contacts). */
    fun delete(contactId: Long, lookupKey: String): Boolean {
        val uri = ContactsContract.Contacts.getLookupUri(contactId, lookupKey)
            ?: ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, contactId)
        return runCatching { resolver.delete(uri, null, null) > 0 }.getOrDefault(false)
    }
}
