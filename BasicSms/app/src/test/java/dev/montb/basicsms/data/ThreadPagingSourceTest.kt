package dev.montb.basicsms.data

import androidx.paging.PagingConfig
import androidx.paging.PagingSource.LoadParams
import androidx.paging.PagingSource.LoadResult
import androidx.paging.PagingState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [ThreadPagingSource]. Pure logic, no device: an in-memory "provider" applies each
 * [Slice] with its own comparison, independent of the SQL strings, which are tested separately.
 *
 * The property that matters is that a message arriving while the thread is open, which is exactly
 * when the thread now reloads, can never make a message load twice (a duplicate list key crashes
 * the list) or go missing. Offset paging failed this; keyset paging must not.
 */
class ThreadPagingSourceTest {

    /** Messages newest-first, the way the provider returns them. */
    private val store = mutableListOf<MessageEntity>()
    private var nextId = 1L

    private fun add(timestamp: Long, body: String = "m$timestamp"): MessageEntity =
        MessageEntity(id = nextId++, address = "+15550001111", body = body, timestamp = timestamp, incoming = true)
            .also { store += it }

    private val newestFirst = compareByDescending<MessageEntity> { it.timestamp }.thenByDescending { it.id }

    /** The fake provider: applies the slice by comparing (date, id), never by parsing SQL. */
    private fun fetch(q: ThreadQuery): List<MessageEntity> {
        val all = store.sortedWith(newestFirst)
        val c = q.cursor
        val picked = when (q.slice) {
            Slice.NEWEST -> all
            Slice.FROM -> all.filter { it.timestamp < c!!.date || (it.timestamp == c.date && it.id <= c.id) }
            Slice.OLDER -> all.filter { it.timestamp < c!!.date || (it.timestamp == c.date && it.id < c.id) }
            Slice.NEWER -> all.filter { it.timestamp > c!!.date || (it.timestamp == c.date && it.id > c.id) }
        }
        // NEWER keeps the rows closest to the cursor (the oldest of the newer ones).
        return if (q.slice == Slice.NEWER) picked.takeLast(q.limit) else picked.take(q.limit)
    }

    private var failNext = false
    private fun source() = ThreadPagingSource { q ->
        if (failNext) { failNext = false; error("provider unavailable") }
        fetch(q)
    }

    @Suppress("UNCHECKED_CAST")
    private fun page(result: LoadResult<Cursor, MessageEntity>) =
        result as LoadResult.Page<Cursor, MessageEntity>

    private fun refresh(src: ThreadPagingSource, key: Cursor? = null, size: Int = 3) =
        page(runBlocking { src.load(LoadParams.Refresh(key, size, false)) })

    private fun append(src: ThreadPagingSource, key: Cursor, size: Int = 3) =
        page(runBlocking { src.load(LoadParams.Append(key, size, false)) })

    private fun prepend(src: ThreadPagingSource, key: Cursor, size: Int = 3) =
        page(runBlocking { src.load(LoadParams.Prepend(key, size, false)) })

    private fun ids(p: LoadResult.Page<Cursor, MessageEntity>) = p.data.map { it.id }

    // --- loading ---

    @Test
    fun refreshFromTheTopLoadsTheNewestNewestFirst() {
        (1..10L).forEach { add(it * 100) }
        val p = refresh(source())
        assertEquals(listOf(1000L, 900L, 800L), p.data.map { it.timestamp })
        assertNull("nothing is newer than the newest", p.prevKey)
        assertNotNull("more older messages to load", p.nextKey)
    }

    @Test
    fun appendLoadsStrictlyOlderWithNoOverlap() {
        (1..10L).forEach { add(it * 100) }
        val src = source()
        val first = refresh(src)
        val second = append(src, first.nextKey!!)
        assertEquals(listOf(700L, 600L, 500L), second.data.map { it.timestamp })
        assertTrue(ids(first).intersect(ids(second).toSet()).isEmpty())
    }

    @Test
    fun pagingThroughTheWholeThreadYieldsEveryMessageOnceInOrder() {
        (1..10L).forEach { add(it * 100) }
        val src = source()
        val seen = mutableListOf<MessageEntity>()
        var p = refresh(src)
        seen += p.data
        while (p.nextKey != null) { p = append(src, p.nextKey!!); seen += p.data }
        assertEquals(store.sortedWith(newestFirst).map { it.id }, seen.map { it.id })
    }

    @Test
    fun aMessageArrivingBetweenPagesCannotDuplicateOrDropAnything() {
        // The case offset paging got wrong: the first page is on screen, a new message lands,
        // and the next page is loaded. By offset, "messages 3 to 5" would now start one earlier
        // and repeat the last message already shown.
        (1..10L).forEach { add(it * 100) }
        val src = source()
        val first = refresh(src)
        add(5000, "arrived just now")
        val rest = mutableListOf<MessageEntity>()
        var p = append(src, first.nextKey!!)
        rest += p.data
        while (p.nextKey != null) { p = append(src, p.nextKey!!); rest += p.data }

        val older = ids(first) + rest.map { it.id }
        assertEquals("a message loaded twice", older.size, older.toSet().size)
        // Every original message is still present exactly once.
        assertEquals(10, older.size)
        // And the new one is reachable by prepending from the top of the first page.
        assertNull(first.prevKey)   // a fresh refresh from the top would include it
        val fromTop = refresh(src)
        assertEquals("arrived just now", fromTop.data.first().body)
    }

    @Test
    fun prependLoadsStrictlyNewerNewestFirst() {
        (1..10L).forEach { add(it * 100) }
        val src = source()
        val mid = store.first { it.timestamp == 400L }
        val p = prepend(src, mid.cursor())
        assertEquals(listOf(700L, 600L, 500L), p.data.map { it.timestamp })
        assertNotNull("still newer messages beyond this page", p.prevKey)
    }

    @Test
    fun aReloadFromMidThreadKeepsTheAnchorAndCanReachANewMessage() {
        (1..10L).forEach { add(it * 100) }
        val src = source()
        val anchor = store.first { it.timestamp == 500L }
        val p = refresh(src, key = anchor.cursor())
        assertEquals("the reload must include the message it was keyed on", anchor.id, p.data.first().id)
        assertEquals(listOf(500L, 400L, 300L), p.data.map { it.timestamp })

        add(9999, "new")
        // Walk newer from the reload's prevKey to the very top: it ends at the new message.
        var key = p.prevKey
        val newer = mutableListOf<MessageEntity>()
        while (key != null) { val q = prepend(src, key); newer.addAll(0, q.data); key = q.prevKey }
        assertEquals("new", newer.first().body)
        assertTrue(newer.none { it.id in ids(p) })
    }

    @Test
    fun messagesSharingATimestampAreNeitherLostNorDuplicated() {
        // Two texts in the same millisecond (common for split multipart messages), straddling a
        // page boundary. Ordering by date alone would lose or repeat one; the id tie-break keeps
        // the order total.
        add(100); add(200); add(300); add(300); add(300); add(400)
        val src = source()
        val seen = mutableListOf<Long>()
        var p = refresh(src, size = 2)
        seen += ids(p)
        while (p.nextKey != null) { p = append(src, p.nextKey!!, size = 2); seen += ids(p) }
        assertEquals(6, seen.size)
        assertEquals(seen.size, seen.toSet().size)
    }

    @Test
    fun anEmptyThreadLoadsCleanly() {
        val p = refresh(source())
        assertTrue(p.data.isEmpty())
        assertNull(p.prevKey)
        assertNull(p.nextKey)
    }

    @Test
    fun aProviderFailureIsReportedNotThrown() {
        add(100)
        val src = source()
        failNext = true
        val result = runBlocking { src.load(LoadParams.Refresh(null, 3, false)) }
        assertTrue(result is LoadResult.Error)
    }

    // --- where a reload starts ---

    // The key type is spelled out: with both keys null, Kotlin can't work out that it is Cursor.
    private fun stateAt(anchor: Int?, loaded: List<MessageEntity>): PagingState<Cursor, MessageEntity> = PagingState(
        pages = listOf(LoadResult.Page<Cursor, MessageEntity>(loaded, prevKey = null, nextKey = null)),
        anchorPosition = anchor,
        config = PagingConfig(pageSize = 50, enablePlaceholders = false),
        leadingPlaceholderCount = 0
    )

    @Test
    fun aReloadNearTheNewestStartsFromTheTop() {
        (1..300L).forEach { add(it) }
        val loaded = store.sortedWith(newestFirst)
        // At the bottom of the screen, i.e. reading the newest messages.
        assertNull(source().getRefreshKey(stateAt(0, loaded)))
        assertNull(source().getRefreshKey(stateAt(null, loaded)))
    }

    @Test
    fun aReloadFurtherUpStartsHalfALoadNewerThanTheReader() {
        (1..300L).forEach { add(it) }
        val loaded = store.sortedWith(newestFirst)
        val key = source().getRefreshKey(stateAt(200, loaded))!!
        // initialLoadSize is 150 (3 x 50), so the reload starts 75 newer than index 200...
        assertEquals(loaded[125].cursor(), key)
        // ...and 150 rows from there cover where the reader is.
        assertTrue(200 in 125 until 125 + 150)
    }

    // --- the SQL handed to the provider ---

    @Test
    fun queriesSelectTheRightSliceAndBreakTiesById() {
        val c = Cursor(date = 1_700_000_000_000, id = 42)
        assertEquals("address = ?", ThreadQuery(Slice.NEWEST, null, 50).selection())
        assertEquals(
            "address = ? AND (date < ? OR (date = ? AND _id < ?))",
            ThreadQuery(Slice.OLDER, c, 50).selection()
        )
        assertEquals(
            "address = ? AND (date < ? OR (date = ? AND _id <= ?))",
            ThreadQuery(Slice.FROM, c, 50).selection()
        )
        assertEquals(
            "address = ? AND (date > ? OR (date = ? AND _id > ?))",
            ThreadQuery(Slice.NEWER, c, 50).selection()
        )
    }

    @Test
    fun queryArgumentsLineUpWithTheirPlaceholders() {
        val c = Cursor(date = 1_700_000_000_000, id = 42)
        assertArrayEquals(arrayOf("+1555"), ThreadQuery(Slice.NEWEST, null, 50).args("+1555"))
        for (slice in listOf(Slice.FROM, Slice.OLDER, Slice.NEWER)) {
            val q = ThreadQuery(slice, c, 50)
            assertArrayEquals(arrayOf("+1555", "1700000000000", "1700000000000", "42"), q.args("+1555"))
            assertEquals("placeholders and args disagree", q.selection().count { it == '?' }, q.args("+1555").size)
        }
    }

    @Test
    fun newerReadsOldestFirstAndEverythingElseNewestFirst() {
        val c = Cursor(1, 1)
        assertEquals("date ASC, _id ASC LIMIT 50", ThreadQuery(Slice.NEWER, c, 50).sortOrder())
        assertTrue(ThreadQuery(Slice.NEWER, c, 50).readsOldestFirst)
        for (slice in listOf(Slice.NEWEST, Slice.FROM, Slice.OLDER)) {
            assertEquals("date DESC, _id DESC LIMIT 50", ThreadQuery(slice, c, 50).sortOrder())
        }
    }
}
