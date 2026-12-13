package dev.montb.basiccalendar.ui

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Today
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.core.app.NotificationManagerCompat
import dev.montb.basiccalendar.BasicCalendarApp
import dev.montb.basiccalendar.alarm.EventScheduler
import dev.montb.basiccalendar.data.CalendarEvent
import dev.montb.basiccalendar.data.EventList
import dev.montb.basiccalendar.data.EventStore
import dev.montb.basiccalendar.data.RecentZonesStore
import dev.montb.basiccalendar.data.Repeat
import dev.montb.basiccalendar.util.Zones
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { BasicCalendarTheme { CalendarApp() } }
    }
}

/* ---------------------------------- app shell --------------------------------- */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CalendarApp() {
    val context = LocalContext.current
    val events = remember { mutableStateListOf<CalendarEvent>().apply { addAll(EventStore.getAll(context)) } }
    var month by remember { mutableStateOf(YearMonth.now()) }
    var selected by remember { mutableStateOf<LocalDate?>(null) }
    var editing by remember { mutableStateOf<CalendarEvent?>(null) }
    var showEditor by remember { mutableStateOf(false) }

    fun reload() { events.clear(); events.addAll(EventStore.getAll(context)) }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            permLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        // Self-heal: re-arm every reminder and snooze on open, in case the ROM force-stopped us
        // and Android dropped our pending alarms (they'd otherwise only return on reboot).
        withContext(Dispatchers.IO) { EventScheduler.rescheduleAll(context) }
        reload()
    }

    // What can stop a reminder ringing, or ringing usefully, re-checked on resume so a banner
    // clears once the user fixes it. Worst first: with notifications off the ringing reminder has
    // no Stop button or ring screen; with exact alarms refused (Android 12 lets the user revoke
    // them) nothing rings at all; without full-screen access it shows only as a notification.
    var notificationsOn by remember { mutableStateOf(alarmNotificationsAllowed(context)) }
    var exactAlarmsOn by remember { mutableStateOf(exactAlarmsAllowed(context)) }
    var fsiAllowed by remember { mutableStateOf(fullScreenIntentAllowed(context)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) {
                notificationsOn = alarmNotificationsAllowed(context)
                exactAlarmsOn = exactAlarmsAllowed(context)
                fsiAllowed = fullScreenIntentAllowed(context)
                reload()
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Calendar") }) },
        floatingActionButton = {
            FloatingActionButton(onClick = { editing = null; showEditor = true }) {
                Icon(Icons.Filled.Add, contentDescription = "Add event")
            }
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            when {
                !notificationsOn -> WarningBanner(
                    "Notifications are off",
                    "A reminder would still sound, but its Stop button and ring screen can't appear, " +
                        "so it can only be silenced by waiting 10 minutes. Tap to turn notifications on.",
                    onClick = { openNotificationSettings(context) }
                )
                !exactAlarmsOn -> WarningBanner(
                    "Reminders can't ring",
                    "The \"Alarms & reminders\" permission is off, so Android won't let any reminder " +
                        "ring at its time. Tap to allow it.",
                    onClick = { openExactAlarmSettings(context) }
                )
                !fsiAllowed -> WarningBanner(
                    "Full-screen alarms are off",
                    "Events will only show as a notification instead of taking over the screen. Tap to enable.",
                    onClick = { openFullScreenSettings(context) }
                )
            }
            if (events.isNotEmpty()) NextEventSummary(events)

            MonthHeader(
                month = month,
                onPrev = { month = month.minusMonths(1) },
                onNext = { month = month.plusMonths(1) },
                onToday = { month = YearMonth.now(); selected = LocalDate.now() }
            )
            MonthGrid(
                month = month,
                selected = selected,
                // Every event gets its dot: the switch says whether its reminder rings, not
                // whether the event is on that day.
                hasEvent = { date -> events.any { EventList.occursOn(it, date) } },
                onPick = { date -> selected = if (selected == date) null else date }
            )
            HorizontalDivider()
            EventListPanel(
                modifier = Modifier.weight(1f),
                events = events,
                selected = selected,
                onToggle = { ev, on ->
                    val updated = ev.copy(enabled = on)
                    EventStore.upsert(context, updated)
                    // Just switched on: if its reminder time has passed, ring at its start.
                    if (on) EventScheduler.schedule(context, updated, catchUp = true)
                    else EventScheduler.cancel(context, updated)
                    reload()
                },
                onClick = { ev -> editing = ev; showEditor = true },
                onDelete = { ev ->
                    EventScheduler.cancel(context, ev)
                    EventStore.delete(context, ev.id)
                    reload()
                }
            )
        }
    }

    if (showEditor) {
        EventEditorDialog(
            initial = editing,
            defaultDate = selected ?: LocalDate.now(),
            onDismiss = { showEditor = false },
            onSave = { saved ->
                EventStore.upsert(context, saved)
                // An edited event starts afresh: a snooze taken from its old settings would
                // otherwise still ring. A reminder time already passed rings at the start instead.
                EventScheduler.cancelSnooze(context, saved)
                if (saved.enabled) EventScheduler.schedule(context, saved, catchUp = true)
                else EventScheduler.cancel(context, saved)
                reload()
                showEditor = false
            }
        )
    }
}

/* --------------------------------- month grid --------------------------------- */

@Composable
private fun MonthHeader(month: YearMonth, onPrev: () -> Unit, onNext: () -> Unit, onToday: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onPrev) { Icon(Icons.Filled.ChevronLeft, contentDescription = "Previous month") }
        Text(
            month.format(DateTimeFormatter.ofPattern("MMMM yyyy")),
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f)
        )
        IconButton(onClick = onToday) { Icon(Icons.Filled.Today, contentDescription = "Jump to today") }
        IconButton(onClick = onNext) { Icon(Icons.Filled.ChevronRight, contentDescription = "Next month") }
    }
}

@Composable
private fun MonthGrid(
    month: YearMonth,
    selected: LocalDate?,
    hasEvent: (LocalDate) -> Boolean,
    onPick: (LocalDate) -> Unit
) {
    val firstDayOfWeek = WeekFields.of(Locale.getDefault()).firstDayOfWeek
    // Weekday header labels starting at the locale's first day.
    val weekdays = (0..6).map { firstDayOfWeek.plus(it.toLong()) }
    val today = LocalDate.now()

    val lead = ((month.atDay(1).dayOfWeek.value - firstDayOfWeek.value) + 7) % 7
    val daysInMonth = month.lengthOfMonth()
    val totalCells = ((lead + daysInMonth + 6) / 7) * 7

    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Row(Modifier.fillMaxWidth()) {
            weekdays.forEach { dow ->
                Text(
                    dow.getDisplayName(TextStyle.SHORT, Locale.getDefault()).take(3),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f).padding(vertical = 4.dp)
                )
            }
        }
        var cell = 0
        while (cell < totalCells) {
            Row(Modifier.fillMaxWidth()) {
                for (col in 0 until 7) {
                    val dayNum = cell - lead + 1
                    val date = if (dayNum in 1..daysInMonth) month.atDay(dayNum) else null
                    DayCell(
                        date = date,
                        isToday = date == today,
                        isSelected = date != null && date == selected,
                        hasEvent = date != null && hasEvent(date),
                        onClick = { date?.let(onPick) },
                        modifier = Modifier.weight(1f)
                    )
                    cell++
                }
            }
        }
    }
}

@Composable
private fun DayCell(
    date: LocalDate?,
    isToday: Boolean,
    isSelected: Boolean,
    hasEvent: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .height(44.dp)
            .padding(2.dp)
            .then(
                if (isSelected) Modifier.background(MaterialTheme.colorScheme.primaryContainer, CircleShape)
                else if (isToday) Modifier.border(1.dp, MaterialTheme.colorScheme.primary, CircleShape)
                else Modifier
            )
            .then(if (date != null) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center
    ) {
        if (date != null) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    date.dayOfMonth.toString(),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (isToday || isSelected) FontWeight.Bold else FontWeight.Normal,
                    color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurface
                )
                Box(
                    Modifier.size(5.dp).background(
                        if (hasEvent) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.Transparent,
                        CircleShape
                    )
                )
            }
        }
    }
}

/* ------------------------------ next-event banner ------------------------------ */

/**
 * What is coming up next, shown in your own time AND the event's time zone side by side, since
 * an event is set in its zone but rings in yours, and the two can fall on different days.
 */
@Composable
private fun NextEventSummary(events: List<CalendarEvent>) {
    val context = LocalContext.current
    val is24 = remember { DateFormat.is24HourFormat(context) }
    val on = EventList.enabledCount(events)
    val next = EventList.next(events)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        if (next == null) {
            Text(
                if (on == 0) "No events are on" else "Nothing coming up",
                style = MaterialTheme.typography.titleMedium,
                color = muted
            )
        } else {
            val (event, start) = next
            Text("Next event", style = MaterialTheme.typography.labelMedium, color = muted)
            ZoneTimes(start, event.zoneId, is24, showDate = true)
            val reminder = when {
                !event.notify -> "No reminder"
                else -> "Reminder " + leadSummary(event.leadMinutes).replaceFirstChar { it.lowercase() }
            }
            Text(
                "${event.label.ifBlank { "Event" }}  ·  $reminder",
                style = MaterialTheme.typography.bodySmall,
                color = muted,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        Text("$on of ${events.size} on", style = MaterialTheme.typography.bodySmall, color = muted)
    }
}

/**
 * One instant shown in the phone's zone and, when it differs, the event's own zone, side by side.
 * The phone's column comes first because that is when it actually rings for you.
 */
@Composable
private fun ZoneTimes(at: Instant, targetZoneId: String, is24: Boolean, showDate: Boolean) {
    val phone = ZoneId.systemDefault()
    val target = runCatching { ZoneId.of(targetZoneId) }.getOrNull()
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        ZoneTimeColumn(at.atZone(phone), "${Zones.cityLabel(phone.id)} (your time)", is24, showDate, Modifier.weight(1f))
        if (target != null && target.id != phone.id) {
            ZoneTimeColumn(at.atZone(target), Zones.cityLabel(target.id), is24, showDate, Modifier.weight(1f))
        }
    }
}

@Composable
private fun ZoneTimeColumn(zoned: ZonedDateTime, caption: String, is24: Boolean, showDate: Boolean, modifier: Modifier) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    // Each column names its own day: 9 PM Thursday in Chicago is 10 AM Friday in Shanghai.
    val dayPattern = when {
        !showDate -> "EEE"
        zoned.year == LocalDate.now(zoned.zone).year -> "EEE, MMM d"
        else -> "EEE, MMM d yyyy"
    }
    Column(modifier) {
        Text(
            zoned.format(DateTimeFormatter.ofPattern(if (is24) "HH:mm" else "h:mm a")),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.primary
        )
        Text(zoned.format(DateTimeFormatter.ofPattern(dayPattern)), style = MaterialTheme.typography.bodySmall, color = muted)
        Text(caption, style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/* ---------------------------------- event list -------------------------------- */

@Composable
private fun EventListPanel(
    modifier: Modifier = Modifier,
    events: List<CalendarEvent>,
    selected: LocalDate?,
    onToggle: (CalendarEvent, Boolean) -> Unit,
    onClick: (CalendarEvent) -> Unit,
    onDelete: (CalendarEvent) -> Unit
) {
    // Calendar order in both views: by when each event happens, not when its reminder rings or
    // whether it is switched on (see EventList for why the old reminder-time order misled).
    val shown: List<CalendarEvent> =
        if (selected != null) EventList.onDay(events, selected) else EventList.upcoming(events)
    val header = if (selected != null)
        "Events on ${selected.format(DateTimeFormatter.ofPattern("EEE, MMM d"))}"
    else "Upcoming"

    Column(modifier.fillMaxWidth()) {
        Text(
            header,
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp)
        )
        if (shown.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text(
                    if (selected != null) "No events on this day.\nTap + to add one."
                    else "No events yet.\nTap + to add a date-and-time-zone event.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(bottom = 88.dp)
            ) {
                items(shown, key = { it.id }) { ev ->
                    EventRow(
                        ev,
                        // The occurrence this row stands for: the picked day, or the next one.
                        date = selected ?: EventList.displayDate(ev),
                        onToggle = { onToggle(ev, it) }, onClick = { onClick(ev) }, onDelete = { onDelete(ev) }
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun EventRow(
    event: CalendarEvent,
    date: LocalDate?,
    onToggle: (Boolean) -> Unit,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    val context = LocalContext.current
    val is24 = remember { DateFormat.is24HourFormat(context) }
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            // The occurrence's date, not the stored start date: a weekly event begun in January
            // should read as next Monday, or a correctly ordered list would look shuffled.
            Text(
                date?.format(DateTimeFormatter.ofPattern("EEE, MMM d yyyy")) ?: "Invalid date",
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                "%02d:%02d  ·  %s  ·  %s".format(
                    event.hour, event.minute, Zones.label(event.zoneId), Zones.offsetLabel(event.zoneId)
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            date?.let { d ->
                localTimeHint(d, event.hour, event.minute, event.zoneId, is24)?.let { hint ->
                    Text(
                        hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
            val sub = buildString {
                append(repeatSummary(event.repeat))
                when {
                    !event.notify -> append("  ·  No reminder")
                    event.leadMinutes > 0 -> append("  ·  ${leadSummary(event.leadMinutes)}")
                }
                if (event.label.isNotBlank()) append("  ·  ${event.label}")
            }
            Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, contentDescription = "Delete") }
        Switch(checked = event.enabled, onCheckedChange = onToggle)
    }
}

private fun repeatSummary(repeat: Repeat): String = when (repeat) {
    Repeat.NONE -> "Once"
    Repeat.WEEKLY -> "Weekly"
    Repeat.MONTHLY -> "Monthly"
    Repeat.YEARLY -> "Yearly"
}

/**
 * When [zoneId] differs from the phone's own zone, the SAME instant rendered in the device's
 * local time, e.g. "7:00 PM, Thu Aug 27 your time (Chicago)". This is the moment the alarm
 * actually rings where you are, so a "09:00 in Tokyo" event can't be mistaken for 9am local.
 * Returns null when both zones resolve to the same wall-clock time (nothing to clarify).
 */
private fun localTimeHint(date: LocalDate, hour: Int, minute: Int, zoneId: String, is24: Boolean): String? {
    val zone = runCatching { ZoneId.of(zoneId) }.getOrNull() ?: return null
    val eventLdt = runCatching { date.atTime(hour, minute) }.getOrNull() ?: return null
    val deviceZone = ZoneId.systemDefault()
    val localLdt = eventLdt.atZone(zone).withZoneSameInstant(deviceZone).toLocalDateTime()
    if (localLdt == eventLdt) return null
    val pattern = if (is24) "HH:mm, EEE MMM d" else "h:mm a, EEE MMM d"
    return "${localLdt.format(DateTimeFormatter.ofPattern(pattern))} your time (${Zones.cityLabel(deviceZone.id)})"
}

/* ----------------------------------- editor ----------------------------------- */

/** Label for the reminder lead-time chips in the editor. */
private fun leadSummary(minutes: Int): String = when (minutes) {
    0 -> "At event time"
    60 -> "1 hour before"
    else -> "$minutes min before"
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun EventEditorDialog(
    initial: CalendarEvent?,
    defaultDate: LocalDate,
    onDismiss: () -> Unit,
    onSave: (CalendarEvent) -> Unit
) {
    val context = LocalContext.current
    val is24 = DateFormat.is24HourFormat(context)
    val startDate = initial?.anchorDate ?: defaultDate
    val timeState = rememberTimePickerState(
        initialHour = initial?.hour ?: 8,
        initialMinute = initial?.minute ?: 0,
        is24Hour = is24
    )
    var date by remember { mutableStateOf(startDate) }
    var zoneId by remember { mutableStateOf(initial?.zoneId ?: Zones.device()) }
    var repeat by remember { mutableStateOf(initial?.repeat ?: Repeat.NONE) }
    var leadMinutes by remember { mutableStateOf(initial?.leadMinutes ?: 0) }
    var notify by remember { mutableStateOf(initial?.notify ?: true) }
    var label by remember { mutableStateOf(initial?.label ?: "") }
    var soundUri by remember { mutableStateOf(initial?.soundUri) }
    var pickingZone by remember { mutableStateOf(false) }
    var pickingDate by remember { mutableStateOf(false) }

    val ringtoneLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            @Suppress("DEPRECATION")
            val picked = result.data?.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
            soundUri = picked?.toString()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "New event" else "Edit event") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text("Date", style = MaterialTheme.typography.labelMedium)
                PickerRow(date.format(DateTimeFormatter.ofPattern("EEE, MMM d yyyy"))) { pickingDate = true }

                Spacer(Modifier.height(8.dp))
                Text("Time", style = MaterialTheme.typography.labelMedium)
                TimeInput(state = timeState)

                Text("Time zone", style = MaterialTheme.typography.labelMedium)
                PickerRow("${Zones.label(zoneId)}  (${Zones.offsetLabel(zoneId)})") { pickingZone = true }
                // Live "your local time" conversion, so a foreign-zone event can't be mistaken
                // for local time. Recomputes as the date, time, or zone changes.
                localTimeHint(date, timeState.hour, timeState.minute, zoneId, is24)?.let { hint ->
                    Text(
                        "Rings $hint",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 4.dp, top = 2.dp)
                    )
                }

                Spacer(Modifier.height(8.dp))
                Text("Repeat", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Repeat.entries.forEach { r ->
                        FilterChip(
                            selected = repeat == r,
                            onClick = { repeat = r },
                            label = { Text(repeatSummary(r)) }
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))
                Text("Remind", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // "None" makes it a silent calendar entry (no alarm / notification).
                    FilterChip(
                        selected = !notify,
                        onClick = { notify = false },
                        label = { Text("None") }
                    )
                    listOf(0, 30, 60).forEach { m ->
                        FilterChip(
                            selected = notify && leadMinutes == m,
                            onClick = { notify = true; leadMinutes = m },
                            label = { Text(leadSummary(m)) }
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))
                Text("Sound", style = MaterialTheme.typography.labelMedium)
                PickerRow(ringtoneTitle(context, soundUri)) {
                    ringtoneLauncher.launch(
                        Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
                            putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
                            putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Event sound")
                            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                            putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, soundUri?.let { Uri.parse(it) })
                        }
                    )
                }

                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Label (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                )
            }
        },
        confirmButton = {
            Button(onClick = {
                onSave(
                    (initial ?: CalendarEvent(year = 0, month = 1, day = 1, hour = 0, minute = 0, zoneId = zoneId))
                        .copy(
                            year = date.year,
                            month = date.monthValue,
                            day = date.dayOfMonth,
                            hour = timeState.hour,
                            minute = timeState.minute,
                            zoneId = zoneId,
                            label = label.trim(),
                            repeat = repeat,
                            leadMinutes = leadMinutes,
                            notify = notify,
                            enabled = true,
                            soundUri = soundUri
                        )
                )
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )

    if (pickingDate) {
        val dpState = rememberDatePickerState(
            initialSelectedDateMillis = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        )
        DatePickerDialog(
            onDismissRequest = { pickingDate = false },
            confirmButton = {
                TextButton(onClick = {
                    dpState.selectedDateMillis?.let { millis ->
                        date = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
                    }
                    pickingDate = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { pickingDate = false }) { Text("Cancel") } }
        ) { DatePicker(state = dpState) }
    }

    if (pickingZone) {
        ZonePickerDialog(
            onPick = { zoneId = it; pickingZone = false },
            onDismiss = { pickingZone = false }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PickerRow(text: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
    ) {
        Text(text, modifier = Modifier.padding(12.dp))
    }
}

/* -------------------------------- zone picker --------------------------------- */

@Composable
private fun ZonePickerDialog(onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    val recents = remember { RecentZonesStore.get(context) }
    val matches = remember(query) { Zones.all.filter { Zones.matches(it, query) } }

    fun pick(z: String) { RecentZonesStore.record(context, z); onPick(z) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Pick a time zone") },
        text = {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Search city or country") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 340.dp)) {
                    if (query.isBlank() && recents.isNotEmpty()) {
                        item { ZonePickerHeader("Recent") }
                        items(recents, key = { "recent_$it" }) { z -> ZonePickerRow(z) { pick(z) } }
                        item { ZonePickerHeader("All cities") }
                    }
                    items(matches, key = { it }) { z -> ZonePickerRow(z) { pick(z) } }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
private fun ZonePickerHeader(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 10.dp, bottom = 2.dp)
    )
}

@Composable
private fun ZonePickerRow(zoneId: String, onClick: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp)
    ) {
        Text(Zones.label(zoneId), style = MaterialTheme.typography.bodyLarge)
        Text(
            Zones.offsetLabel(zoneId),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    HorizontalDivider()
}

/* --------------------------------- helpers ------------------------------------ */

private fun ringtoneTitle(context: Context, uri: String?): String {
    val u = uri?.let { Uri.parse(it) }
        ?: RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_ALARM)
    return runCatching { RingtoneManager.getRingtone(context, u)?.getTitle(context) }.getOrNull()
        ?: "Default alarm"
}

private fun fullScreenIntentAllowed(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return true
    val nm = context.getSystemService(NotificationManager::class.java)
    return nm?.canUseFullScreenIntent() ?: true
}

private fun openFullScreenSettings(context: Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${context.packageName}"))
            )
        }
    }
}

/** Notifications allowed for the app AND its reminder channel (a channel can be off on its own). */
private fun alarmNotificationsAllowed(context: Context): Boolean {
    if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
    val channel = context.getSystemService(NotificationManager::class.java)
        ?.getNotificationChannel(BasicCalendarApp.CHANNEL_ALARM) ?: return true
    return channel.importance != NotificationManager.IMPORTANCE_NONE
}

private fun openNotificationSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        )
    }
}

/** Exact alarms permitted. Below Android 12 they always are; from 13 USE_EXACT_ALARM grants them
 *  for good; on 12 the user can switch "Alarms & reminders" off for the app. */
private fun exactAlarmsAllowed(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
    return context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() ?: true
}

private fun openExactAlarmSettings(context: Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}"))
            )
        }
    }
}

@Composable
private fun WarningBanner(title: String, text: String, onClick: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.fillMaxWidth().padding(12.dp).clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Text(
                text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
        }
    }
}
