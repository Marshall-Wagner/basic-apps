package dev.montb.basicsms.receiver

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Telephony
import android.util.Log

/**
 * The radio's answer for a sent message: RESULT_OK means it left the phone, anything else means
 * it didn't. Updates the stored copy from "Sending" (OUTBOX) to SENT or FAILED, so a text that
 * never went (no signal, airplane mode, no credit) shows as failed and can be retried instead
 * of looking like any other sent message.
 */
class SmsSentReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_SENT) return
        val uri = intent.data ?: return
        // Read before goAsync(): after it the receiver no longer holds the result.
        val code = resultCode
        val pending = goAsync()
        Thread {
            try {
                if (code == Activity.RESULT_OK) markSent(context, uri) else markFailed(context, uri, code)
            } finally {
                pending.finish()
            }
        }.start()
    }

    companion object {
        const val ACTION_SENT = "dev.montb.basicsms.action.SMS_SENT"

        /** The intent the radio fires for [messageUri], or null when there is no stored copy to update. */
        fun pendingIntent(context: Context, messageUri: Uri?): PendingIntent? {
            messageUri ?: return null
            // The message uri as data makes each message's intent distinct.
            val intent = Intent(ACTION_SENT, messageUri, context, SmsSentReceiver::class.java)
            return PendingIntent.getBroadcast(
                context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun markSent(context: Context, uri: Uri) {
            val values = ContentValues().apply { put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_SENT) }
            // A long text reports once per part: a later part succeeding must not hide an earlier
            // part's failure.
            update(context, uri, values, "${Telephony.Sms.TYPE} != ${Telephony.Sms.MESSAGE_TYPE_FAILED}")
        }

        fun markFailed(context: Context, uri: Uri, code: Int) {
            val values = ContentValues().apply {
                put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_FAILED)
                put(Telephony.Sms.ERROR_CODE, code)
            }
            update(context, uri, values, null)
        }

        private fun update(context: Context, uri: Uri, values: ContentValues, where: String?) {
            runCatching { context.contentResolver.update(uri, values, where, null) }
                .onFailure { Log.e("BasicSms", "Couldn't record send result for $uri", it) }
        }
    }
}
