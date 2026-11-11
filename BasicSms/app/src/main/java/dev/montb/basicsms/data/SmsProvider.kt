package dev.montb.basicsms.data

import android.content.ContentValues
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import androidx.paging.PagingSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext

/**
 * Reads SMS straight from the SYSTEM provider (content://sms) instead of a private Room
 * DB. This is the robust default-SMS-app design: messages live in the OS-owned store, so
 * they survive an app uninstall/reinstall (the Room DB did NOT, that's why a reinstall
 * showed an empty inbox even though the texts were safe in the provider all along).
 *
 * Mirrors the shape the UI already expects (Conversation list + paged MessageEntity
 * thread + markRead) so the repository can swap to it with minimal churn.
 */
class SmsProvider(private val context: Context) {

    private val resolver get() = context.contentResolver

    // --- conversations list (one row per address, newest message + unread count) ---

    /**
     * Emits whenever the system SMS store changes: a message received, sent, marked read or
     * deleted, by this app or any other. Registered only while collected, so a screen that
     * collects it in its own scope listens exactly as long as it is on screen.
     *
     * Conflated: a burst of changes (an import writing hundreds of rows) collapses into one
     * pending signal rather than queueing a full re-query per row.
     */
    fun changes(): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { trySend(Unit) }
        }
        resolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, observer)
        awaitClose { resolver.unregisterContentObserver(observer) }
    }.conflate()

    /**
     * Emits the conversation list, re-querying whenever the SMS provider changes.
     *
     * The re-query used to run inside the observer callback, which is on the MAIN thread, so
     * every incoming message read the whole SMS table on the UI thread. It now runs on IO.
     */
    fun conversations(): Flow<List<Conversation>> =
        changes()
            .onStart { emit(Unit) }   // initial load
            .map { queryConversations() }
            .flowOn(Dispatchers.IO)

    private fun queryConversations(): List<Conversation> {
        // Walk all messages newest-first; keep the first (latest) per address and tally
        // unread incoming. Cheaper than per-address sub-queries and works on every ROM.
        val latest = LinkedHashMap<String, Conversation>()
        val unread = HashMap<String, Int>()
        resolver.query(
            Telephony.Sms.CONTENT_URI,
            arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE,
                Telephony.Sms.READ, Telephony.Sms.TYPE),
            null, null, "${Telephony.Sms.DATE} DESC"
        )?.use { c ->
            val addrIdx = c.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
            val bodyIdx = c.getColumnIndexOrThrow(Telephony.Sms.BODY)
            val dateIdx = c.getColumnIndexOrThrow(Telephony.Sms.DATE)
            val readIdx = c.getColumnIndexOrThrow(Telephony.Sms.READ)
            val typeIdx = c.getColumnIndexOrThrow(Telephony.Sms.TYPE)
            while (c.moveToNext()) {
                val address = c.getString(addrIdx)?.takeIf { it.isNotBlank() } ?: continue
                val incoming = c.getInt(typeIdx) == Telephony.Sms.MESSAGE_TYPE_INBOX
                if (incoming && c.getInt(readIdx) == 0) {
                    unread[address] = (unread[address] ?: 0) + 1
                }
                if (!latest.containsKey(address)) {
                    latest[address] = Conversation(
                        address = address,
                        lastBody = c.getString(bodyIdx) ?: "",
                        lastTimestamp = c.getLong(dateIdx),
                        unreadCount = 0 // filled in below
                    )
                }
            }
        }
        return latest.values.map { it.copy(unreadCount = unread[it.address] ?: 0) }
            .sortedByDescending { it.lastTimestamp }
    }

    // --- a single conversation thread, paged ---

    // internal, not public: its key type is the module-internal Cursor.
    internal fun threadPagingSource(address: String): PagingSource<Cursor, MessageEntity> =
        ThreadPagingSource { query -> withContext(Dispatchers.IO) { fetchThread(address, query) } }

    /** Run one [ThreadQuery] against the system provider; rows come back newest-first. */
    private fun fetchThread(address: String, query: ThreadQuery): List<MessageEntity> {
        val out = ArrayList<MessageEntity>(query.limit)
        resolver.query(
            Telephony.Sms.CONTENT_URI,
            arrayOf(Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY,
                Telephony.Sms.DATE, Telephony.Sms.TYPE, Telephony.Sms.READ,
                Telephony.Sms.SUBSCRIPTION_ID),
            query.selection(), query.args(address), query.sortOrder()
        )?.use { c ->
            val idIdx = c.getColumnIndexOrThrow(Telephony.Sms._ID)
            val bodyIdx = c.getColumnIndexOrThrow(Telephony.Sms.BODY)
            val dateIdx = c.getColumnIndexOrThrow(Telephony.Sms.DATE)
            val typeIdx = c.getColumnIndexOrThrow(Telephony.Sms.TYPE)
            val readIdx = c.getColumnIndexOrThrow(Telephony.Sms.READ)
            val subIdx = c.getColumnIndexOrThrow(Telephony.Sms.SUBSCRIPTION_ID)
            while (c.moveToNext()) {
                out += MessageEntity(
                    id = c.getLong(idIdx),
                    address = address,
                    body = c.getString(bodyIdx) ?: "",
                    timestamp = c.getLong(dateIdx),
                    incoming = c.getInt(typeIdx) == Telephony.Sms.MESSAGE_TYPE_INBOX,
                    read = c.getInt(readIdx) == 1,
                    subId = c.getInt(subIdx)
                )
            }
        }
        // NEWER is read oldest-first (so LIMIT keeps the rows next to the cursor); hand it back
        // newest-first like every other slice.
        if (query.readsOldestFirst) out.reverse()
        return out
    }

    // --- mark a conversation's incoming messages read (in the system provider) ---

    suspend fun markRead(address: String) = withContext(Dispatchers.IO) {
        runCatching {
            val values = ContentValues().apply { put(Telephony.Sms.READ, 1) }
            resolver.update(
                Telephony.Sms.CONTENT_URI, values,
                "${Telephony.Sms.ADDRESS} = ? AND ${Telephony.Sms.READ} = 0",
                arrayOf(address)
            )
        }
        Unit
    }
}
