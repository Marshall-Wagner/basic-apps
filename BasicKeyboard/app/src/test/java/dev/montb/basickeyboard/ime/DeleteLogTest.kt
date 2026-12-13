package dev.montb.basickeyboard.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for the parts of [DeleteLog] that don't need Android: storage format and wording. */
class DeleteLogTest {

    private val qq = DeleteLog.Entry(
        at = 1_765_000_000_000, app = "com.tencent.mobileqq", chars = 42, singles = 2, words = 6, selections = 0
    )
    private val notes = DeleteLog.Entry(
        at = 1_765_000_100_000, app = "com.example.notes", chars = 25, singles = 0, words = 0, selections = 1
    )

    @Test
    fun entriesSurviveARoundTrip() {
        assertEquals(listOf(qq, notes), DeleteLog.decode(DeleteLog.encode(listOf(qq, notes))))
    }

    @Test
    fun aDamagedLineIsSkippedNotTheWholeLog() {
        val lines = DeleteLog.encode(listOf(qq, notes)).lines()
        val damaged = listOf(lines[0], "not\ta\tvalid\tline", "12\tx\tnot-a-number\t0\t0\t0", lines[1])
            .joinToString("\n")
        assertEquals(listOf(qq, notes), DeleteLog.decode(damaged))
    }

    @Test
    fun nothingStoredMeansNoEntries() {
        assertTrue(DeleteLog.decode(null).isEmpty())
        assertTrue(DeleteLog.decode("").isEmpty())
    }

    @Test
    fun theDescriptionNamesAHeldBackspaceFirst() {
        // Word deletes only come from a held backspace, the tell-tale of a runaway or resting touch.
        assertEquals("held backspace, 6 whole-word deletes, 2 single-character deletes", DeleteLog.how(qq))
    }

    @Test
    fun theDescriptionNamesASelection() {
        assertEquals("a selection deleted", DeleteLog.how(notes))
    }

    @Test
    fun anEntryWithNoCountsSaysUnknown() {
        assertEquals("unknown", DeleteLog.how(qq.copy(singles = 0, words = 0, selections = 0)))
    }
}
