package dev.montb.basickeyboard.ime

import dev.montb.basickeyboard.ime.DeleteBurst.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [DeleteBurst], driven the way BasicKeyboardService drives it: read up to
 * [DeleteBurst.CONTEXT] characters in front of the cursor, close the run if the delete doesn't
 * continue it, record, then delete. A fake field stands in for the app's text box.
 */
class DeleteBurstTest {

    /** A text box with a cursor. */
    private class Field(var text: String, var cursor: Int = text.length) {
        fun before(): String = text.substring(maxOf(0, cursor - DeleteBurst.CONTEXT), cursor)
        fun remove(from: Int, to: Int) {
            text = text.removeRange(from, to)
            cursor = from
        }
        fun type(s: String) {
            text = text.substring(0, cursor) + s + text.substring(cursor)
            cursor += s.length
        }
    }

    private val burst = DeleteBurst()

    /** Text of every run that was closed, in order: what the service logs and keeps. */
    private val closed = mutableListOf<String>()

    private fun note(chunk: String, kind: Kind, before: String) {
        if (!burst.continues(before, kind)) {
            closed += burst.text()
            burst.clear()
        }
        burst.record(chunk, kind, before)
    }

    /** One backspace tap. */
    private fun Field.backspace() {
        val b = before()
        if (b.isEmpty()) return
        note(b.takeLast(1), Kind.SINGLE, b)
        remove(cursor - 1, cursor)
    }

    /** One held-backspace tick: the previous word plus any spaces after it, as the service does. */
    private fun Field.deleteWord() {
        val b = before()
        if (b.isEmpty()) return
        var i = b.length
        while (i > 0 && b[i - 1].isWhitespace()) i--
        while (i > 0 && !b[i - 1].isWhitespace()) i--
        val n = (b.length - i).takeIf { it > 0 } ?: 1
        note(b.takeLast(n), Kind.WORD, b)
        remove(cursor - n, cursor)
    }

    /** Select [from, to) and delete it. */
    private fun Field.deleteSelection(from: Int, to: Int) {
        note(text.substring(from, to), Kind.SELECTION, text.substring(maxOf(0, from - DeleteBurst.CONTEXT), from))
        remove(from, to)
    }

    // --- what a run holds ---

    @Test
    fun backspacingRebuildsTheDeletedTextInReadingOrder() {
        val f = Field("see you at noon")
        repeat(4) { f.backspace() }
        assertEquals("noon", burst.text())
        assertEquals(4, burst.length)
        assertEquals(4, burst.singles)
        assertEquals("see you at ", f.text)
    }

    @Test
    fun heldBackspaceRebuildsWholeWordsInReadingOrder() {
        val f = Field("one two three four")
        repeat(3) { f.deleteWord() }
        assertEquals("two three four", burst.text())
        assertEquals(3, burst.words)
        assertEquals("one ", f.text)
    }

    @Test
    fun aRunBecomesBulkAtTwentyCharacters() {
        val f = Field("abcdefghijklmnopqrstuvwxyz")
        repeat(DeleteBurst.BULK_CHARS - 1) { f.backspace() }
        assertFalse(burst.isBulk)
        f.backspace()
        assertTrue(burst.isBulk)
    }

    @Test
    fun aLongHoldGivesBackExactlyWhatItTook() {
        // Longer than the read window many times over, so both ways of recognising the spot are
        // used: the end of the text far from the start, the whole of it near the start.
        val original = (1..1500).joinToString(" ") { "w$it" }
        val f = Field(original)
        while (f.text.isNotEmpty()) f.deleteWord()
        assertTrue("one run, never split", closed.isEmpty())
        assertEquals(original, burst.text())
    }

    // --- where a run ends ---

    @Test
    fun deletingSomewhereElseStartsANewRun() {
        // The case that used to glue two places together: delete at the end, tap into the
        // middle, delete again. Restoring must give back the second piece only.
        val f = Field("The quick brown fox jumps over the lazy dog")
        repeat(12) { f.backspace() }
        f.cursor = 9                                  // tap after "The quick"
        repeat(5) { f.backspace() }
        assertEquals(listOf("the lazy dog"), closed)
        assertEquals("quick", burst.text())
    }

    @Test
    fun typingThenDeletingStartsANewRun() {
        val f = Field("hello world")
        repeat(5) { f.backspace() }
        f.type("there")
        repeat(2) { f.backspace() }
        assertEquals(listOf("world"), closed)
        assertEquals("re", burst.text())
    }

    @Test
    fun farFromTheStartTheEndOfTheTextIdentifiesTheSpot() {
        val f = Field((1..80).joinToString(" "))      // longer than the read window
        repeat(3) { f.backspace() }
        assertTrue(closed.isEmpty())
        f.cursor = 100
        f.backspace()
        assertEquals(1, closed.size)
        assertEquals(1, burst.length)
    }

    @Test
    fun aSpotWithTheSameEndingButMoreBeforeItIsNotTheSameSpot() {
        // Near the start of the field the whole text in front of the cursor was seen, so it must
        // match whole: "xa" ends like "a" but is a different place.
        val f = Field("ab")
        f.backspace()                                 // leaves "a", all of it seen
        assertFalse(burst.continues("xa", Kind.SINGLE))
        assertTrue(burst.continues("a", Kind.SINGLE))
    }

    @Test
    fun aWholeWindowDeletedAtOnceLeavesNothingToRecogniseSoTheNextDeleteStartsAfresh() {
        // A 64-character run with no spaces goes in one tick and leaves no visible text to match.
        // Splitting there is the safe side of the trade: never glue, at worst split.
        val f = Field("z".repeat(100))
        f.deleteWord()
        f.deleteWord()
        assertEquals(1, closed.size)
    }

    // --- selections (a selected-then-deleted run is never lost unlogged) ---

    @Test
    fun aSelectionClosesTheRunBeforeItInsteadOfWipingIt() {
        val f = Field("alpha beta gamma delta epsilon zeta eta theta")
        repeat(25) { f.backspace() }
        assertTrue(burst.isBulk)
        val held = burst.text()
        f.deleteSelection(0, 5)                       // "alpha"
        assertEquals("the bulk run was closed, so it is logged and kept", listOf(held), closed)
        assertEquals("alpha", burst.text())
        assertEquals(1, burst.selections)
        assertEquals(0, burst.singles)
    }

    @Test
    fun backspacingOnFromASelectionCarriesItsRunOn() {
        val f = Field("good morning everyone")
        f.deleteSelection(5, 12)                      // "morning"
        repeat(5) { f.backspace() }                   // "good "
        assertTrue(closed.isEmpty())
        assertEquals("good morning", burst.text())
    }

    // --- telling the keyboard's own emptying apart from the app's ---

    @Test
    fun deletingEverythingInFrontOfTheCursorIsNoticed() {
        val f = Field("short note")
        repeat(9) { f.backspace() }
        assertFalse(burst.clearedToFieldStart)
        f.backspace()
        assertTrue(burst.clearedToFieldStart)
    }

    // --- housekeeping ---

    @Test
    fun anEmptyChunkRecordsNothing() {
        burst.record("", Kind.SINGLE, "abc")
        assertTrue(burst.isEmpty())
    }

    @Test
    fun clearForgetsEverything() {
        val f = Field("some words here")
        f.deleteWord()
        f.backspace()
        burst.clear()
        assertTrue(burst.isEmpty())
        assertEquals(0, burst.length)
        assertEquals(0, burst.singles + burst.words + burst.selections)
        assertEquals("", burst.text())
        assertTrue("an empty run takes any spot", burst.continues("anything", Kind.SINGLE))
    }
}
