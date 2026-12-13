package dev.montb.basiccontacts.data

/** One row in the contact list (a single aggregated contact). */
data class ContactSummary(
    val contactId: Long,
    val lookupKey: String,
    val displayName: String,
    val primaryNumber: String?,    // shown as the list subtitle; null = no phone
    val photoUri: String?
)

/** A typed value (phone or email), with a human label like "Mobile" / "Home". [dataId] is the
 *  contacts-provider row it was loaded from (null for one added in the editor), so a save can
 *  update that very row instead of deleting and re-creating it. */
data class LabeledValue(
    val value: String,
    val label: String,
    val dataId: Long? = null
)

/** Full detail for one contact: all numbers + emails. Built from several data rows. */
data class ContactDetail(
    val contactId: Long,
    val lookupKey: String,
    val displayName: String,
    val photoUri: String?,
    val phones: List<LabeledValue>,
    val emails: List<LabeledValue>,
    val note: String?,
    /** The note's provider row, if it has one. */
    val noteDataId: Long? = null
)

/** The editable shape used by the add/edit screen. [rawContactId] is null for a new
 *  contact (insert), set when editing an existing one (update).
 *  [photoUri] is the existing contact photo (display only). [newPhoto] holds freshly
 *  picked JPEG/PNG bytes to write on save; [photoCleared] true = remove the photo.
 *  [original] is the contact as loaded, which a save compares against: only what changed is
 *  written, in place, so a number keeps its type and a merged contact isn't duplicated. */
data class EditableContact(
    val rawContactId: Long? = null,
    val original: ContactDetail? = null,
    val displayName: String = "",
    val phones: List<LabeledValue> = listOf(LabeledValue("", PHONE_MOBILE)),
    val emails: List<LabeledValue> = emptyList(),
    val note: String = "",
    val photoUri: String? = null,
    val newPhoto: ByteArray? = null,
    val photoCleared: Boolean = false
) {
    companion object {
        const val PHONE_MOBILE = "Mobile"
        const val PHONE_HOME = "Home"
        const val PHONE_WORK = "Work"
        const val EMAIL_HOME = "Home"
        const val EMAIL_WORK = "Work"
    }
}

/** What another app's "add contact" hand-off filled in (ACTION_INSERT / INSERT_OR_EDIT extras). */
data class InsertRequest(val name: String? = null, val phone: String? = null, val email: String? = null)
