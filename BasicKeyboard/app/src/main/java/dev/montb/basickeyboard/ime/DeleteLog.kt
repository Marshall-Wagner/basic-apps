package dev.montb.basickeyboard.ime

import android.content.Context

/**
 * A record of the keyboard's own BULK deletions, shown on the setup screen.
 *
 * It exists to answer one question with evidence instead of a guess: when a message vanishes, did
 * the keyboard delete it? An entry at that moment says yes, and how; no entry clears the keyboard
 * and points at the app. It records when, in which app (package name), how many characters, and
 * how they went. It NEVER records the deleted text itself. App-private storage only, and this app
 * has no internet permission, so it cannot leave the device.
 */
object DeleteLog {

    data class Entry(
        val at: Long,
        val app: String,
        val chars: Int,
        val singles: Int,
        val words: Int,
        val selections: Int
    )

    private const val FILE = "delete_log"
    private const val KEY = "entries"
    private const val MAX = 50

    fun add(context: Context, entry: Entry) {
        save(context, (listOf(entry) + entries(context)).take(MAX))
    }

    /** Newest first. */
    fun entries(context: Context): List<Entry> =
        decode(prefs(context).getString(KEY, null))

    fun clear(context: Context) {
        prefs(context).edit().remove(KEY).apply()
    }

    /**
     * How the text went, in plain words. Word deletes only ever come from a HELD backspace, so
     * their presence is the tell-tale for a runaway or resting-touch hold.
     */
    fun how(entry: Entry): String = buildList {
        if (entry.words > 0) add("held backspace, ${entry.words} whole-word deletes")
        if (entry.singles > 0) add("${entry.singles} single-character deletes")
        if (entry.selections > 0) add("a selection deleted")
    }.joinToString(", ").ifEmpty { "unknown" }

    internal fun encode(entries: List<Entry>): String =
        entries.joinToString("\n") {
            listOf(it.at, it.app, it.chars, it.singles, it.words, it.selections).joinToString("\t")
        }

    /** Tolerant of damage: a line that does not parse is skipped rather than losing the log. */
    internal fun decode(raw: String?): List<Entry> =
        raw.orEmpty().lineSequence().mapNotNull { line ->
            val p = line.split('\t')
            if (p.size != 6) return@mapNotNull null
            runCatching {
                Entry(p[0].toLong(), p[1], p[2].toInt(), p[3].toInt(), p[4].toInt(), p[5].toInt())
            }.getOrNull()
        }.toList()

    private fun save(context: Context, entries: List<Entry>) {
        prefs(context).edit().putString(KEY, encode(entries)).apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}
