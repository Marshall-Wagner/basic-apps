package dev.montb.basicsms.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** One SMS message stored locally for fast, paged UI. */
@Entity(
    tableName = "messages",
    indices = [Index("address"), Index("timestamp")]
)
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val address: String,      // sender/recipient phone number
    val body: String,
    val timestamp: Long,      // epoch millis
    val incoming: Boolean,    // true = received, false = sent by us
    val read: Boolean = false,
    val subId: Int = -1,      // which SIM/subscription (-1 = unknown/default)
    val attachmentPath: String? = null, // local file path to an MMS image, if any
    val attachmentMime: String? = null, // mime type of the attachment, if any
    val status: Int = SendStatus.NONE   // for an outgoing message: still sending, or failed
)

/** Where an outgoing message stands, from the system store's TYPE column. */
object SendStatus {
    const val NONE = 0
    /** In the outbox or queued: the radio hasn't confirmed it yet. */
    const val SENDING = 1
    /** The radio rejected it (no signal, no credit, a bad number): it was never delivered. */
    const val FAILED = 2

    fun fromType(type: Int): Int = when (type) {
        4, 6 -> SENDING   // Telephony.Sms.MESSAGE_TYPE_OUTBOX, MESSAGE_TYPE_QUEUED
        5 -> FAILED       // Telephony.Sms.MESSAGE_TYPE_FAILED
        else -> NONE
    }
}

/** Lightweight projection for the conversation list (one row per contact). */
data class Conversation(
    val address: String,
    val lastBody: String,
    val lastTimestamp: Long,
    val unreadCount: Int
)
