package dev.montb.basickeyboard.ime

/**
 * The run of text the keyboard has just deleted, so a bulk delete can be undone with one tap.
 * Pure logic, no Android, so it is unit-tested (DeleteBurstTest).
 *
 * This is a safety net rather than a fix. Twice a whole QQ message vanished and the cause was
 * diagnosed from the code rather than seen; whatever the trigger, if it was the KEYBOARD that did
 * the deleting, this keeps the text so it can be put back.
 *
 * A run is deletes made one after another at the same spot. Each delete notes the text that
 * should then sit just in front of the cursor, and the next delete only carries the run on if it
 * finds exactly that there. Anything else (the cursor tapped somewhere else, text typed, the app
 * editing the field) makes the next delete start a new run, so a restore can never glue together
 * text taken from two different places.
 */
internal class DeleteBurst {

    enum class Kind { SINGLE, WORD, SELECTION }

    // Deleting works backwards from the cursor, so the chunks are kept in the order they went and
    // reversed only when the text is actually asked for. Recording a delete stays cheap however
    // long a held backspace runs, instead of rebuilding the whole run on every tick.
    private val chunks = ArrayList<String>()

    var length = 0
        private set
    var singles = 0
        private set
    var words = 0
        private set
    var selections = 0
        private set

    // What should be in front of the cursor if nothing has touched the field since the last
    // delete, and whether that is ALL of the text in front of it (the read reached the start of
    // the field) or only the end of it.
    private var expectedBefore = ""
    private var expectedIsAll = false

    /**
     * Whether a delete that finds [before] in front of the cursor carries this run on: the run is
     * empty, or the cursor is still exactly where the last delete left it. A selection never
     * carries a run on, since making one moves the cursor.
     */
    fun continues(before: CharSequence, kind: Kind): Boolean {
        if (isEmpty()) return true
        if (kind == Kind.SELECTION) return false
        return if (expectedIsAll) {
            before.contentEquals(expectedBefore)
        } else {
            // Only the end of the text was seen; an empty end can't identify a spot at all.
            expectedBefore.isNotEmpty() && before.endsWith(expectedBefore)
        }
    }

    /**
     * Record a delete. [before] is the text that was in front of the cursor just before it, read
     * [CONTEXT] characters back: for SINGLE and WORD it ends with [chunk], for SELECTION it is the
     * text in front of the selection. Callers end the old run first when [continues] says no.
     */
    fun record(chunk: CharSequence, kind: Kind, before: CharSequence) {
        if (chunk.isEmpty()) return
        chunks += chunk.toString()
        length += chunk.length
        when (kind) {
            Kind.SINGLE -> singles++
            Kind.WORD -> words++
            Kind.SELECTION -> selections++
        }
        val left = if (kind == Kind.SELECTION) before.length
        else (before.length - chunk.length).coerceAtLeast(0)
        expectedBefore = before.subSequence(0, left).toString()
        expectedIsAll = before.length < CONTEXT
    }

    /** Big enough to be worth offering back: past a few typo fixes, into "where did my text go". */
    val isBulk: Boolean get() = length >= BULK_CHARS

    /** The last delete removed everything in front of the cursor, so if the field now reads as
     *  empty, that was this keyboard and not the app clearing it. */
    val clearedToFieldStart: Boolean
        get() = !isEmpty() && expectedIsAll && expectedBefore.isEmpty()

    fun isEmpty(): Boolean = chunks.isEmpty()

    /** The deleted text in reading order. */
    fun text(): String = buildString(length) {
        for (i in chunks.indices.reversed()) append(chunks[i])
    }

    fun clear() {
        chunks.clear()
        length = 0
        singles = 0
        words = 0
        selections = 0
        expectedBefore = ""
        expectedIsAll = false
    }

    companion object {
        const val BULK_CHARS = 20

        /** How far back in front of the cursor the keyboard reads on each delete: enough to find
         *  a whole word, and to recognise the same spot again on the next delete. */
        const val CONTEXT = 64
    }
}
