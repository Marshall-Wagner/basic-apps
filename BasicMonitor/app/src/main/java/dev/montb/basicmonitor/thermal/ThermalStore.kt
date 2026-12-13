package dev.montb.basicmonitor.thermal

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Keeps the finished runs and which one is the baseline, in this app's private storage (the app
 * has no internet permission: nothing leaves the phone). The first good run becomes the baseline
 * automatically; any run can be made the baseline later (say, after the phone's cooling is fixed).
 */
object ThermalStore {
    private const val FILE = "thermal_tests"
    private const val RUNS = "runs"
    private const val BASELINE = "baseline"
    private const val MAX_RUNS = 50

    private fun prefs(c: Context) = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** Newest first. */
    fun runs(c: Context): List<ThermalRun> {
        val arr = runCatching { JSONArray(prefs(c).getString(RUNS, "[]")) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { runCatching { fromJson(it) }.getOrNull() } }
    }

    fun baseline(c: Context): ThermalRun? {
        val at = prefs(c).getLong(BASELINE, 0L)
        return runs(c).firstOrNull { it.at == at }
    }

    /** Save a finished run; the first run started in good conditions becomes the baseline. The
     *  oldest runs past [MAX_RUNS] are dropped, but never the baseline. */
    fun add(c: Context, run: ThermalRun) {
        val baseAt = prefs(c).getLong(BASELINE, 0L)
        val old = runs(c)
        val kept = (listOf(run) + old).filterIndexed { i, r -> i < MAX_RUNS || r.at == baseAt }
        val arr = JSONArray().apply { kept.forEach { put(toJson(it)) } }
        val edit = prefs(c).edit().putString(RUNS, arr.toString())
        val hasBaseline = old.any { it.at == baseAt }
        if (!hasBaseline && run.conditionsOk) edit.putLong(BASELINE, run.at)
        edit.apply()
    }

    fun setBaseline(c: Context, run: ThermalRun) = prefs(c).edit().putLong(BASELINE, run.at).apply()

    fun clear(c: Context) = prefs(c).edit().clear().apply()

    private fun toJson(r: ThermalRun) = JSONObject().apply {
        put("at", r.at); put("seconds", r.seconds); put("threads", r.threads)
        put("peak", r.peak); put("kept", r.keptPct); put("avg", r.avgPct); put("slow", r.slowAfterSec)
        r.batteryStartC?.let { put("bStart", it.toDouble()) }
        r.batteryEndC?.let { put("bEnd", it.toDouble()) }
        r.chipMaxC?.let { put("chip", it.toDouble()) }
        r.gpuMaxC?.let { put("gpu", it.toDouble()) }
        put("status", r.maxThermalStatus); put("model", r.model); put("system", r.system)
        put("ok", r.conditionsOk)
        // One decimal is far finer than the run-to-run spread, and keeps the stored text small.
        put("w", JSONArray().apply { r.windows.forEach { put(Math.round(it * 10) / 10.0) } })
    }

    private fun fromJson(o: JSONObject) = ThermalRun(
        at = o.getLong("at"),
        seconds = o.getInt("seconds"),
        threads = o.getInt("threads"),
        peak = o.getDouble("peak"),
        keptPct = o.getInt("kept"),
        avgPct = o.getInt("avg"),
        slowAfterSec = o.optInt("slow", -1),
        batteryStartC = o.optFloat("bStart"),
        batteryEndC = o.optFloat("bEnd"),
        chipMaxC = o.optFloat("chip"),
        gpuMaxC = o.optFloat("gpu"),
        maxThermalStatus = o.optInt("status", -1),
        model = o.optString("model"),
        system = o.optString("system"),
        conditionsOk = o.optBoolean("ok", false),
        windows = o.optJSONArray("w")?.let { a -> (0 until a.length()).map { a.optDouble(it, 0.0) } }.orEmpty()
    )

    private fun JSONObject.optFloat(key: String): Float? = if (has(key)) getDouble(key).toFloat() else null
}
