package dev.montb.basicmonitor.thermal

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import java.io.File

/**
 * The temperature-related readings an ordinary app can get, with no permission:
 *  - the battery's temperature and charge state (always),
 *  - Android's thermal status and, on 11+, its "headroom" (how close the phone is to throttling),
 *  - the chip's own CPU and GPU sensors, ONLY if this phone's ROM leaves them readable. Most ROMs
 *    since about Android 10 block apps from them; some don't. Nothing here needs root.
 */
object ThermalSensors {

    data class Battery(val tempC: Float?, val pct: Int, val charging: Boolean)

    fun battery(context: Context): Battery {
        val i = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val tenths = i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val plugged = (i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        return Battery(
            tempC = if (tenths in -400..1000) tenths / 10f else null,
            pct = if (level >= 0 && scale > 0) level * 100 / scale else -1,
            charging = plugged
        )
    }

    /** Android's thermal status: 0 none, 1 light, 2 moderate, 3 severe, 4 critical, 5 emergency,
     *  6 shutdown. -1 before Android 10, which has no such thing. */
    fun thermalStatus(context: Context): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return -1
        return context.getSystemService(PowerManager::class.java)?.currentThermalStatus ?: -1
    }

    /** How close to throttling, on Android 11+: 0 = cool, 1.0 = at the throttling point. Null when
     *  unknown (older Android, or a phone that doesn't report it). */
    fun headroom(context: Context): Float? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val h = context.getSystemService(PowerManager::class.java)?.getThermalHeadroom(0) ?: return null
        return h.takeIf { !it.isNaN() && it >= 0f }
    }

    /** Android's own words for each level, shortened. */
    fun statusText(status: Int): String = when (status) {
        0 -> "No throttling"
        1 -> "Light throttling"
        2 -> "Moderate throttling"
        3 -> "Severe throttling"
        4 -> "Critical"
        5 -> "Emergency"
        6 -> "Shutting down"
        else -> "Not reported"
    }

    /** Thermal state right now. [zones] = false skips the chip sensors (file reads). */
    data class Snapshot(val status: Int, val headroom: Float?, val cpuC: Float?, val gpuC: Float?)

    /** Call off the main thread, at most about once a second (Android rate-limits the headroom). */
    fun snapshot(context: Context, zones: Boolean = true): Snapshot {
        var cpu: Float? = null
        var gpu: Float? = null
        if (zones) {
            for (z in chipZones) {
                val c = z.read() ?: continue
                if (z.isGpu) gpu = maxOf(gpu ?: c, c) else cpu = maxOf(cpu ?: c, c)
            }
        }
        return Snapshot(thermalStatus(context), headroom(context), cpu, gpu)
    }

    /** One readable chip sensor: its kernel name and its file. */
    class Zone(val type: String, private val temp: File) {
        val isGpu = type.contains("gpu", ignoreCase = true)
        /** °C, or null if it can't be read right now. Kernels report millidegrees, a few degrees. */
        fun read(): Float? = runCatching {
            val raw = temp.readText().trim().toLong()
            val c = if (raw > 1000 || raw < -1000) raw / 1000f else raw.toFloat()
            c.takeIf { it in -40f..150f }
        }.getOrNull()
    }

    /**
     * The CPU and GPU sensors this phone lets apps read (empty on most ROMs). Found once: each
     * thermal zone's "type" names it (Qualcomm: cpu-1-0, cpuss-0, gpuss-0; others: soc, tsens...).
     */
    val chipZones: List<Zone> by lazy {
        val dirs = File("/sys/class/thermal").listFiles { f -> f.name.startsWith("thermal_zone") }.orEmpty()
        dirs.mapNotNull { dir ->
            val type = runCatching { File(dir, "type").readText().trim() }.getOrNull() ?: return@mapNotNull null
            val wanted = listOf("cpu", "gpu", "soc", "tsens", "apc", "big", "little", "mid").any {
                type.contains(it, ignoreCase = true)
            }
            if (!wanted) return@mapNotNull null
            Zone(type, File(dir, "temp")).takeIf { it.read() != null }
        }.sortedBy { it.type }
    }
}
