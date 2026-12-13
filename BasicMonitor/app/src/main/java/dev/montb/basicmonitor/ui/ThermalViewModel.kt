package dev.montb.basicmonitor.ui

import android.app.Application
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.montb.basicmonitor.thermal.CpuLoad
import dev.montb.basicmonitor.thermal.ThermalModel
import dev.montb.basicmonitor.thermal.ThermalRun
import dev.montb.basicmonitor.thermal.ThermalSensors
import dev.montb.basicmonitor.thermal.ThermalStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Runs the thermal test and keeps the saved runs. Lives in a ViewModel so turning the phone doesn't
 * end a 15-minute test; MainActivity stops it when the app leaves the screen, because Android slows
 * apps it can't see and the result would measure that instead of the cooling.
 */
class ThermalViewModel(app: Application) : AndroidViewModel(app) {

    /** What the screen shows while a test runs. */
    data class Live(
        val elapsedSec: Int,
        val windows: List<Double>,
        val batteryC: Float?,
        val status: Int,
        val headroom: Float?,
        val cpuC: Float?,
        val gpuC: Float?
    )

    var live by mutableStateOf<Live?>(null)
        private set
    var runs by mutableStateOf<List<ThermalRun>>(emptyList())
        private set
    var baselineAt by mutableStateOf(0L)
        private set
    /** The run the results card shows; 0 = the newest. */
    var selectedAt by mutableStateOf(0L)
    /** Why the last test ended early, until the next one starts. */
    var message by mutableStateOf<String?>(null)
        private set

    val running: Boolean get() = live != null
    val baseline: ThermalRun? get() = runs.firstOrNull { it.at == baselineAt }
    val shown: ThermalRun? get() = runs.firstOrNull { it.at == selectedAt } ?: runs.firstOrNull()

    private var job: Job? = null

    init {
        viewModelScope.launch { reload() }
    }

    private suspend fun reload() {
        val ctx = getApplication<Application>()
        val (r, b) = withContext(Dispatchers.IO) { ThermalStore.runs(ctx) to (ThermalStore.baseline(ctx)?.at ?: 0L) }
        runs = r
        baselineAt = b
    }

    fun start() {
        if (job?.isActive == true) return
        message = null
        val ctx = getApplication<Application>()
        job = viewModelScope.launch {
            val start = withContext(Dispatchers.IO) { ThermalSensors.battery(ctx) }
            val fair = ThermalModel.conditionsOk(start.charging, start.pct, start.tempC)
            val windows = ArrayList<Double>()
            var battery = start.tempC
            var snap = withContext(Dispatchers.IO) { ThermalSensors.snapshot(ctx) }
            var maxStatus = snap.status
            var cpuMax = snap.cpuC
            var gpuMax = snap.gpuC
            live = Live(0, emptyList(), battery, snap.status, snap.headroom, snap.cpuC, snap.gpuC)

            val load = CpuLoad(ThermalModel.THREADS)
            load.start()
            try {
                // A few seconds for the clocks to ramp up and the loop to be compiled, unmeasured.
                delay(WARMUP_MS)
                val t0 = SystemClock.elapsedRealtime()
                var windowStart = t0
                var windowWork = load.work
                for (sec in 1..ThermalModel.SECONDS) {
                    delay((t0 + sec * 1000L - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                    val endOfWindow = sec % ThermalModel.WINDOW_SECONDS == 0
                    if (endOfWindow) {
                        val now = SystemClock.elapsedRealtime()
                        val work = load.work
                        val secs = (now - windowStart) / 1000.0
                        if (secs > 0) windows += (work - windowWork) / secs / 1e6
                        windowStart = now
                        windowWork = work
                    }
                    // Status and headroom each second; battery and chip sensors once a window.
                    snap = withContext(Dispatchers.IO) { ThermalSensors.snapshot(ctx, zones = endOfWindow) }
                    if (endOfWindow) {
                        battery = withContext(Dispatchers.IO) { ThermalSensors.battery(ctx) }.tempC ?: battery
                        snap.cpuC?.let { c -> cpuMax = maxOf(cpuMax ?: c, c) }
                        snap.gpuC?.let { c -> gpuMax = maxOf(gpuMax ?: c, c) }
                    }
                    maxStatus = maxOf(maxStatus, snap.status)
                    val prev = live
                    live = Live(
                        elapsedSec = sec,
                        windows = if (endOfWindow) windows.toList() else prev?.windows.orEmpty(),
                        batteryC = battery,
                        status = snap.status,
                        headroom = snap.headroom,
                        cpuC = if (endOfWindow) snap.cpuC else prev?.cpuC,
                        gpuC = if (endOfWindow) snap.gpuC else prev?.gpuC
                    )
                }
            } finally {
                load.stop()
                live = null
            }

            val s = ThermalModel.summarize(windows)
            if (s == null) {
                message = "The test couldn't measure any work, so nothing was saved."
                return@launch
            }
            val run = ThermalRun(
                at = System.currentTimeMillis(),
                seconds = ThermalModel.SECONDS,
                threads = ThermalModel.THREADS,
                peak = s.peak,
                keptPct = s.keptPct,
                avgPct = s.avgPct,
                slowAfterSec = s.slowAfterSec,
                batteryStartC = start.tempC,
                batteryEndC = battery,
                chipMaxC = cpuMax,
                gpuMaxC = gpuMax,
                maxThermalStatus = maxStatus,
                model = Build.MODEL,
                system = Build.FINGERPRINT,
                conditionsOk = fair,
                windows = windows.toList()
            )
            withContext(Dispatchers.IO) { ThermalStore.add(ctx, run) }
            reload()
            selectedAt = run.at
        }
    }

    /** End a running test; nothing is saved. [reason] is shown on the screen. */
    fun stop(reason: String) {
        if (job?.isActive != true) return
        job?.cancel()
        job = null
        message = reason
    }

    fun makeBaseline(run: ThermalRun) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { ThermalStore.setBaseline(getApplication<Application>(), run) }
            reload()
        }
    }

    fun deleteAll() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { ThermalStore.clear(getApplication<Application>()) }
            selectedAt = 0L
            reload()
        }
    }

    companion object {
        private const val WARMUP_MS = 3_000L
        const val STOPPED = "Stopped. A run is kept only when it runs the full 15 minutes."
        const val LEFT_APP = "The test stopped because the app left the screen (or the screen turned " +
            "off). Android slows apps it can't see, so a run only counts with the app open the whole time."
    }
}
