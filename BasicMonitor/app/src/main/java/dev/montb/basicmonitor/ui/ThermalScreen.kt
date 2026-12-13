package dev.montb.basicmonitor.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.montb.basicmonitor.thermal.ThermalModel
import dev.montb.basicmonitor.thermal.ThermalReference
import dev.montb.basicmonitor.thermal.ThermalRun
import dev.montb.basicmonitor.thermal.ThermalSensors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

/**
 * The thermal test: a 15-minute full CPU load that measures how much of its top speed the phone
 * keeps, compared with the phone's own first run (its baseline) and with what reviewers measured on
 * new phones of the same model.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThermalScreen(vm: ThermalViewModel, onBack: () -> Unit) {
    var confirmStop by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    fun goBack() {
        if (vm.running) confirmStop = true else onBack()
    }
    BackHandler { goBack() }

    // Keep the screen on while a test runs: the screen turning off would stop it.
    val view = LocalView.current
    val running = vm.running
    DisposableEffect(running) {
        view.keepScreenOn = running
        onDispose { view.keepScreenOn = false }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Thermal test") },
                navigationIcon = {
                    IconButton(onClick = { goBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val live = vm.live
            val shown = vm.shown
            val baseline = vm.baseline
            if (live != null) {
                LiveCard(live, baseline, onStop = { confirmStop = true })
            } else {
                StartCard(vm.message, onStart = vm::start)
                if (shown != null) ResultCard(shown, baseline, onMakeBaseline = { vm.makeBaseline(shown) })
            }
            ModelCard(shown.takeIf { live == null })
            NormalCard()
            OtherPhonesCard()
            if (live == null && vm.runs.isNotEmpty()) {
                HistoryCard(vm.runs, vm.baselineAt, shown?.at, onSelect = { vm.selectedAt = it.at }) {
                    confirmDelete = true
                }
            }
        }
    }

    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text("Stop the test?") },
            text = { Text("A run is kept only when it runs the full 15 minutes.") },
            confirmButton = {
                TextButton(onClick = { confirmStop = false; vm.stop(ThermalViewModel.STOPPED) }) { Text("Stop") }
            },
            dismissButton = { TextButton(onClick = { confirmStop = false }) { Text("Keep going") } }
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete all runs?") },
            text = { Text("This also removes the baseline. The next fair run becomes the new one.") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; vm.deleteAll() }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
private fun Body(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium)

@Composable
private fun Small(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Heading(text: String) = Text(text, style = MaterialTheme.typography.titleSmall)

@Composable
private fun Check(ok: Boolean, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (ok) Icons.Filled.CheckCircle else Icons.Filled.Warning,
            contentDescription = if (ok) "Ready" else "Not ready",
            tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(8.dp))
        Body(label)
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun StartCard(message: String?, onStart: () -> Unit) {
    val context = LocalContext.current
    var battery by remember { mutableStateOf<ThermalSensors.Battery?>(null) }
    // Live start checks, only while the app is on screen.
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                battery = withContext(Dispatchers.IO) { ThermalSensors.battery(context) }
                delay(2000)
            }
        }
    }
    Section("MEASURE HOW WELL THIS PHONE KEEPS COOL") {
        Body(
            "Runs every core flat out for 15 minutes, like the CPU Throttling Test app phone reviewers " +
                "use, and measures how much of its top speed the phone keeps as it heats up. Cooling that " +
                "has worn (dried thermal paste or pads) makes a phone slow down sooner and further than it " +
                "did when new. Your first fair run becomes this phone's baseline; later runs are compared with it."
        )
        val b = battery
        val ok = b != null && ThermalModel.conditionsOk(b.charging, b.pct, b.tempC)
        if (b != null) {
            Check(!b.charging, if (b.charging) "Unplug the charger" else "Not charging")
            Check(
                b.pct >= ThermalModel.MIN_START_BATTERY_PCT,
                "Battery at least ${ThermalModel.MIN_START_BATTERY_PCT}% (now ${b.pct}%)"
            )
            val t = b.tempC
            Check(
                t == null || t <= ThermalModel.MAX_START_BATTERY_C,
                if (t == null) "Battery temperature not reported"
                else "Battery %.0f °C or cooler (now %.1f °C)".format(ThermalModel.MAX_START_BATTERY_C, t)
            )
        }
        Small(
            "Each time, also: take it out of its case, use a room around 20 to 25 °C, close other apps, keep " +
                "the same performance mode (on ROG phones, the same X Mode setting), let the phone rest for 15 " +
                "minutes first, and leave it lying flat on a table. Leaving the app or turning the screen off " +
                "stops the test."
        )
        message?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
        Button(onClick = onStart, modifier = Modifier.fillMaxWidth()) { Text("Start 15-minute test") }
        if (b != null && !ok) {
            Small("You can run it now, but it won't count as a fair run or become the baseline on its own.")
        }
    }
}

@Composable
private fun LiveCard(live: ThermalViewModel.Live, baseline: ThermalRun?, onStop: () -> Unit) {
    Section("TEST RUNNING") {
        Text(
            "${ThermalModel.clock(ThermalModel.SECONDS - live.elapsedSec)} left",
            style = MaterialTheme.typography.headlineMedium
        )
        LinearProgressIndicator(
            progress = { live.elapsedSec / ThermalModel.SECONDS.toFloat() },
            modifier = Modifier.fillMaxWidth()
        )
        SpeedChart(live.windows, baseline?.windows?.takeIf { it.isNotEmpty() })
        val best = live.windows.maxOrNull()
        val last = live.windows.lastOrNull()
        Body(
            if (best != null && last != null && best > 0) "Speed now: ${(last / best * 100).toInt()}% of its best so far"
            else "Measuring the first 10 seconds…"
        )
        live.batteryC?.let { Body("Battery: %.1f °C".format(it)) }
        if (live.status >= 0) Body("Android: ${ThermalSensors.statusText(live.status)}")
        live.headroom?.let { Body("Thermal headroom used: ${(it * 100).roundToInt()}% (100% = severe throttling)") }
        sensors(live.cpuC, live.gpuC)?.let { Body(it) }
        Small("Keep the app open and the phone on a table. Leaving the app or turning the screen off stops the test.")
        OutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth()) { Text("Stop test") }
    }
}

@Composable
private fun ResultCard(run: ThermalRun, baseline: ThermalRun?, onMakeBaseline: () -> Unit) {
    val verdict = ThermalModel.compare(run, baseline)
    Section("RESULT  ·  ${date(run.at)}") {
        Text(verdict.headline, style = MaterialTheme.typography.bodyLarge)
        verdict.notes.forEach { Small("•  $it") }
        if (run.windows.isNotEmpty()) {
            SpeedChart(run.windows, baseline?.takeIf { it.at != run.at }?.windows?.takeIf { it.isNotEmpty() })
        }
        HorizontalDivider()
        Stat("Average speed kept", "${run.avgPct}% of peak")
        Stat("Lowest", "${run.keptPct}% of peak")
        Stat(
            "Started slowing",
            if (run.slowAfterSec < 0) "never fell below 90%" else "after ${ThermalModel.clock(run.slowAfterSec)}"
        )
        Stat("Peak", "%.0f million steps/s".format(run.peak))
        Stat("Battery", tempRange(run.batteryStartC, run.batteryEndC))
        run.chipMaxC?.let { Stat("Hottest CPU sensor", "%.0f °C".format(it)) }
        run.gpuMaxC?.let { Stat("Hottest GPU sensor", "%.0f °C".format(it)) }
        if (run.maxThermalStatus >= 0) Stat("Android at its worst", ThermalSensors.statusText(run.maxThermalStatus))
        Small("Peak is in this app's own unit, so compare it only with this phone's other runs.")
        if (baseline?.at != run.at) {
            TextButton(onClick = onMakeBaseline) { Text("Make this run the baseline") }
        }
    }
}

@Composable
private fun ModelCard(run: ThermalRun?) {
    val model = Build.MODEL
    val ref = ThermalReference.referenceFor(model)
    Section("THIS MODEL WHEN NEW") {
        if (ref == null) {
            Body(
                "No reviewer figures for this model ($model) are built into the app. Your own baseline is the " +
                    "comparison that counts; \"Other phones when new\" below shows the range for some " +
                    "well-known phones."
            )
            return@Section
        }
        Heading("${ref.name}  ·  ${ref.chip}")
        Body("Speed: ${ref.summary}")
        Body("Outside temperature: ${ref.temps ?: "no published figures found for this model."}")
        if (ref.lowPct == null) {
            Body("No percentage was published for this model, so your own baseline is the comparison that counts.")
        } else if (run != null) {
            Body(ThermalReference.against(run, ref))
        }
        Small("Sources: ${ref.sources}. Reviewers' tests differ in room, mode and software, so these are rough.")
    }
}

@Composable
private fun NormalCard() {
    val readable by produceState<Boolean?>(null) {
        value = withContext(Dispatchers.IO) { ThermalSensors.chipZones.isNotEmpty() }
    }
    Section("WHAT'S NORMAL FOR A NEW PHONE") {
        Heading("Battery (what this app reads)")
        Body(
            "At rest, from room temperature to about 10 °C above it: roughly 25 to 35 °C. During this test it " +
                "climbs, and ending somewhere around 38 to 45 °C is ordinary. Phones cut back their own speed " +
                "and charging before the battery gets much hotter, and a battery kept above about 40 °C for " +
                "long periods wears out faster."
        )
        Heading("Outside of the phone (what reviewers measure)")
        Body(
            "New flagships under a long full load, in a room around 21 °C, peaked at about 42 to 46 °C on the " +
                "outside: Galaxy S24 Ultra 45.8 °C, Galaxy S25 Ultra 43.5 °C, Pixel 9 Pro 42.8 °C, Pixel 10 " +
                "Pro 42 °C (Notebookcheck), and about 23 to 29 °C idle. Some stay far cooler because they slow " +
                "down sooner instead (Galaxy S23 Ultra: 31.1 °C). Phone makers hold the outside near these " +
                "figures on purpose, and that limit, more than the chip itself, is usually what makes a phone " +
                "slow down."
        )
        Heading("The chip (CPU and GPU sensors)")
        Body(
            "Under full load, chip sensors commonly read 70 to 90 °C, and the chip protects itself well before " +
                "harm, so a hot chip reading on its own isn't a fault. " + when (readable) {
                true -> "This phone lets apps read them, so the test records the hottest reading."
                false -> "This phone doesn't let apps read them (most don't without root), so the test goes " +
                    "by speed and the battery."
                null -> ""
            }
        )
        Heading("What worn cooling looks like")
        Body("•  It keeps less of its speed than at its own baseline, in the same conditions, run after run.")
        Body("•  It starts slowing down sooner than it did.")
        Body("•  It slows down more without the battery getting any warmer: the heat is stuck at the chip.")
        Small(
            "Rule out the everyday causes first: a case, a warm room, an app running in the background, a " +
                "different performance mode or a system update explains most changes."
        )
    }
}

@Composable
private fun OtherPhonesCard() {
    var open by rememberSaveable { mutableStateOf(false) }
    Section("OTHER PHONES WHEN NEW") {
        Small(
            "What reviewers measured on new phones, for a sense of the range: speed kept after about 15 " +
                "minutes of full load, and the hottest spot on the outside."
        )
        if (open) {
            ThermalReference.ALL.forEach { r ->
                Column {
                    Heading("${r.name}  ·  ${r.chip}")
                    Body("Speed: ${ThermalReference.rangeText(r)}")
                    Small(r.temps ?: "No outside temperatures found for this model.")
                }
            }
        }
        TextButton(onClick = { open = !open }) {
            Text(if (open) "Hide" else "Show ${ThermalReference.ALL.size} phones")
        }
    }
}

@Composable
private fun HistoryCard(
    runs: List<ThermalRun>,
    baselineAt: Long,
    shownAt: Long?,
    onSelect: (ThermalRun) -> Unit,
    onDeleteAll: () -> Unit
) {
    Section("PAST RUNS") {
        runs.forEach { r ->
            val shown = r.at == shownAt
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelect(r) }
                    .padding(vertical = 4.dp)
            ) {
                Text(
                    date(r.at) + (if (r.at == baselineAt) "  ·  baseline" else ""),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (shown) FontWeight.Bold else FontWeight.Normal
                )
                Small(
                    "average ${r.avgPct}%  ·  lowest ${r.keptPct}%  ·  battery ${tempRange(r.batteryStartC, r.batteryEndC)}" +
                        (if (r.conditionsOk) "" else "  ·  not a fair start")
                )
            }
        }
        TextButton(onClick = onDeleteAll) { Text("Delete all runs") }
    }
}

/**
 * Speed in each 10-second window over the run, with the baseline run dashed behind it. Both are
 * drawn against the best window of either, so a run that is slower all the way through shows lower.
 */
@Composable
private fun SpeedChart(windows: List<Double>, baseline: List<Double>?) {
    val line = MaterialTheme.colorScheme.primary
    val reference = MaterialTheme.colorScheme.onSurfaceVariant
    val grid = MaterialTheme.colorScheme.outlineVariant
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val measurer = rememberTextMeasurer()
    val total = maxOf(ThermalModel.WINDOWS, windows.size, baseline?.size ?: 0)
    val top = maxOf(windows.maxOrNull() ?: 0.0, baseline?.maxOrNull() ?: 0.0)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (baseline != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LegendSwatch(line, dashed = false)
                Spacer(Modifier.width(6.dp))
                Text("This run", style = labelStyle)
                Spacer(Modifier.width(16.dp))
                LegendSwatch(reference, dashed = true)
                Spacer(Modifier.width(6.dp))
                Text("Baseline", style = labelStyle)
            }
        }
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(140.dp)
                .semantics { contentDescription = "Chart of speed through the test" }
        ) {
            val axis = AXIS_WIDTH.toPx()
            val plotW = size.width - axis
            val plotH = size.height
            for (p in intArrayOf(100, 50, 0)) {
                val y = plotH * (1f - p / 100f)
                drawLine(grid, Offset(axis, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
                val text = measurer.measure(AnnotatedString("$p%"), style = labelStyle)
                val ty = (y - text.size.height / 2f).coerceIn(0f, plotH - text.size.height)
                drawText(text, topLeft = Offset(0f, ty))
            }
            if (top <= 0.0) return@Canvas
            fun series(values: List<Double>, color: Color, dashed: Boolean) {
                if (values.isEmpty()) return
                fun pt(i: Int) = Offset(axis + plotW * (i + 0.5f) / total, plotH * (1f - (values[i] / top).toFloat()))
                if (values.size == 1) {
                    drawCircle(color, radius = 3.dp.toPx(), center = pt(0))
                    return
                }
                val path = Path().apply {
                    moveTo(pt(0).x, pt(0).y)
                    for (i in 1 until values.size) lineTo(pt(i).x, pt(i).y)
                }
                drawPath(
                    path, color,
                    style = Stroke(
                        width = 2.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                        pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())) else null
                    )
                )
            }
            baseline?.let { series(it, reference, dashed = true) }
            series(windows, line, dashed = false)
        }
        Row(modifier = Modifier
            .fillMaxWidth()
            .padding(start = AXIS_WIDTH)) {
            Text("0 min", style = labelStyle)
            Spacer(Modifier.weight(1f))
            Text("15 min", style = labelStyle)
        }
        Text(
            "Speed in each 10 seconds, as a share of the best 10 seconds" + (if (baseline != null) " of either run" else ""),
            style = labelStyle
        )
    }
}

@Composable
private fun LegendSwatch(color: Color, dashed: Boolean) {
    Canvas(Modifier.size(width = 18.dp, height = 8.dp)) {
        drawLine(
            color,
            Offset(0f, size.height / 2),
            Offset(size.width, size.height / 2),
            strokeWidth = 2.dp.toPx(),
            cap = StrokeCap.Round,
            pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())) else null
        )
    }
}

private val AXIS_WIDTH = 34.dp

private fun sensors(cpu: Float?, gpu: Float?): String? =
    listOfNotNull(cpu?.let { "CPU sensor %.0f °C".format(it) }, gpu?.let { "GPU sensor %.0f °C".format(it) })
        .joinToString("  ·  ")
        .ifEmpty { null }

private fun tempRange(start: Float?, end: Float?): String =
    if (start == null || end == null) "not reported" else "%.1f → %.1f °C".format(start, end)

private fun date(at: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(at))
