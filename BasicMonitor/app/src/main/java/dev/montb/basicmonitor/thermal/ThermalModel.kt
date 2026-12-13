package dev.montb.basicmonitor.thermal

/**
 * The thermal test's results and how to read them. Pure, no Android, so it is unit-tested
 * (ThermalModelTest).
 *
 * The test is shaped like the "CPU Throttling Test" app reviewers use (20 threads, 15 minutes,
 * how much of its top speed the phone keeps), so a result can be held up against what reviewers
 * measured on new phones of the same model. The real comparison, though, is a phone against its
 * OWN first run: that is what can show its cooling getting worse over the years.
 *
 * Speeds are this app's own unit (millions of loop steps a second, see CpuLoad). Changing the
 * work loop changes that unit, which would make stored runs incomparable with new ones.
 */

/** One finished run. */
data class ThermalRun(
    val at: Long,                 // when it finished, epoch ms
    val seconds: Int,             // how long it ran
    val threads: Int,
    val peak: Double,             // best 10-second window
    val keptPct: Int,             // lowest window, as % of peak
    val avgPct: Int,              // average over the run, as % of peak
    val slowAfterSec: Int,        // first time below 90% of peak, or -1 if never
    val batteryStartC: Float?,
    val batteryEndC: Float?,
    val chipMaxC: Float?,         // hottest CPU sensor reading, if the phone lets apps read it
    val gpuMaxC: Float?,          // hottest GPU sensor reading, if readable
    val maxThermalStatus: Int,    // Android's thermal status at its worst (0 none .. 6 shutdown), -1 unknown
    val model: String,            // e.g. "ASUS_AI2201_C"
    val system: String,           // the system build, to spot an update between runs
    val conditionsOk: Boolean,    // cool, not charging, enough battery when it started
    val windows: List<Double> = emptyList()  // speed of each 10-second window, in order
)

/** Peak, lowest and average speed from 10-second window speeds, as [ThermalRun] reports them. */
data class Summary(val peak: Double, val keptPct: Int, val avgPct: Int, val slowAfterSec: Int)

object ThermalModel {

    const val THREADS = 20
    const val SECONDS = 15 * 60
    const val WINDOW_SECONDS = 10
    const val WINDOWS = SECONDS / WINDOW_SECONDS

    /** Battery temperature at which the test will still count a run as a fair one. */
    const val MAX_START_BATTERY_C = 35f
    const val MIN_START_BATTERY_PCT = 30

    /** Summarize 10-second window speeds (in order). Null when there is nothing to summarize. */
    fun summarize(windows: List<Double>): Summary? {
        if (windows.isEmpty()) return null
        val peak = windows.max()
        if (peak <= 0.0) return null
        val kept = (windows.min() / peak * 100).toInt()
        val avg = (windows.average() / peak * 100).toInt()
        // When it first slowed below 90% of its peak, counting only after it reached the peak (a
        // slow first window while the CPU ramps up isn't throttling). -1 if it never did.
        val peakIndex = windows.indexOf(peak)
        val firstSlow = (peakIndex + 1 until windows.size).firstOrNull { windows[it] < peak * 0.9 }
        val slowAfter = firstSlow?.let { it * WINDOW_SECONDS } ?: -1
        return Summary(peak, kept, avg, slowAfter)
    }

    /** Whether a run's starting conditions make it a fair test (and fit to be a baseline). */
    fun conditionsOk(charging: Boolean, batteryPct: Int, batteryC: Float?): Boolean =
        !charging && batteryPct >= MIN_START_BATTERY_PCT && (batteryC == null || batteryC <= MAX_START_BATTERY_C)

    /** "m:ss", for times within a run. */
    fun clock(seconds: Int): String = "%d:%02d".format(seconds / 60, seconds % 60)

    enum class Level { NO_BASELINE, BASELINE, BETTER, SAME, SLIGHTLY_WORSE, WORSE }

    data class Verdict(val level: Level, val headline: String, val notes: List<String>)

    /**
     * [run] against [baseline] (the same phone's own earlier run). The cut-offs are an estimate,
     * not from any published standard: under ~7 points is normal day-to-day spread for this kind of
     * test; 15 or more, repeated, is more than conditions alone usually explain.
     */
    fun compare(run: ThermalRun, baseline: ThermalRun?): Verdict {
        val notes = ArrayList<String>()
        if (!run.conditionsOk) {
            notes += "This run started while charging, warm or low on battery, so it reads worse than " +
                "the cooling really is. Use a run started cool, unplugged and above $MIN_START_BATTERY_PCT%."
        }
        if (baseline == null) {
            return Verdict(
                Level.NO_BASELINE,
                "No baseline yet. The first run started cool, unplugged and above " +
                    "$MIN_START_BATTERY_PCT% becomes the baseline on its own, or make any run the baseline below.",
                notes
            )
        }
        if (baseline.at == run.at) {
            return Verdict(
                Level.BASELINE,
                "This is your baseline. Run the test again every few months, in the same conditions, " +
                    "to see whether the cooling changes.",
                notes
            )
        }

        val avgDrop = baseline.avgPct - run.avgPct
        val keptDrop = baseline.keptPct - run.keptPct
        val peakDrop = ((baseline.peak - run.peak) / baseline.peak * 100).toInt()
        val worst = maxOf(avgDrop, keptDrop, peakDrop)

        val s = run.batteryStartC
        val b = baseline.batteryStartC
        if (s != null && b != null && s - b >= 3f) {
            notes += "This run started %.0f °C warmer than the baseline, which on its own lowers the result.".format(s - b)
        }
        if (run.system != baseline.system) {
            notes += "The system has been updated since the baseline. Updates can change how hard the " +
                "phone slows itself down, so part of any difference may be the update."
        }
        // Signs that point at the cooling itself rather than the room.
        val runSlow = if (run.slowAfterSec < 0) run.seconds else run.slowAfterSec
        val baseSlow = if (baseline.slowAfterSec < 0) baseline.seconds else baseline.slowAfterSec
        if (baseSlow - runSlow >= 120) {
            notes += "It began slowing down after ${clock(runSlow)}; at the baseline it held its full " +
                "speed for ${clock(baseSlow)}."
        }
        val endRun = run.batteryEndC
        val endBase = baseline.batteryEndC
        if (worst >= 7 && endRun != null && endBase != null && endRun <= endBase + 1f) {
            notes += ("It slowed down more, yet the battery ended no warmer than at the baseline (%.0f °C, " +
                "was %.0f °C). Heat staying at the chip instead of spreading into the body fits worn " +
                "thermal paste or pads (or, after an update, stricter settings) better than a warm room " +
                "does.").format(endRun, endBase)
        }
        val gapRun = gap(run)
        val gapBase = gap(baseline)
        if (gapRun != null && gapBase != null && gapRun - gapBase >= 8f) {
            notes += ("The chip ran %.0f °C hotter, measured against the battery, than at the baseline: " +
                "heat is leaving the chip less easily than it did.").format(gapRun - gapBase)
        }

        return when {
            worst >= 15 -> Verdict(
                Level.WORSE,
                "Holds noticeably less speed than at the baseline (average ${run.avgPct}% of peak, " +
                    "was ${baseline.avgPct}%). If that repeats in a cool room, out of the case and not " +
                    "charging, the cooling is worth having checked: the thermal paste or pads between the " +
                    "chip and the phone's heat spreader can dry out over the years.",
                notes
            )
            worst >= 7 -> Verdict(
                Level.SLIGHTLY_WORSE,
                "A little below the baseline (average ${run.avgPct}% of peak, was ${baseline.avgPct}%). " +
                    "That is within normal day-to-day variation; test again another day before reading " +
                    "anything into it.",
                notes
            )
            avgDrop <= -7 -> Verdict(
                Level.BETTER,
                "Better than the baseline (average ${run.avgPct}% of peak, was ${baseline.avgPct}%). A " +
                    "cooler room, or a baseline taken warm, would explain it. If this run's conditions are " +
                    "the ones you'll repeat, make it the baseline.",
                notes
            )
            else -> Verdict(
                Level.SAME,
                "Same as the baseline (average ${run.avgPct}% of peak, was ${baseline.avgPct}%): the " +
                    "cooling is doing what it did then.",
                notes
            )
        }
    }

    /** How much hotter the chip got than the battery, when both were read. */
    private fun gap(r: ThermalRun): Float? {
        val chip = r.chipMaxC ?: return null
        val battery = r.batteryEndC ?: return null
        return chip - battery
    }
}
