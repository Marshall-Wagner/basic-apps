package dev.montb.basicmonitor.data

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import java.io.File

/** A snapshot of the system stats we can read. Values we can't read are null / -1. */
data class Stats(
    val cpuCores: Int,
    val cpuModel: String,       // e.g. "Snapdragon 8+ Gen 1 (SM8475)"
    val cpuCurMhz: List<Int>,   // per-core current MHz; -1 for a core we couldn't read
    val cpuMaxMhz: Int,         // highest max across cores, or -1
    val gpuModel: String?,      // e.g. "Adreno 730" (via OpenGL), or null if unobtainable
    val gpuCurMhz: Int?,        // null when the kernel hides GPU freq from apps (needs root)
    val gpuMaxMhz: Int?,
    val ramUsed: Long, val ramTotal: Long,
    val swapUsed: Long, val swapTotal: Long,   // combined zram + storage swap; 0 if none
    val storageFree: Long, val storageTotal: Long,
    val batteryPct: Int,        // -1 if unknown
    val batteryTempC: Float?,   // null if unknown
    val charging: Boolean
)

object SystemStats {

    fun read(context: Context): Stats {
        // Every core the chip has, from the kernel's list. availableProcessors() counts only the
        // cores online right now, and the ids aren't contiguous when a power mode turns some off,
        // so the fastest (highest-numbered) cores could go unread entirely.
        val coreIds = possibleCores
        val cur = coreIds.map { c -> cpuKhz(c, "scaling_cur_freq")?.let { (it / 1000).toInt() } ?: -1 }
        val maxMhz = coreIds
            .mapNotNull { cpuKhz(it, "cpuinfo_max_freq") ?: cpuKhz(it, "scaling_max_freq") }
            .maxOrNull()?.let { (it / 1000).toInt() } ?: -1

        val am = context.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        val ramTotal = mi.totalMem
        val ramUsed = (mi.totalMem - mi.availMem).coerceAtLeast(0)
        // /proc/meminfo read once for both values (it was opened, and a regex compiled, twice).
        val meminfo = runCatching {
            File("/proc/meminfo").bufferedReader().useLines { parseMeminfo(it, setOf("SwapTotal", "SwapFree")) }
        }.getOrDefault(emptyMap())
        val swapTotalKb = meminfo["SwapTotal"] ?: 0L
        val swapFreeKb = meminfo["SwapFree"] ?: 0L

        val stat = runCatching { StatFs(Environment.getDataDirectory().path) }.getOrNull()

        val (pct, temp, charging) = battery(context)

        return Stats(
            cpuCores = coreIds.size,
            cpuModel = cpuModelName,
            cpuCurMhz = cur,
            cpuMaxMhz = maxMhz,
            gpuModel = GpuInfo.renderer(),
            gpuCurMhz = GPU_CUR.firstNotNullOfOrNull { (path, perMhz) -> readLong(path)?.let { (it / perMhz).toInt() } },
            gpuMaxMhz = gpuMaxMhz,
            ramUsed = ramUsed, ramTotal = ramTotal,
            swapUsed = (swapTotalKb - swapFreeKb).coerceAtLeast(0) * 1024,
            swapTotal = swapTotalKb * 1024,
            storageFree = stat?.availableBytes ?: 0L,
            storageTotal = stat?.totalBytes ?: 0L,
            batteryPct = pct, batteryTempC = temp, charging = charging
        )
    }

    /** The cores the chip has (not just those online), from /sys/devices/system/cpu/possible. */
    private val possibleCores: List<Int> by lazy {
        readFirstLine("/sys/devices/system/cpu/possible")?.let { parseCpuList(it) }?.takeIf { it.isNotEmpty() }
            ?: (0 until Runtime.getRuntime().availableProcessors()).toList()
    }

    /** "0-3,6-7" -> [0, 1, 2, 3, 6, 7]. internal so unit tests can drive it. */
    internal fun parseCpuList(text: String): List<Int> =
        text.trim().split(',').flatMap { part ->
            val p = part.trim()
            val dash = p.indexOf('-')
            if (dash < 0) listOfNotNull(p.toIntOrNull())
            else {
                val a = p.substring(0, dash).toIntOrNull()
                val b = p.substring(dash + 1).toIntOrNull()
                if (a == null || b == null || b < a) emptyList() else (a..b).toList()
            }
        }.distinct().sorted()

    /** The [keys] wanted from /proc/meminfo lines ("SwapTotal:  4194300 kB"), in kB. internal for tests. */
    internal fun parseMeminfo(lines: Sequence<String>, keys: Set<String>): Map<String, Long> {
        val out = HashMap<String, Long>()
        for (line in lines) {
            val key = line.substringBefore(':', "")
            if (key !in keys) continue
            line.substringAfter(':').trim().substringBefore(' ').toLongOrNull()?.let { out[key] = it }
            if (out.size == keys.size) break
        }
        return out
    }

    // Doesn't change while the app runs: worked out once. On Android 11 and older it parsed
    // /proc/cpuinfo (twice) on every one-second refresh.
    private val cpuModelName: String by lazy { cpuModel() }

    private fun cpuKhz(core: Int, file: String): Long? =
        readLong("/sys/devices/system/cpu/cpu$core/cpufreq/$file")

    // Each path with its unit (how many of it make one MHz), rather than guessing the unit from
    // the size of the number: a kHz value above 1 GHz (1,100,000) looked like Hz and read "1 MHz".
    private const val HZ = 1_000_000L
    private const val MHZ = 1L
    private val GPU_CUR = listOf(
        "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq" to HZ,   // Adreno
        "/sys/class/kgsl/kgsl-3d0/gpuclk" to HZ,             // Adreno
        "/sys/class/kgsl/kgsl-3d0/clock_mhz" to MHZ,         // Adreno
        "/sys/kernel/gpu/gpu_clock" to MHZ,                  // some Mali
        "/sys/class/devfreq/gpufreq/cur_freq" to HZ          // generic devfreq
    )

    /**
     * The GPU's hardware top speed: the highest step it supports, from its frequency table.
     * max_gpuclk, read first before, is the CURRENT cap, which drops while the phone throttles,
     * so "up to" and the bar changed exactly when the phone was hot. A constant, so read once.
     */
    private val gpuMaxMhz: Int? by lazy {
        listOf(
            "/sys/class/kgsl/kgsl-3d0/gpu_available_frequencies",
            "/sys/class/kgsl/kgsl-3d0/devfreq/available_frequencies",
            "/sys/class/devfreq/gpufreq/available_frequencies"
        ).firstNotNullOfOrNull { path ->
            readFirstLine(path)?.split(Regex("\\s+"))?.mapNotNull { it.toLongOrNull() }?.maxOrNull()
        }?.let { (it / HZ).toInt() }
            ?: listOf(
                "/sys/class/kgsl/kgsl-3d0/devfreq/max_freq" to HZ,
                "/sys/class/kgsl/kgsl-3d0/max_gpuclk" to HZ,
                "/sys/kernel/gpu/gpu_max_clock" to MHZ
            ).firstNotNullOfOrNull { (path, perMhz) -> readLong(path)?.let { (it / perMhz).toInt() } }
    }

    /** Normalize a raw clock value (Hz / kHz / MHz) to MHz by magnitude.
     *  internal (not private) so unit tests can exercise the heuristic directly. */
    internal fun toMhz(raw: Long): Int = when {
        raw > 1_000_000 -> (raw / 1_000_000).toInt()   // Hz
        raw > 10_000 -> (raw / 1000).toInt()           // kHz
        else -> raw.toInt()                            // already MHz
    }

    // Read the first line of a (single-value) sysfs file. bufferedReader avoids the sysfs
    // "reported length 0" gotcha; any SELinux/permission failure just yields null.
    private fun readLong(path: String): Long? = runCatching {
        File(path).bufferedReader().use { it.readLine() }?.trim()?.toLongOrNull()
    }.getOrNull()

    // Battery level, temperature and plug state change over seconds to minutes; reading them
    // every second was two system calls a second for nothing. Refreshed every 10 seconds.
    private const val BATTERY_EVERY_MS = 10_000L
    @Volatile private var batteryAt = 0L
    @Volatile private var batteryCached = Triple(-1, null as Float?, false)

    private fun battery(context: Context): Triple<Int, Float?, Boolean> {
        val now = android.os.SystemClock.elapsedRealtime()
        if (batteryAt != 0L && now - batteryAt < BATTERY_EVERY_MS) return batteryCached
        val bm = context.getSystemService(BatteryManager::class.java)
        val rawPct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        val pct = if (rawPct in 0..100) rawPct else -1
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        // Tenths of a degree. Zero and below are real readings (a cold battery outdoors); only the
        // missing-value default, and nonsense, mean unknown.
        val tempTenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val temp = if (tempTenths in -400..1000) tempTenths / 10f else null
        // Plugged in, not "status FULL": several ROMs keep reporting FULL for a while after the
        // phone is unplugged at 100%.
        val charging = (intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        return Triple(pct, temp, charging).also {
            batteryCached = it
            batteryAt = now
        }
    }

    private val SOC_NAMES = mapOf(
        "SM8475" to "Snapdragon 8+ Gen 1",
        "SM8450" to "Snapdragon 8 Gen 1",
        "SM8550" to "Snapdragon 8 Gen 2",
        "SM8650" to "Snapdragon 8 Gen 3",
        "SM8350" to "Snapdragon 888",
        "SM8325" to "Snapdragon 888+",
        "SM8250" to "Snapdragon 865",
        "SM8150" to "Snapdragon 855",
        "SDM845" to "Snapdragon 845",
        "MSM8998" to "Snapdragon 835",
        "MSM8996" to "Snapdragon 820",
        "SM7325" to "Snapdragon 778G",
        "SM7250" to "Snapdragon 765G"
    )

    // Qualcomm platform codenames (Build.BOARD) -> marketing name. Needed pre-Android-12
    // where Build.SOC_MODEL is unavailable (e.g. the ROG 5 reports BOARD = "lahaina").
    private val CODENAMES = mapOf(
        "cape" to "Snapdragon 8+ Gen 1",
        "taro" to "Snapdragon 8 Gen 1",
        "kalama" to "Snapdragon 8 Gen 2",
        "pineapple" to "Snapdragon 8 Gen 3",
        "lahaina" to "Snapdragon 888",
        "kona" to "Snapdragon 865",
        "msmnile" to "Snapdragon 855",
        "sdm845" to "Snapdragon 845",
        "msm8998" to "Snapdragon 835",
        "msm8996" to "Snapdragon 820",
        "lito" to "Snapdragon 765G",
        "bengal" to "Snapdragon 662"
    )

    private fun cpuModel(): String {
        // 1. SOC_MODEL (Android 12+), e.g. "SM8475".
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val m = Build.SOC_MODEL
            if (m.isNotBlank() && m != "UNKNOWN") return matchSoc(m) ?: m
        }
        // 2. Qualcomm soc0 sysfs / cpuinfo (older devices), look for an SM/MSM code.
        for (raw in listOfNotNull(readFirstLine("/sys/devices/soc0/machine"), procHardware())) {
            matchSoc(raw)?.let { return it }
        }
        // 3. Board platform codename -> SoC (pre-12, where SOC_MODEL is absent).
        CODENAMES[Build.BOARD.lowercase()]?.let { return it }
        // 4. Last resort: prefer the codename over the generic "qcom".
        return listOfNotNull(procHardware(), Build.BOARD.takeIf { it.isNotBlank() && it != "qcom" })
            .firstOrNull() ?: Build.HARDWARE.ifBlank { "Unknown CPU" }
    }

    // internal (not private) so unit tests can exercise the SoC-code matching directly.
    internal fun matchSoc(raw: String): String? =
        SOC_NAMES.entries.firstOrNull { raw.contains(it.key, ignoreCase = true) }
            ?.let { "${it.value} (${it.key})" }

    private fun procHardware(): String? = runCatching {
        File("/proc/cpuinfo").bufferedReader().useLines { lines ->
            lines.firstOrNull { it.startsWith("Hardware", ignoreCase = true) }
                ?.substringAfter(':')?.trim()?.takeIf { it.isNotBlank() }
        }
    }.getOrNull()

    private fun readFirstLine(path: String): String? = runCatching {
        File(path).bufferedReader().use { it.readLine() }?.trim()?.takeIf { it.isNotBlank() }
    }.getOrNull()
}
