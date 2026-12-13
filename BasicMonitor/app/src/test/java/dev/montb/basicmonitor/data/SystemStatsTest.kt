package dev.montb.basicmonitor.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Unit tests for SystemStats' pure helpers: clock-unit normalization and SoC-code matching.
 * No Android (no Build, no Context, no sysfs reads).
 */
class SystemStatsTest {

    // --- toMhz: normalize a raw clock value (Hz / kHz / MHz) to MHz by magnitude ---

    @Test
    fun hertzValueIsConvertedToMhz() {
        assertEquals(700, SystemStats.toMhz(700_000_000L)) // 700 MHz expressed in Hz
    }

    @Test
    fun kilohertzValueIsConvertedToMhz() {
        assertEquals(700, SystemStats.toMhz(700_000L)) // 700 MHz expressed in kHz
    }

    @Test
    fun megahertzValueIsLeftAsIs() {
        assertEquals(700, SystemStats.toMhz(700L)) // already MHz
    }

    @Test
    fun toMhzThresholdsMatchTheHeuristic() {
        // Documents the magnitude cut-offs: > 1e6 = Hz, > 1e4 = kHz, else already MHz.
        assertEquals(1000, SystemStats.toMhz(1_000_000L)) // not > 1e6, so read as kHz -> 1000
        assertEquals(10_000, SystemStats.toMhz(10_000L))  // not > 1e4, so read as MHz as-is
    }

    // --- matchSoc: map an SoC code found anywhere in a string to its marketing name ---

    @Test
    fun matchesAKnownSocCode() {
        assertEquals("Snapdragon 8+ Gen 1 (SM8475)", SystemStats.matchSoc("SM8475"))
    }

    @Test
    fun matchesSocCodeEmbeddedAndCaseInsensitive() {
        assertEquals("Snapdragon 888 (SM8350)", SystemStats.matchSoc("Qualcomm sm8350 board"))
    }

    @Test
    fun unknownSocReturnsNull() {
        assertNull(SystemStats.matchSoc("MediaTek Dimensity 9000"))
    }

    // --- parseCpuList: the kernel's list of cores, offline ones included ---

    @Test
    fun aRangeListsEveryCore() {
        assertEquals((0..7).toList(), SystemStats.parseCpuList("0-7"))
    }

    @Test
    fun gapsAndSingleCoresAreKept() {
        // Cores 4 and 5 switched off by a power mode: the prime cores 6 and 7 are still listed.
        assertEquals(listOf(0, 1, 2, 3, 6, 7), SystemStats.parseCpuList("0-3,6-7"))
        assertEquals(listOf(0, 2), SystemStats.parseCpuList("0,2\n"))
    }

    @Test
    fun nonsenseGivesNoCores() {
        assertEquals(emptyList<Int>(), SystemStats.parseCpuList("x-y"))
        assertEquals(emptyList<Int>(), SystemStats.parseCpuList("5-2"))
    }

    // --- parseMeminfo: both swap values from one read of /proc/meminfo ---

    @Test
    fun meminfoValuesAreReadInKilobytes() {
        val lines = sequenceOf(
            "MemTotal:       11811532 kB",
            "SwapTotal:       4194300 kB",
            "SwapFree:        3000000 kB",
            "Dirty:               100 kB"
        )
        assertEquals(
            mapOf("SwapTotal" to 4_194_300L, "SwapFree" to 3_000_000L),
            SystemStats.parseMeminfo(lines, setOf("SwapTotal", "SwapFree"))
        )
    }

    @Test
    fun aMissingKeyIsSimplyAbsent() {
        assertEquals(emptyMap<String, Long>(), SystemStats.parseMeminfo(sequenceOf("MemTotal: 1 kB"), setOf("SwapTotal")))
    }
}
