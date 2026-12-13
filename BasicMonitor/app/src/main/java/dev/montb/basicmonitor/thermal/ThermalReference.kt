package dev.montb.basicmonitor.thermal

/**
 * What reviewers measured on NEW phones of a few well-known models. Two kinds of figure:
 *  - speed kept: how much of its top CPU speed the phone kept under a full, all-core load for
 *    about 15 minutes (the "CPU Throttling Test" app, 20 threads), the same shape as this app's test;
 *  - outside temperature: the hottest spot on the phone's surface under a long full load, measured
 *    with an infrared thermometer (mostly Notebookcheck, in a room around 21 °C). Apps can't read
 *    that spot; the battery sensor this app reads usually sits lower.
 * Gathered December 2026 from published reviews and a crowdsourced ranking. Pure, no Android, so
 * it is unit-tested.
 *
 * Treat these as rough ranges, not targets: reviewers' figures for the same model differ by 10 to
 * 20 points depending on room temperature, run length, performance mode and software version. A
 * phone compared with its own first run is the comparison that can actually show its cooling
 * getting worse.
 */
object ThermalReference {

    data class Reference(
        val name: String,
        val chip: String,
        /** Rough range of the share of peak speed new phones kept, or null when none was published. */
        val lowPct: Int?,
        val highPct: Int?,
        val summary: String,
        /** Outside temperatures reviewers measured on new ones, or null when none were found. */
        val temps: String?,
        val sources: String,
        val matches: (String) -> Boolean
    )

    val ALL = listOf(
        Reference(
            "Asus ROG Phone 6 / 6 Pro", "Snapdragon 8+ Gen 1", null, null,
            "Built to hold its speed: reviewers saw a gradual, deliberate slow-down with no sudden drops, " +
                "and it stayed comfortable to hold after an hour of full load. No 15-minute percentage was " +
                "published.",
            "Asus's own test: the back stayed at or below 44.2 °C after 30 minutes of gaming in X Mode " +
                "(37.2 °C with the clip-on fan). One reviewer saw 48 °C at the peak of a GPU stress test " +
                "without the fan.",
            "GSMArena, XDA Developers, Android Headlines, Can Buy or Not"
        ) { it.startsWith("ASUS_AI2201") },
        Reference(
            "Asus ROG Phone 5 / 5s", "Snapdragon 888", 79, 100,
            "One of the best-cooled phones of its year: 93% after 15 minutes without the fan in one " +
                "review, no throttling at all in an hour in another, 79% after 45 minutes in a third.",
            "Notebookcheck: at most 37.3 °C on the front and 35.8 °C on the back under full load, about " +
                "28 °C idle. The metal frame reached 51.6 °C in a long GPU test without the fan.",
            "Digit, GSMArena, smarthomecustomization, Notebookcheck"
        ) { it.startsWith("ASUS_I005D") },
        Reference(
            "Samsung Galaxy S22+ (Snapdragon)", "Snapdragon 8 Gen 1", 77, 84,
            "About 84% after 15 minutes and 77% after 30 in a review of the Snapdragon model. (The European " +
                "Exynos model isn't covered.)",
            null,
            "Digit"
        ) { it.startsWith("SM-S906") && !it.startsWith("SM-S906B") },
        Reference(
            "Samsung Galaxy S23 Ultra", "Snapdragon 8 Gen 2 for Galaxy", 74, 74,
            "About 74%, from a crowdsourced ranking with only two phones in it so far, so a weak figure.",
            "Notebookcheck: only 31.1 °C at most under sustained load in a 20.8 °C room, 23.4 °C idle (it " +
                "slows itself rather than heat up). Other reviewers measured 42.5 to 45.5 °C in heavier tests.",
            "cpu.astramak.ru ranking, Notebookcheck, Digit, ShaunChng.com"
        ) { it.startsWith("SM-S918") },
        Reference(
            "Samsung Galaxy S24 Ultra", "Snapdragon 8 Gen 3 for Galaxy", 62, 74,
            "Between about 62% and 74%: 74% in one owner's test in a cold (17 °C) room, 65 to 70% reported " +
                "from GSMArena's review, 62% in a crowdsourced ranking.",
            "Notebookcheck: up to 45.8 °C on the back and 44.1 °C on the front under sustained load in a " +
                "21.6 °C room, about 26 °C idle.",
            "GSMArena (via XDA forum), an owner's test on X, cpu.astramak.ru, Notebookcheck"
        ) { it.startsWith("SM-S928") },
        Reference(
            "Samsung Galaxy S25 Ultra", "Snapdragon 8 Elite for Galaxy", 55, 59,
            "About 55 to 59%: GSMArena measured a 41% CPU performance loss under sustained load; a " +
                "crowdsourced ranking shows 55%.",
            "Notebookcheck: never above 43.5 °C (back) under constant load in a 20.9 °C room, about 24 °C idle.",
            "GSMArena, cpu.astramak.ru, Notebookcheck"
        ) { it.startsWith("SM-S938") },
        Reference(
            "Google Pixel 9 Pro / 9 Pro XL", "Tensor G4", 43, 65,
            "Throttles early and hard: in a widely reported test the 9 Pro XL dipped to about 43% of its " +
                "peak after four minutes, then held around 65%. (Measured on the 9 Pro XL; the 9 Pro has the " +
                "same chip in a smaller body.)",
            "Notebookcheck: up to 42.8 °C (9 Pro) and 42.4 °C (9 Pro XL) under load in a room around " +
                "21.5 °C, about 27 to 29 °C idle.",
            "Notebookcheck, TechRadar"
        ) { it == "Pixel 9 Pro XL" || it == "Pixel 9 Pro" },
        Reference(
            "Google Pixel 10 Pro / 10 Pro XL", "Tensor G5", 39, 64,
            "Wide spread between tests: 39 to 47% in early tests; GSMArena's retest after a software update " +
                "never fell below 64%. Newer software throttles less.",
            "Notebookcheck: never above 42 °C under constant load (10 Pro). Another reviewer measured " +
                "39.4 °C on the screen during benchmarks.",
            "GSMArena, Gizbot, Burnout Benchmark, Notebookcheck, GIGAZINE"
        ) { it == "Pixel 10 Pro" || it == "Pixel 10 Pro XL" }
    )

    /** The reference for this phone's model code (Build.MODEL), or null if none is known. */
    fun referenceFor(model: String): Reference? = ALL.firstOrNull { it.matches(model.trim()) }

    /** "kept about 62 to 74% of its peak", or a plain note when no percentage was published. */
    fun rangeText(ref: Reference): String {
        val low = ref.lowPct
        val high = ref.highPct
        return when {
            low == null || high == null -> "no 15-minute percentage published"
            low == high -> "kept about $low% of its peak"
            else -> "kept about $low to $high% of its peak"
        }
    }

    /** How [run] stands against what reviewers measured on new phones of its model. */
    fun against(run: ThermalRun, ref: Reference): String {
        val low = ref.lowPct
        val high = ref.highPct
        if (low == null || high == null) {
            return "${ref.summary} With no percentage to hold your result against, your own baseline " +
                "is the comparison that counts."
        }
        val range = if (low == high) "about $low%" else "about $low to $high%"
        return if (run.avgPct >= low - 5) {
            "Your average of ${run.avgPct}% of peak is in line with what reviewers measured on new ones " +
                "($range)."
        } else {
            "Your average of ${run.avgPct}% of peak is below what reviewers measured on new ones ($range). " +
                "Their tests ran in different rooms, modes and software versions, and their app's work " +
                "isn't exactly this app's, so treat this as a hint to watch your own baseline, not as a " +
                "diagnosis."
        }
    }
}
