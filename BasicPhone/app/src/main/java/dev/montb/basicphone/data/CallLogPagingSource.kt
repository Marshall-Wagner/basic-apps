package dev.montb.basicphone.data

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.CallLog
import androidx.paging.PagingSource
import androidx.paging.PagingState
import dev.montb.basicphone.util.ContactNames
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Pages the system call-log provider with LIMIT/OFFSET so we never load the whole
 * history at once, the core fix for the stock dialer's scroll stutter. Also reads
 * PHONE_ACCOUNT_ID so each row can show which SIM/carrier it used.
 */
class CallLogPagingSource(private val context: Context) : PagingSource<Int, CallLogEntry>() {

    // Refresh the list live when the system call log changes (a call ends, a row is added or
    // deleted). Without this, new calls only appear after the app is reopened. We invalidate()
    // on change; Paging then swaps in a fresh PagingSource that registers its own observer.
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = invalidate()
    }

    init {
        // Registering an observer on the call-log provider opens it, which needs READ_CALL_LOG.
        // On a fresh install that isn't the default dialer yet, that permission is denied and this
        // would throw SecurityException and crash on launch (One UI surfaces it on the main thread),
        // so guard it. Once the permission is granted the list refreshes, and the fresh source then
        // registers its observer successfully. The load() query is already SecurityException-safe.
        runCatching {
            context.contentResolver.registerContentObserver(CallLog.Calls.CONTENT_URI, true, observer)
            registerInvalidatedCallback { context.contentResolver.unregisterContentObserver(observer) }
        }
    }

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, CallLogEntry> {
        val offset = params.key ?: 0
        val limit = params.loadSize
        return try {
            val rows = withContext(Dispatchers.IO) { query(offset, limit) }
            LoadResult.Page(
                data = rows,
                prevKey = if (offset == 0) null else (offset - limit).coerceAtLeast(0),
                nextKey = if (rows.size < limit) null else offset + limit
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Not just SecurityException: a Samsung or CN-ROM call-log provider can throw others,
            // and anything uncaught here is rethrown by Paging and crashes the app on launch.
            LoadResult.Error(e)
        }
    }

    override fun getRefreshKey(state: PagingState<Int, CallLogEntry>): Int? = 0

    private fun query(offset: Int, limit: Int): List<CallLogEntry> {
        val projection = arrayOf(
            CallLog.Calls._ID,
            CallLog.Calls.NUMBER,
            CallLog.Calls.CACHED_NAME,
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION,
            CallLog.Calls.PHONE_ACCOUNT_ID,
            CallLog.Calls.NUMBER_PRESENTATION
        )
        // The page goes in the provider's own limit/offset query parameters, not appended to the
        // sort order. "DESC LIMIT n OFFSET m" in sortOrder is rejected on Android 11+ by the
        // provider's strict SQL grammar for callers without voicemail access (BasicPhone when it
        // isn't the default dialer): IllegalArgumentException, and a crash on launch.
        val uri = CallLog.Calls.CONTENT_URI.buildUpon()
            .appendQueryParameter(CallLog.Calls.LIMIT_PARAM_KEY, limit.toString())
            .appendQueryParameter(CallLog.Calls.OFFSET_PARAM_KEY, offset.toString())
            .build()
        val sortOrder = "${CallLog.Calls.DATE} DESC"

        val result = ArrayList<CallLogEntry>(limit)
        context.contentResolver.query(uri, projection, null, null, sortOrder)?.use { c ->
            // A provider that ignores the parameters returns the whole log: take this page from it
            // rather than show every page as the whole log again.
            if (c.count > limit && offset > 0 && !c.moveToPosition(offset - 1)) return result
            val idIdx = c.getColumnIndexOrThrow(CallLog.Calls._ID)
            val numIdx = c.getColumnIndexOrThrow(CallLog.Calls.NUMBER)
            val nameIdx = c.getColumnIndexOrThrow(CallLog.Calls.CACHED_NAME)
            val typeIdx = c.getColumnIndexOrThrow(CallLog.Calls.TYPE)
            val dateIdx = c.getColumnIndexOrThrow(CallLog.Calls.DATE)
            val durIdx = c.getColumnIndexOrThrow(CallLog.Calls.DURATION)
            val acctIdx = c.getColumnIndexOrThrow(CallLog.Calls.PHONE_ACCOUNT_ID)
            val presIdx = c.getColumnIndexOrThrow(CallLog.Calls.NUMBER_PRESENTATION)
            while (result.size < limit && c.moveToNext()) {
                val number = c.getString(numIdx) ?: ""
                // Prefer the log's cached name; otherwise look up the contact (cached,
                // and we're already on Dispatchers.IO here).
                val cachedName = c.getString(nameIdx)?.takeIf { it.isNotBlank() }
                result += CallLogEntry(
                    id = c.getLong(idIdx),
                    number = number,
                    name = cachedName ?: ContactNames.lookup(context, number),
                    type = c.getInt(typeIdx),
                    date = c.getLong(dateIdx),
                    durationSec = c.getLong(durIdx),
                    accountId = c.getString(acctIdx),
                    presentation = c.getInt(presIdx)
                )
            }
        }
        return applySpamHints(result)
    }

    /**
     * Offline spam heuristics, no online database, no privacy cost:
     *  - WITHHELD: caller ID hidden/unknown/payphone (a stored, authoritative signal).
     *  - REPEATED: an un-named number that appears 3+ times within this page (the
     *    classic robo/call-bomb pattern). Contacts are never flagged.
     * WITHHELD takes priority over REPEATED when both apply.
     */
    private fun applySpamHints(rows: List<CallLogEntry>): List<CallLogEntry> {
        val counts = rows.filter { it.name == null && it.number.isNotBlank() }
            .groupingBy { it.number }.eachCount()
        return rows.map { e ->
            val hint = when {
                e.presentation != CallLog.Calls.PRESENTATION_ALLOWED -> SpamHint.WITHHELD
                e.name == null && (counts[e.number] ?: 0) >= 3 -> SpamHint.REPEATED
                else -> SpamHint.NONE
            }
            if (hint == e.spamHint) e else e.copy(spamHint = hint)
        }
    }
}
