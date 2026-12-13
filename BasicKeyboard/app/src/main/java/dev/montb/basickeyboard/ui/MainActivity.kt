package dev.montb.basickeyboard.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateUtils
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.montb.basickeyboard.ime.DeleteBurst
import dev.montb.basickeyboard.ime.DeleteLog
import dev.montb.basickeyboard.ime.KeyboardPrefs
import dev.montb.basickeyboard.ime.PasswordManagers

/**
 * Setup screen. A keyboard can't enable itself (Android security), so this walks the
 * user through the two steps: enable in settings, then pick it as the active keyboard.
 */
class MainActivity : ComponentActivity() {

    // Bumped every time this screen comes back to the front, so the deletion log re-reads what
    // the keyboard recorded while the user was typing elsewhere.
    private var resumes by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    SetupScreen(
                        onEnable = {
                            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
                        },
                        onChoose = {
                            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                                .showInputMethodPicker()
                        },
                        onLanguages = { openSubtypeSettings() },
                        logRefresh = resumes
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumes++
    }

    /**
     * Open the system screen that enables/disables this keyboard's input languages.
     *
     * Android declares six subtypes for us but only *implicitly* enables the ones matching the
     * device's system languages, so on a Chinese ROM you get English and Chinese and the rest stay
     * invisible to the system switcher and the input-method picker. Only the user can turn the
     * others on, and this is the screen that does it. Neither of the other two buttons reaches it:
     * ACTION_INPUT_METHOD_SETTINGS lists the installed keyboards, and showInputMethodPicker only
     * switches between languages already enabled.
     *
     * Not every ROM implements the subtype screen, so this falls back to the keyboard list.
     */
    private fun openSubtypeSettings() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val id = imm.inputMethodList.firstOrNull { it.packageName == packageName }?.id
        val subtypeScreen = Intent(Settings.ACTION_INPUT_METHOD_SUBTYPE_SETTINGS).apply {
            if (id != null) putExtra(Settings.EXTRA_INPUT_METHOD_ID, id)
        }
        try {
            startActivity(subtypeScreen)
        } catch (_: Throwable) {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
    }
}

@Composable
private fun SetupScreen(
    onEnable: () -> Unit,
    onChoose: () -> Unit,
    onLanguages: () -> Unit,
    logRefresh: Int
) {
    // Top-aligned, not centered: with verticalScroll, Arrangement.Center only behaves while
    // the content fits (the tall ROG screens). On a shorter screen (HTC 10) the content
    // overflows and centering pushes the lower options, square keys, grid, vibration, password
    // picker, off the bottom into space the scroll can't reach, so they look cut off / dead.
    // Top-aligning makes every option reachable by scrolling on any screen height.
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.Top,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Basic Keyboard", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            "Offline keyboard: English, Russian, Chinese pinyin, Japanese kana and Korean " +
                "Hangul, plus a number row, symbols and emoji. " +
                "No internet access, so nothing you type can leave the device.",
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(24.dp))
        Text("1. Turn the keyboard on:", style = MaterialTheme.typography.titleSmall)
        Button(onClick = onEnable, modifier = Modifier.padding(top = 8.dp)) {
            Text("Open keyboard settings")
        }
        Spacer(Modifier.height(20.dp))
        Text("2. Then select it as your keyboard:", style = MaterialTheme.typography.titleSmall)
        Button(onClick = onChoose, modifier = Modifier.padding(top = 8.dp)) {
            Text("Choose input method")
        }
        Spacer(Modifier.height(20.dp))
        Text("3. Optional, system language list:", style = MaterialTheme.typography.titleSmall)
        Text(
            "Android only offers the languages that match your phone's own system languages, so " +
                "the rest stay hidden from the system keyboard switcher. Turn them on here to " +
                "have them listed there too. The 🌐 globe key inside the keyboard always reaches " +
                "all of them either way, so this is only about the system's own switcher.",
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 2.dp)
        )
        Button(onClick = onLanguages, modifier = Modifier.padding(top = 8.dp)) {
            Text("Enable input languages")
        }
        Spacer(Modifier.height(24.dp))
        Text("Keyboard height:", style = MaterialTheme.typography.titleSmall)
        Text(
            "Pick what fits your typing. Applies next time the keyboard opens.",
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 2.dp)
        )
        Spacer(Modifier.height(8.dp))
        SizePicker()

        Spacer(Modifier.height(16.dp))
        NarrowModifiersToggle()

        Spacer(Modifier.height(16.dp))
        SquareKeysToggle()

        Spacer(Modifier.height(16.dp))
        CompactGridToggle()

        Spacer(Modifier.height(16.dp))
        VibrationToggle()

        PasswordManagerPicker()

        Spacer(Modifier.height(24.dp))
        DeleteLogSection(logRefresh)

        Spacer(Modifier.height(24.dp))
        Text(
            "Tip: long-press the ☺ key (the one hinted 🌐) to pick a language. " +
                "Long-press a letter for accents.",
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center
        )
        // Breathing room so the last option clears the bottom edge when scrolled fully down.
        Spacer(Modifier.height(24.dp))
    }
}

/**
 * The keyboard's record of its own large deletions (see DeleteLog). It answers "did the keyboard
 * delete my message?" with evidence: an entry at that moment says yes and how; none says no.
 */
@Composable
private fun DeleteLogSection(refresh: Int) {
    val context = LocalContext.current
    var entries by remember(refresh) { mutableStateOf(DeleteLog.entries(context)) }
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Text("Large deletions", style = MaterialTheme.typography.titleSmall)
        Text(
            "If text vanishes while you type, check here. The keyboard notes each time it deletes " +
                "${DeleteBurst.BULK_CHARS} or more characters in one go: when, in which app, how " +
                "many, and how. It never keeps the text itself. No entry at that moment means the " +
                "keyboard didn't delete it. Right after a large delete, the orange \"Restore " +
                "deleted text\" chip in the keyboard's top bar puts the text back.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        if (entries.isEmpty()) {
            Text("Nothing recorded.", style = MaterialTheme.typography.bodyMedium)
        } else {
            entries.forEach { e ->
                Text(
                    "${whenText(context, e.at)}  ·  ${appName(context, e.app)}",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    "${e.chars} characters: ${DeleteLog.how(e)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
            }
            Button(onClick = { DeleteLog.clear(context); entries = emptyList() }) {
                Text("Clear log")
            }
        }
    }
}

private fun whenText(context: Context, at: Long): String = DateUtils.formatDateTime(
    context, at,
    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH
)

/** The app's name where Android lets us look it up, else its package name (Android 11+ hides
 *  most other apps from a keyboard's setup screen, and the package still identifies it). */
private fun appName(context: Context, pkg: String): String = try {
    val pm = context.packageManager
    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
} catch (_: Exception) {
    pkg
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PasswordManagerPicker() {
    val context = LocalContext.current
    val installed = remember { PasswordManagers.installed(context) }
    if (installed.size < 2) return   // nothing to choose between
    var selected by remember { mutableStateOf(KeyboardPrefs.passwordManager(context)) }
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp)) {
        Text("Password key opens", style = MaterialTheme.typography.bodyMedium)
        Text(
            "More than one password manager is installed, pick which the 🔑 key opens.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = selected == null,
                onClick = { selected = null; KeyboardPrefs.setPasswordManager(context, null) },
                label = { Text("Auto") }
            )
            installed.forEach { pm ->
                FilterChip(
                    selected = selected == pm.pkg,
                    onClick = { selected = pm.pkg; KeyboardPrefs.setPasswordManager(context, pm.pkg) },
                    label = { Text(pm.label) }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SizePicker() {
    val context = LocalContext.current
    var selected by remember { mutableIntStateOf(KeyboardPrefs.rowHeightDp(context)) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        KeyboardPrefs.HEIGHT_OPTIONS.forEach { (dp, label) ->
            FilterChip(
                selected = selected == dp,
                onClick = {
                    selected = dp
                    KeyboardPrefs.setRowHeightDp(context, dp)
                },
                label = { Text("$label ($dp)") }
            )
        }
    }
}

@Composable
private fun NarrowModifiersToggle() {
    val context = LocalContext.current
    var narrow by remember { mutableStateOf(KeyboardPrefs.narrowModifiers(context)) }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Smaller Shift / Backspace / 123 keys", style = MaterialTheme.typography.bodyMedium)
            Text(
                "Makes the wide keys the same width as letters.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = narrow,
            onCheckedChange = {
                narrow = it
                KeyboardPrefs.setNarrowModifiers(context, it)
            }
        )
    }
}

@Composable
private fun SquareKeysToggle() {
    val context = LocalContext.current
    var square by remember { mutableStateOf(KeyboardPrefs.squareKeys(context)) }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Square keys (HTC style)", style = MaterialTheme.typography.bodyMedium)
            Text(
                "Less rounded, slightly smaller keys instead of the big bubbly look.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = square,
            onCheckedChange = {
                square = it
                KeyboardPrefs.setSquareKeys(context, it)
            }
        )
    }
}

@Composable
private fun CompactGridToggle() {
    val context = LocalContext.current
    var compact by remember { mutableStateOf(KeyboardPrefs.compactGrid(context)) }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Simple Keyboard layout", style = MaterialTheme.typography.bodyMedium)
            Text(
                "Remove the gaps between keys and center each row, like the F-Droid Simple Keyboard.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = compact,
            onCheckedChange = {
                compact = it
                KeyboardPrefs.setCompactGrid(context, it)
            }
        )
    }
}

@Composable
private fun VibrationToggle() {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(KeyboardPrefs.vibrationEnabled(context)) }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Vibrate on keypress", style = MaterialTheme.typography.bodyMedium)
            Text(
                "Haptic feedback when you tap a key. Turn off to type silently.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = enabled,
            onCheckedChange = {
                enabled = it
                KeyboardPrefs.setVibrationEnabled(context, it)
            }
        )
    }
}
