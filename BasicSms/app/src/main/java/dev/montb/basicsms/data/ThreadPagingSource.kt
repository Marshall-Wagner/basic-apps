package dev.montb.basicsms.data

import androidx.paging.PagingSource
import androidx.paging.PagingState
import kotlin.coroutines.cancellation.CancellationException

/** A position in a thread, newest-first order: (date DESC, _id DESC). */
internal data class Cursor(val date: Long, val id: Long)

internal fun MessageEntity.cursor() = Cursor(timestamp, id)

/** Which slice of a thread to fetch, relative to a [Cursor]. */
internal enum class Slice {
    /** The newest messages; no cursor. */
    NEWEST,
    /** The cursor's own message and older (a reload that starts mid-thread). */
    FROM,
    /** Strictly older than the cursor (scrolling up). */
    OLDER,
    /** Strictly newer than the cursor (filling in toward the newest). */
    NEWER
}

/**
 * One fetch request. [selection], [args] and [sortOrder] are what the SMS provider query needs;
 * they are built here, as plain strings, so the SQL is unit-tested without a device.
 *
 * Column names are the SMS provider's own ("address", "date", "_id", Telephony.Sms.*).
 */
internal data class ThreadQuery(val slice: Slice, val cursor: Cursor?, val limit: Int) {

    fun selection(): String = when (slice) {
        Slice.NEWEST -> "address = ?"
        Slice.FROM -> "address = ? AND (date < ? OR (date = ? AND _id <= ?))"
        Slice.OLDER -> "address = ? AND (date < ? OR (date = ? AND _id < ?))"
        Slice.NEWER -> "address = ? AND (date > ? OR (date = ? AND _id > ?))"
    }

    fun args(address: String): Array<String> {
        val c = cursor ?: return arrayOf(address)
        return arrayOf(address, c.date.toString(), c.date.toString(), c.id.toString())
    }

    /** NEWER reads oldest-first so LIMIT keeps the messages right next to the cursor; the
     *  fetcher reverses it back to newest-first. Ties on date break by _id, so order is total. */
    fun sortOrder(): String =
        if (slice == Slice.NEWER) "date ASC, _id ASC LIMIT $limit"
        else "date DESC, _id DESC LIMIT $limit"

    val readsOldestFirst: Boolean get() = slice == Slice.NEWER
}

/**
 * Pages a conversation newest-first, keyed by MESSAGE rather than by position.
 *
 * It used to load by offset ("messages 50 to 100"). Every new message shifts every offset by one,
 * so once the thread reloads live as messages arrive, an offset page could repeat a message
 * already on screen (a duplicate list key, which crashes the list) and a reload always restarted
 * from the newest, throwing away the user's place in older history. The same shift could already
 * bite after sending a message in a long thread and scrolling up. Keying by (date, _id) is immune
 * to insertions: "older than this message" means the same thing however many arrive.
 *
 * [fetch] runs the query and returns rows NEWEST-FIRST whatever the [ThreadQuery]'s own order.
 */
internal class ThreadPagingSource(
    private val fetch: suspend (ThreadQuery) -> List<MessageEntity>
) : PagingSource<Cursor, MessageEntity>() {

    override suspend fun load(params: LoadParams<Cursor>): LoadResult<Cursor, MessageEntity> = try {
        val size = params.loadSize
        when (params) {
            is LoadParams.Refresh -> {
                val key = params.key
                val rows = fetch(ThreadQuery(if (key == null) Slice.NEWEST else Slice.FROM, key, size))
                LoadResult.Page(
                    data = rows,
                    // From the newest there is nothing newer. From a mid-thread key there may be,
                    // e.g. the message that just arrived and triggered this reload.
                    prevKey = if (key == null) null else rows.firstOrNull()?.cursor() ?: key,
                    nextKey = if (rows.size < size) null else rows.last().cursor()
                )
            }
            is LoadParams.Append -> {
                val rows = fetch(ThreadQuery(Slice.OLDER, params.key, size))
                LoadResult.Page(
                    data = rows,
                    prevKey = null,
                    nextKey = if (rows.size < size) null else rows.last().cursor()
                )
            }
            is LoadParams.Prepend -> {
                val rows = fetch(ThreadQuery(Slice.NEWER, params.key, size))
                LoadResult.Page(
                    data = rows,
                    prevKey = if (rows.size < size) null else rows.first().cursor(),
                    nextKey = null
                )
            }
        }
    } catch (e: CancellationException) {
        throw e   // never swallow cancellation; the old catch-all did
    } catch (e: Exception) {
        LoadResult.Error(e)
    }

    /**
     * Where a reload starts, so it keeps the user's place. Near the newest, reload from the very
     * top (which also picks up a just-arrived message in one go). Further up, start half a load
     * newer than where they are, so what they are reading stays loaded and stays on screen.
     */
    override fun getRefreshKey(state: PagingState<Cursor, MessageEntity>): Cursor? {
        val anchor = state.anchorPosition ?: return null
        val target = anchor - state.config.initialLoadSize / 2
        if (target <= 0) return null
        return state.closestItemToPosition(target)?.cursor()
    }
}
