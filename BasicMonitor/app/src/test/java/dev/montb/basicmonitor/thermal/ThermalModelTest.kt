package dev.montb.basicmonitor.thermal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The thermal test's pure parts: summarizing a run, the fair-start check, the verdict against a
 * baseline, and matching a phone to reviewers' figures. No Android.
 */
class ThermalModelTest {

    private fun run(
        at: Long = 2_000L,
        peak: Double = 100.0,
        kept: Int = 70,
        avg: Int = 80,
        slowAfter: Int = 300,
        startC: Float? = 25f,
        endC: Float? = 40f,
        chipC: Float? = null,
        system: String = "build-1",
        ok: Boolean = true
    ) = ThermalRun(
        at = at, seconds = ThermalModel.SECONDS, threads = ThermalModel.THREADS, peak = peak,
        keptPct = kept, avgPct = avg, slowAfterSec = slowAfter, batteryStartC = startC, batteryEndC = endC,
        chipMaxC = chipC, gpuMaxC = null, maxThermalStatus = 1, model = "ASUS_AI2201_C", system = system,
        conditionsOk = ok
    )

    private val base = run(at = 1_000L)

    // --- summarize ---

    @Test
    fun nothingToSummarize() {
        assertNull(ThermalModel.summarize(emptyList()))
        assertNull(ThermalModel.summarize(listOf(0.0, 0.0)))
    }

    @Test
    fun peakLowestAverageAndFirstSlowdown() {
        val s = ThermalModel.summarize(listOf(100.0, 100.0, 95.0, 80.0, 85.0))!!
        assertEquals(100.0, s.peak, 0.0)
        assertEquals(80, s.keptPct)
        assertEquals(92, s.avgPct)
        assertEquals(30, s.slowAfterSec) // the 4th window (index 3) is the first below 90
    }

    @Test
    fun aSlowFirstWindowWhileRampingUpIsNotASlowdown() {
        val s = ThermalModel.summarize(listOf(70.0, 100.0, 98.0, 97.0))!!
        assertEquals(70, s.keptPct)
        assertEquals(-1, s.slowAfterSec)
    }

    @Test
    fun percentagesRoundDown() {
        val s = ThermalModel.summarize(listOf(3.0, 2.0))!!
        assertEquals(66, s.keptPct)
        assertEquals(83, s.avgPct)
    }

    // --- conditionsOk ---

    @Test
    fun fairStartNeedsUnpluggedChargedAndCool() {
        assertTrue(ThermalModel.conditionsOk(charging = false, batteryPct = 50, batteryC = 30f))
        assertFalse(ThermalModel.conditionsOk(charging = true, batteryPct = 50, batteryC = 30f))
        assertFalse(ThermalModel.conditionsOk(charging = false, batteryPct = 29, batteryC = 30f))
        assertTrue(ThermalModel.conditionsOk(charging = false, batteryPct = 30, batteryC = 35f))
        assertFalse(ThermalModel.conditionsOk(charging = false, batteryPct = 30, batteryC = 35.1f))
        assertTrue(ThermalModel.conditionsOk(charging = false, batteryPct = 30, batteryC = null))
    }

    @Test
    fun clockIsMinutesAndSeconds() {
        assertEquals("0:05", ThermalModel.clock(5))
        assertEquals("15:00", ThermalModel.clock(900))
    }

    // --- compare: levels ---

    @Test
    fun noBaselineYet() {
        assertEquals(ThermalModel.Level.NO_BASELINE, ThermalModel.compare(run(), null).level)
    }

    @Test
    fun theBaselineAgainstItself() {
        assertEquals(ThermalModel.Level.BASELINE, ThermalModel.compare(base, base).level)
    }

    @Test
    fun smallDifferencesAreTheSame() {
        val v = ThermalModel.compare(run(avg = 76, kept = 68, peak = 98.0), base)
        assertEquals(ThermalModel.Level.SAME, v.level)
        assertTrue(v.notes.isEmpty())
    }

    @Test
    fun sevenPointsBelowIsSlightlyWorse() {
        assertEquals(ThermalModel.Level.SLIGHTLY_WORSE, ThermalModel.compare(run(avg = 73), base).level)
        assertEquals(ThermalModel.Level.SAME, ThermalModel.compare(run(avg = 74), base).level)
    }

    @Test
    fun anyMeasureFifteenBelowIsWorse() {
        assertEquals(ThermalModel.Level.WORSE, ThermalModel.compare(run(avg = 65), base).level)
        assertEquals(ThermalModel.Level.WORSE, ThermalModel.compare(run(kept = 54), base).level)
        assertEquals(ThermalModel.Level.WORSE, ThermalModel.compare(run(peak = 84.0), base).level)
    }

    @Test
    fun clearlyHigherAverageIsBetter() {
        assertEquals(ThermalModel.Level.BETTER, ThermalModel.compare(run(avg = 90, kept = 75, peak = 101.0), base).level)
        // Better on average but a much lower lowest window is still a worse run.
        assertEquals(ThermalModel.Level.WORSE, ThermalModel.compare(run(avg = 90, kept = 50), base).level)
    }

    // --- compare: notes ---

    @Test
    fun anUnfairStartIsNoted() {
        val v = ThermalModel.compare(run(ok = false), base)
        assertTrue(v.notes.first().contains("charging"))
        // ...even with no baseline to compare against.
        assertEquals(1, ThermalModel.compare(run(ok = false), null).notes.size)
    }

    @Test
    fun aWarmerStartIsNotedFromThreeDegrees() {
        assertTrue(ThermalModel.compare(run(startC = 28f), base).notes.any { it.contains("3 °C warmer") })
        assertTrue(ThermalModel.compare(run(startC = 27.9f), base).notes.isEmpty())
    }

    @Test
    fun aSystemUpdateIsNoted() {
        assertTrue(ThermalModel.compare(run(system = "build-2"), base).notes.any { it.contains("updated") })
    }

    @Test
    fun slowingDownTwoMinutesSoonerIsNoted() {
        val neverSlowed = run(at = 1_000L, slowAfter = -1)
        val notes = ThermalModel.compare(run(slowAfter = 600), neverSlowed).notes
        assertTrue(notes.any { it.contains("after 10:00") && it.contains("for 15:00") })
        assertTrue(ThermalModel.compare(run(slowAfter = 800), neverSlowed).notes.isEmpty())
    }

    @Test
    fun slowerWithoutGettingWarmerIsNoted() {
        assertTrue(ThermalModel.compare(run(avg = 70, endC = 40f), base).notes.any { it.contains("no warmer") })
        assertTrue(ThermalModel.compare(run(avg = 70, endC = 41f), base).notes.any { it.contains("no warmer") })
        assertTrue(ThermalModel.compare(run(avg = 70, endC = 42f), base).notes.isEmpty())
        // Only said of a run that actually slowed down more.
        assertTrue(ThermalModel.compare(run(avg = 78, endC = 38f), base).notes.isEmpty())
    }

    @Test
    fun aChipRunningHotterAgainstTheBatteryIsNoted() {
        val b = run(at = 1_000L, chipC = 80f, endC = 40f)
        assertTrue(ThermalModel.compare(run(chipC = 90f, endC = 40f), b).notes.any { it.contains("10 °C hotter") })
        assertTrue(ThermalModel.compare(run(chipC = 87f, endC = 40f), b).notes.isEmpty())
        // No chip reading on one side: nothing to compare.
        assertTrue(ThermalModel.compare(run(chipC = 95f, endC = 40f), base).notes.isEmpty())
    }

    // --- reviewers' figures ---

    @Test
    fun modelsMatchTheirReference() {
        assertEquals("Asus ROG Phone 6 / 6 Pro", ThermalReference.referenceFor("ASUS_AI2201_C")?.name)
        assertEquals("Asus ROG Phone 5 / 5s", ThermalReference.referenceFor("ASUS_I005DA")?.name)
        assertEquals("Samsung Galaxy S22+ (Snapdragon)", ThermalReference.referenceFor("SM-S906U")?.name)
        assertEquals("Samsung Galaxy S24 Ultra", ThermalReference.referenceFor("SM-S928B")?.name)
        assertEquals("Google Pixel 9 Pro / 9 Pro XL", ThermalReference.referenceFor("Pixel 9 Pro XL")?.name)
        assertEquals("Google Pixel 10 Pro / 10 Pro XL", ThermalReference.referenceFor(" Pixel 10 Pro ")?.name)
    }

    @Test
    fun otherModelsHaveNoReference() {
        assertNull(ThermalReference.referenceFor("SM-S906B")) // the Exynos S22+
        assertNull(ThermalReference.referenceFor("Pixel 9"))
        assertNull(ThermalReference.referenceFor("HTC 10"))
    }

    @Test
    fun rangesAreInOrder() {
        ThermalReference.ALL.forEach { r ->
            assertEquals(r.name, r.lowPct == null, r.highPct == null)
            val low = r.lowPct ?: return@forEach
            assertTrue(r.name, low <= r.highPct!!)
        }
    }

    @Test
    fun resultAgainstReviewers() {
        val s24 = ThermalReference.referenceFor("SM-S928U")!!
        assertTrue(ThermalReference.against(run(avg = 57), s24).contains("in line"))
        assertTrue(ThermalReference.against(run(avg = 56), s24).contains("below"))
        assertEquals("kept about 62 to 74% of its peak", ThermalReference.rangeText(s24))

        val rog6 = ThermalReference.referenceFor("ASUS_AI2201_D")!!
        assertTrue(ThermalReference.against(run(), rog6).contains("your own baseline"))
        assertEquals("no 15-minute percentage published", ThermalReference.rangeText(rog6))
        assertEquals("kept about 74% of its peak", ThermalReference.rangeText(ThermalReference.referenceFor("SM-S918U")!!))
        assertNotNull(rog6.temps)
    }
}
