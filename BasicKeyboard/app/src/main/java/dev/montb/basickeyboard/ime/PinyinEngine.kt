package dev.montb.basickeyboard.ime

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.PriorityQueue

/**
 * Minimal, fully offline pinyin -> Hanzi conversion.
 *
 * Pinyin input is (unlike Japanese kana-to-kanji) essentially dictionary lookup: the typed
 * letters ARE the key, so we store the dictionary keyed by the concatenated toneless syllables
 * ("nihao" -> 你好) and look the raw input up directly. No grammar or morphology needed.
 *
 * The dictionary is a plain asset, `assets/pinyin_dict.txt`, one entry per line:
 *
 *     pinyin<TAB>word<TAB>frequency
 *
 * with `#` comments and blank lines ignored. Higher frequency ranks first. See
 * tools/make_pinyin_dict.py for how the shipped file is built.
 * By convention ü is written "v" (as every Chinese IME accepts), e.g. 女 = "nv".
 *
 * The parse/lookup functions are pure and `internal` so they can be unit-tested off-device;
 * only [ensureLoaded] touches Android.
 */
object PinyinEngine {

    const val ASSET = "pinyin_dict.txt"

    /** One hit: [word] is the Hanzi, [keyLen] how many typed letters it consumed (so the
     *  caller can commit it and keep the leftover pinyin composing). */
    data class Candidate(val word: String, val keyLen: Int)

    internal data class Entry(val word: String, val freq: Int)

    /** The loaded dictionary: key -> entries (most frequent first), plus the keys in sorted
     *  order so prefix prediction is a binary-search range. Swapped in whole, once, so a reader
     *  on the main thread never sees a half-built one. */
    private class Data(val dict: Map<String, List<Entry>>, val keys: List<String>)

    @Volatile private var data = Data(emptyMap(), emptyList())
    @Volatile private var state = State.NOT_LOADED

    private enum class State { NOT_LOADED, LOADING, LOADED }

    private val WHITESPACE = Regex("\\s+")

    /**
     * Read the dictionary asset once, on a background thread: the shipped file has 65k entries,
     * and parsing it on the keyboard's thread froze the keys on the first switch to Chinese.
     * Called the first time Chinese is selected (or the keyboard starts in Chinese), so an
     * English-only session never pays for it. [onLoaded] runs on the main thread when it is ready,
     * so letters typed meanwhile can get their candidates. A failure leaves an empty dictionary.
     */
    fun ensureLoaded(context: Context, onLoaded: (() -> Unit)? = null) {
        if (state != State.NOT_LOADED) return
        state = State.LOADING
        val app = context.applicationContext
        Thread {
            val dict = runCatching {
                app.assets.open(ASSET).bufferedReader().useLines { parse(it) }
            }.getOrDefault(emptyMap())
            data = Data(dict, dict.keys.sorted())
            state = State.LOADED
            if (onLoaded != null) Handler(Looper.getMainLooper()).post(onLoaded)
        }.apply { name = "pinyin-dict"; isDaemon = true }.start()
    }

    /** True when a dictionary actually loaded, so the UI can say so instead of looking broken. */
    fun hasDictionary(): Boolean = data.dict.isNotEmpty()

    /** Still reading the dictionary: the UI says so rather than "no dictionary". */
    fun isLoading(): Boolean = state == State.LOADING

    /** Candidates for the pinyin typed so far, best first. */
    fun candidates(input: String, limit: Int = 40): List<Candidate> {
        val d = data
        return lookup(d.dict, d.keys, input, limit)
    }

    internal fun parse(lines: Sequence<String>): Map<String, List<Entry>> {
        val acc = HashMap<String, MutableList<Entry>>()
        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            // Split on any whitespace run: neither pinyin nor Hanzi contain spaces, so this
            // accepts tab- or space-separated files without the format being fragile.
            val parts = line.split(WHITESPACE)
            if (parts.size < 2) continue
            val key = parts[0].trim().lowercase()
            val word = parts[1].trim()
            if (key.isEmpty() || word.isEmpty()) continue
            val freq = parts.getOrNull(2)?.trim()?.toIntOrNull() ?: 1
            acc.getOrPut(key) { ArrayList() }.add(Entry(word, freq))
        }
        return acc.mapValues { (_, v) -> v.sortedByDescending { it.freq } }
    }

    /**
     * Three tiers, in order:
     *  1. an exact match on everything typed (the best answer),
     *  2. predictions, dictionary keys that START with what's typed ("ni" -> 你好, 你们), ranked
     *     by frequency so common words surface early,
     *  3. if nothing matched the whole input, the longest prefix that IS in the dictionary, so
     *     the user can commit part of it and keep typing the rest.
     *
     * Predictions are merged, not sorted: one letter matches thousands of keys ("s" about 5,000)
     * and tens of thousands of entries, and sorting them all on every keypress made typing lag.
     * Each key's entries are already most-frequent-first, so a heap holding one entry per key
     * yields the overall best in order and stops as soon as [limit] words are found. Ties come
     * out in key order, then list order, exactly as the stable sort it replaces did.
     */
    internal fun lookup(
        dict: Map<String, List<Entry>>,
        keys: List<String>,
        input: String,
        limit: Int
    ): List<Candidate> {
        if (input.isEmpty() || limit <= 0) return emptyList()
        // Dedupe by word, keeping the first (best) hit for each.
        val out = LinkedHashMap<String, Candidate>()

        fun add(key: String) {
            val entries = dict[key] ?: return
            for (e in entries) {
                if (out.size >= limit) return
                if (!out.containsKey(e.word)) out[e.word] = Candidate(e.word, key.length)
            }
        }

        add(input)

        if (out.size < limit) {
            val lists = prefixKeys(keys, input).filter { it != input }.mapNotNull { k -> dict[k]?.let { k to it } }
            // (list index, position in list), best first: freq, then key order, then position.
            val heap = PriorityQueue<IntArray>(maxOf(1, lists.size)) { a, b ->
                val fa = lists[a[0]].second[a[1]].freq
                val fb = lists[b[0]].second[b[1]].freq
                when {
                    fa != fb -> fb.compareTo(fa)
                    a[0] != b[0] -> a[0].compareTo(b[0])
                    else -> a[1].compareTo(b[1])
                }
            }
            lists.forEachIndexed { i, (_, entries) -> if (entries.isNotEmpty()) heap.add(intArrayOf(i, 0)) }
            while (out.size < limit && heap.isNotEmpty()) {
                val top = heap.poll()!!
                val (key, entries) = lists[top[0]]
                val e = entries[top[1]]
                if (!out.containsKey(e.word)) out[e.word] = Candidate(e.word, key.length)
                if (top[1] + 1 < entries.size) heap.add(intArrayOf(top[0], top[1] + 1))
            }
        }

        if (out.isEmpty()) {
            for (len in input.length - 1 downTo 1) {
                val p = input.substring(0, len)
                if (dict.containsKey(p)) { add(p); break }
            }
        }
        return out.values.toList()
    }

    /** Dictionary keys beginning with [prefix], via the sorted-key range. */
    internal fun prefixKeys(keys: List<String>, prefix: String): List<String> {
        val out = ArrayList<String>()
        var i = lowerBound(keys, prefix)
        while (i < keys.size && keys[i].startsWith(prefix)) { out += keys[i]; i++ }
        return out
    }

    private fun lowerBound(keys: List<String>, prefix: String): Int {
        var lo = 0
        var hi = keys.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (keys[mid] < prefix) lo = mid + 1 else hi = mid
        }
        return lo
    }
}
