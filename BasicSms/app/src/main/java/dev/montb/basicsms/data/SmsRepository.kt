package dev.montb.basicsms.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import android.util.Log
import android.telephony.SmsManager
import dev.montb.basicsms.receiver.SmsSentReceiver
import dev.montb.basicsms.util.Notifier
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/**
 * Single source of truth for sending/receiving/storing SMS, SIM-aware: each message records the
 * subscription id it arrived on / was sent from, and sending uses the chosen SIM.
 *
 * Everything lives in the SYSTEM SMS store, which is what the screens read and what survives an
 * uninstall. (Messages used to be copied into the app's own Room database as well, which nothing
 * read, and a Room failure there could stop the real write from happening at all.)
 */
class SmsRepository(private val context: Context) {

    private val provider = SmsProvider(context)

    fun conversations(): Flow<List<Conversation>> = provider.conversations()

    /** A signal each time the SMS store changes, for screens that need to reload. */
    fun smsChanges(): Flow<Unit> = provider.changes()

    /** Import SMS from an "SMS Import / Export" backup .zip into the system SMS store. */
    suspend fun importBackup(zipUri: Uri): SmsImporter.Result =
        SmsImporter.importFromZip(context, zipUri)

    fun messagesFor(address: String): Flow<PagingData<MessageEntity>> =
        Pager(PagingConfig(pageSize = 50, enablePlaceholders = false)) {
            provider.threadPagingSource(address)
        }.flow

    suspend fun markRead(address: String) {
        provider.markRead(address)
        // Reading the thread in-app should also clear its notification from the shade.
        Notifier.cancel(context, address)
    }

    /**
     * Persist a received message (called from the SMS_DELIVER receiver). Dated by the phone's
     * clock when it arrived, with the network's timestamp kept as DATE_SENT, as Android's own
     * messaging app does. Dating it by the network's clock put a message delayed by an hour (the
     * phone was off) an hour back in the thread, above messages sent since, out of sight.
     */
    suspend fun storeIncoming(address: String, body: String, sentAt: Long, subId: Int) {
        withContext(Dispatchers.IO) {
            write(address, body, System.currentTimeMillis(), Telephony.Sms.MESSAGE_TYPE_INBOX, subId, sentAt)
        }
    }

    /**
     * Send from the chosen SIM (subId < 0 = default SIM). Returns false when nothing could be sent:
     * no valid number, or the radio refused outright.
     *
     * The message is stored first as OUTBOX ("Sending"), and [SmsSentReceiver] turns it into SENT or
     * FAILED when the radio reports back. It used to be recorded as SENT before anything was
     * known, so a text that never left (no signal, no credit) looked delivered.
     */
    suspend fun sendMessage(address: String, body: String, subId: Int): Boolean =
        withContext(Dispatchers.IO) {
            val numbers = Recipients.parse(address)
            if (numbers.isEmpty() || body.isEmpty()) return@withContext false
            var anySent = false
            for (number in numbers) {
                val uri = write(number, body, System.currentTimeMillis(), Telephony.Sms.MESSAGE_TYPE_OUTBOX, subId)
                try {
                    val sms = smsManager(subId)
                    val parts = sms.divideMessage(body)
                    val sent = SmsSentReceiver.pendingIntent(context, uri)
                    if (parts.size > 1) {
                        // The same intent for every part: any part failing marks the message failed.
                        val sentIntents = sent?.let { s -> ArrayList(List(parts.size) { s }) }
                        sms.sendMultipartTextMessage(number, null, parts, sentIntents, null)
                    } else {
                        sms.sendTextMessage(number, null, body, sent, null)
                    }
                    anySent = true
                } catch (e: Exception) {
                    // A refused send (bad address, permission revoked, no SmsManager) must not
                    // crash the app; mark the stored copy failed so it shows and can be retried.
                    Log.e("BasicSms", "Send failed", e)
                    uri?.let { SmsSentReceiver.markFailed(context, it, -1) }
                }
            }
            anySent
        }

    /** Send a failed message again, replacing the failed copy with the new attempt. */
    suspend fun retry(message: MessageEntity): Boolean {
        withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.delete(
                    Uri.withAppendedPath(Telephony.Sms.CONTENT_URI, message.id.toString()), null, null
                )
            }
        }
        return sendMessage(message.address, message.body, message.subId)
    }

    private fun smsManager(subId: Int): SmsManager =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val base = context.getSystemService(SmsManager::class.java)
            if (subId >= 0) base.createForSubscriptionId(subId) else base
        } else {
            @Suppress("DEPRECATION")
            if (subId >= 0) SmsManager.getSmsManagerForSubscriptionId(subId)
            else SmsManager.getDefault()
        }

    /** Write one message to the system store; its uri, or null if the store refused it. */
    private fun write(
        address: String, body: String, date: Long, type: Int, subId: Int, dateSent: Long? = null
    ): Uri? {
        val incoming = type == Telephony.Sms.MESSAGE_TYPE_INBOX
        val values = ContentValues().apply {
            put(Telephony.Sms.ADDRESS, address)
            put(Telephony.Sms.BODY, body)
            put(Telephony.Sms.DATE, date)
            if (dateSent != null) put(Telephony.Sms.DATE_SENT, dateSent)
            put(Telephony.Sms.READ, if (incoming) 0 else 1)
            put(Telephony.Sms.SEEN, if (incoming) 0 else 1)
            put(Telephony.Sms.TYPE, type)
            if (subId >= 0) put(Telephony.Sms.SUBSCRIPTION_ID, subId)
        }
        // A failure here used to be silently swallowed, which hid that received messages weren't
        // being persisted system-wide (on this CN ROM, when the default-SMS setting has drifted).
        return runCatching { context.contentResolver.insert(Telephony.Sms.CONTENT_URI, values) }
            .onSuccess { if (it == null) Log.e("BasicSms", "System SMS store refused the insert: $address") }
            .onFailure { Log.e("BasicSms", "Failed to write SMS to the system store", it) }
            .getOrNull()
    }
}
