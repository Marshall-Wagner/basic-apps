package dev.montb.basickeyboard.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import kotlin.math.max

/**
 * Custom view that draws the key grid and reports taps / long-presses. Plain Canvas
 * drawing keeps it fast and dependency-free (no per-key child views to recycle).
 */
@SuppressLint("ViewConstructor")
class KeyboardView(
    context: Context,
    private val listener: Listener
) : View(context) {

    interface Listener {
        fun onKey(action: KeyAction)
        fun onKeyText(text: String)   // from a long-press popup selection
        /** Held backspace: delete one whole word at a time (fast bulk delete). */
        fun onBackspaceWord()
    }

    var layout: Layout = Layouts.english()
        set(value) { field = value; requestLayout(); invalidate() }

    var shifted: Boolean = false
        set(value) { field = value; invalidate() }

    var dark: Boolean = true
        set(value) { field = value; invalidate() }

    // --- drawing ---
    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()
    private val density = resources.displayMetrics.density
    // Row height is user-adjustable (setup screen size control); defaults to 62dp.
    // Text scales with height so taller keys don't look empty / shorter ones cramped.
    private val rowHeightDp = KeyboardPrefs.rowHeightDp(context)
    private val rowHeight = rowHeightDp * density
    private val textScale = rowHeightDp / KeyboardPrefs.DEFAULT_ROW_HEIGHT.toFloat()
    // HTC-style "square keys" mode: smaller corner radius and a slightly wider gap so the
    // keys look squarer and a touch smaller. Default (false) keeps the rounded, bigger keys.
    private val squareKeys = KeyboardPrefs.squareKeys(context)
    // Simple Keyboard (F-Droid) style: hairline gap + a shared column grid (row centering
    // happens in onDraw). Takes precedence over the gap/radius of the other modes.
    private val gridMode = KeyboardPrefs.compactGrid(context)
    private val gap = density * when {
        gridMode -> 1.5f    // hairline, removes the blank space between keys
        squareKeys -> 6f
        else -> 4f
    }
    private val radius = density * when {
        gridMode -> 4f      // flat-ish grid keys
        squareKeys -> 3f
        else -> 8f
    }

    // Hit-test map rebuilt each layout pass: key bounds -> Key.
    private val hitboxes = ArrayList<Triple<RectF, Key, String>>()

    private val handler = Handler(Looper.getMainLooper())

    // Per-pointer touch state, so fast typing with overlapping presses (key rollover) and
    // multi-finger input each register, instead of the second press being dropped by a
    // single-finger model. Keyed by pointer id.
    private class Pointer(val key: Key) {
        var popupShown = false
        var longPress: Runnable? = null
    }
    private val pointers = HashMap<Int, Pointer>()

    // --- held-backspace auto-repeat ---
    // After an initial pause, delete repeatedly; the interval shrinks (speeds up) and
    // after enough repeats we switch to deleting a whole word per tick so a long hold
    // clears far more than one char at a time.
    private var backspaceRepeats = 0
    /** The pointer whose hold is driving the repeat, or [NO_POINTER] when none is. */
    private var backspaceOwner = NO_POINTER
    /**
     * Another key was typed (pressed AND released) during the current backspace hold. Then that
     * hold was a resting touch, so its eventual release must not count as a tap-delete; it would
     * eat the last character typed. A quick rollover, where backspace lifts before the next key
     * does, never sets this, so fast "backspace then letter" typing still deletes.
     */
    private var backspaceSuperseded = false
    private val backspaceRunnable = object : Runnable {
        override fun run() {
            // Delete only while the finger that started this is still held on backspace. This
            // used to be a free-running timer that exactly one event could stop: that finger's
            // own ACTION_UP. When that UP went missing, nothing the user did afterwards stopped
            // it, typing on included, so it escalated into whole-word deletes and emptied the
            // field. Now the repeat dies the moment its finger is no longer tracked.
            if (pointers[backspaceOwner]?.key?.action !is KeyAction.Backspace) {
                stopBackspaceRepeat()
                return
            }
            backspaceRepeats++
            // Backstop for the one case ownership cannot see: the UP lost and no further touch
            // at all. Any touch now ends a stuck repeat, so this only bounds an untouched one.
            // Lift and press again to continue a deliberate hold-to-clear past it.
            if (backspaceRepeats > MAX_AUTO_REPEATS) { stopBackspaceRepeat(); return }
            if (backspaceRepeats >= WORD_DELETE_AFTER) {
                listener.onBackspaceWord()
            } else {
                listener.onKey(KeyAction.Backspace)
            }
            // Accelerate: 90ms early, ramping down to a 30ms floor.
            val interval = (REPEAT_START_MS - backspaceRepeats * 6L).coerceAtLeast(REPEAT_MIN_MS)
            handler.postDelayed(this, interval)
        }
    }

    private fun startBackspaceRepeat(pointerId: Int) {
        // Never two timers: a second press used to queue a second copy of the runnable, and
        // both then ran in parallel at double speed.
        handler.removeCallbacks(backspaceRunnable)
        backspaceOwner = pointerId
        backspaceRepeats = 0
        backspaceSuperseded = false
        handler.postDelayed(backspaceRunnable, FIRST_REPEAT_DELAY_MS)
    }

    private fun stopBackspaceRepeat() {
        handler.removeCallbacks(backspaceRunnable)
        backspaceRepeats = 0
        backspaceOwner = NO_POINTER
        backspaceSuperseded = false
    }

    /**
     * End the repeat but remember whether it ran, so the owning finger's eventual release still
     * knows not to add a tap-delete on top. Used when another key is pressed mid-hold.
     */
    private fun haltBackspaceRepeat() {
        handler.removeCallbacks(backspaceRunnable)
    }

    /**
     * Drop every pending touch timer and tracked pointer. Called when the keyboard is
     * hidden, detached, or moved to a new field. Without this, a press whose ACTION_UP the
     * host app swallowed, notably QQ hiding/re-showing the keyboard mid-press, leaves the
     * held-backspace auto-repeat running: it keeps firing and escalates to deleting whole
     * words of text the user never meant to erase. A stuck long-press would likewise fire
     * into the next field. Cancelling on every lifecycle change stops both.
     */
    fun cancelPending() {
        stopBackspaceRepeat()
        pointers.values.forEach { it.longPress?.let { r -> handler.removeCallbacks(r) } }
        pointers.clear()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelPending()
    }

    private companion object {
        const val FIRST_REPEAT_DELAY_MS = 400L  // pause before auto-repeat kicks in
        const val REPEAT_START_MS = 90L
        const val REPEAT_MIN_MS = 30L
        const val WORD_DELETE_AFTER = 12        // after ~12 char-deletes, delete whole words
        const val MAX_AUTO_REPEATS = 120        // safety cap: stop a stuck repeat (~108 word-deletes)
        const val NO_POINTER = -1
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = (layout.rows.size * rowHeight + gap).toInt()
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        val bg = if (dark) Color.parseColor("#1B1B1B") else Color.parseColor("#ECEFF1")
        val keyBg = if (dark) Color.parseColor("#333333") else Color.WHITE
        val keyText = if (dark) Color.WHITE else Color.parseColor("#202020")
        canvas.drawColor(bg)
        hitboxes.clear()

        val width = width.toFloat()
        // Grid mode: one shared column-unit width, taken from the top row (the canonical
        // 10-column reference). Rows no wider than that are centered (so asdf… sits under
        // qwerty…); wider rows, e.g. the space-bar row, still stretch to fill.
        val reference = layout.rows.firstOrNull()
            ?.sumOf { it.weight.toDouble() }?.toFloat() ?: 10f
        val unit = if (reference > 0f) (width - gap * (reference + 1f)) / reference else 0f
        var y = gap
        for (row in layout.rows) {
            val totalWeight = row.sumOf { it.weight.toDouble() }.toFloat()
            val gridCentered = gridMode && totalWeight <= reference
            val usable = width - gap * (row.size + 1)
            // Centre short rows; the offset is the empty half-key margin on each side.
            val rowWidth = if (gridCentered) totalWeight * unit + gap * (row.size + 1) else width
            var x = if (gridCentered) (width - rowWidth) / 2f + gap else gap
            for (key in row) {
                val kw = if (gridCentered) key.weight * unit else usable * (key.weight / totalWeight)
                rect.set(x, y, x + kw, y + rowHeight - gap)
                keyPaint.color = keyBg
                canvas.drawRoundRect(rect, radius, radius, keyPaint)

                val label = displayLabel(key)
                textPaint.color = keyText
                textPaint.textSize = (if (label.length > 2) 17f else 24f) * density * textScale
                val ty = rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2
                canvas.drawText(label, rect.centerX(), ty, textPaint)

                // Tiny corner hint (e.g. the number above q-w-e-…).
                key.hint?.let { h ->
                    hintPaint.color = if (dark) Color.parseColor("#9E9E9E") else Color.parseColor("#757575")
                    hintPaint.textSize = 11f * density * textScale
                    canvas.drawText(h, rect.centerX(), rect.top + 13f * density * textScale, hintPaint)
                }

                hitboxes.add(Triple(RectF(rect), key, label))
                x += kw + gap
            }
            y += rowHeight
        }
    }

    private fun displayLabel(key: Key): String {
        key.label?.let { return it }
        val a = key.action
        return if (a is KeyAction.Char) {
            // Hangul keys carry their shifted form explicitly; latin/Cyrillic just uppercase.
            if (shifted) (a.shiftText ?: a.text.uppercase()) else a.text
        } else ""
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            // A finger goes down, register it on its own so overlapping presses (fast
            // typing / rollover) and multi-finger input each fire, not just the first finger.
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                // ACTION_DOWN starts a brand-new gesture, so by Android's own contract no finger
                // can still be down. Anything still tracked is left over from a gesture whose UP
                // was lost: drop it, a runaway backspace repeat included, so touching the
                // keyboard again always stops one. Before this, a fresh touch was simply added
                // alongside the stale state and the deleting carried on underneath it.
                if (event.actionMasked == MotionEvent.ACTION_DOWN) cancelPending()
                val idx = event.actionIndex
                val id = event.getPointerId(idx)
                val hit = findKey(event.getX(idx), event.getY(idx)) ?: return true
                val key = hit.second
                val p = Pointer(key)
                // Android reuses pointer ids. A reused id replaces a stale entry; cancel that
                // entry's pending long-press so it cannot fire into the text later. (Replacing
                // the entry also ends a repeat it owned, via the ownership check.)
                pointers.put(id, p)?.longPress?.let { handler.removeCallbacks(it) }
                val lpAction = key.longPressAction
                val action = key.action
                // Any OTHER key pressed while backspace is held ends the hold. Nobody holds
                // backspace on purpose while typing new letters, so a hold still going when the
                // next key comes down is a resting touch: the base of the thumb or the palm on
                // the right edge, where backspace sits. Previously the letters typed alongside it
                // were simply added as more fingers and the repeat carried on underneath,
                // escalating to whole-word deletes and emptying the field while the user typed.
                // Continuous typing is faster than the 400 ms before a repeat starts, so with
                // this a resting touch cannot delete anything at all.
                if (action !is KeyAction.Backspace && backspaceOwner != NO_POINTER) haltBackspaceRepeat()
                when {
                    // Backspace: tap deletes one char (on UP); holding auto-repeats and then
                    // deletes whole words. Only THIS finger's release (or losing it) stops it.
                    action is KeyAction.Backspace -> startBackspaceRepeat(id)
                    // Explicit long-press action (e.g. , -> clipboard, emoji -> language).
                    lpAction != null ->
                        Runnable { p.popupShown = true; listener.onKey(lpAction) }
                            .also { p.longPress = it; handler.postDelayed(it, 350) }
                    // Otherwise long-press commits the first text alternative (number/accent).
                    action is KeyAction.Char && action.popup.isNotEmpty() ->
                        Runnable { p.popupShown = true; listener.onKeyText(action.popup.first()) }
                            .also { p.longPress = it; handler.postDelayed(it, 350) }
                }
            }
            // A finger lifts, fire just that finger's key (if it was a tap still on the key).
            // Using actionIndex means a finger lifting mid-rollover (ACTION_POINTER_UP) is
            // handled exactly like a normal release, so no presses are lost.
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val idx = event.actionIndex
                val id = event.getPointerId(idx)
                val p = pointers.remove(id)
                // Android 13+ marks the release of a touch it judged accidental (a palm, the
                // base of a thumb) with FLAG_CANCELED. That touch never meant to press a key, so
                // it fires nothing; before, it was treated as a tap and typed or deleted.
                val accidental = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    (event.flags and MotionEvent.FLAG_CANCELED) != 0
                if (p != null) {
                    p.longPress?.let { handler.removeCallbacks(it) }
                    val stillOnKey = findKey(event.getX(idx), event.getY(idx))?.second === p.key
                    if (p.key.action is KeyAction.Backspace) {
                        // Only the finger driving the repeat ends it; a second finger on
                        // backspace may have taken the repeat over. If the repeat already ran,
                        // the deletes are done, so don't also fire a tap-delete on release.
                        if (id == backspaceOwner) {
                            val repeated = backspaceRepeats > 0
                            val superseded = backspaceSuperseded
                            stopBackspaceRepeat()
                            if (!accidental && !p.popupShown && !repeated && !superseded && stillOnKey) {
                                fireKey(p.key)
                            }
                        }
                    } else if (!accidental && !p.popupShown && stillOnKey) {
                        fireKey(p.key)
                        // A key typed while backspace is still held: that hold is a resting touch.
                        if (backspaceOwner != NO_POINTER) backspaceSuperseded = true
                    }
                }
                // The last finger is up, so the gesture is over: nothing should still be
                // tracked or repeating. Clear anything a lost event left behind.
                if (event.actionMasked == MotionEvent.ACTION_UP) cancelPending()
            }
            MotionEvent.ACTION_CANCEL -> {
                pointers.values.forEach { it.longPress?.let { r -> handler.removeCallbacks(r) } }
                pointers.clear()
                stopBackspaceRepeat()
            }
        }
        return true
    }

    private fun fireKey(key: Key) {
        val action = key.action
        if (action is KeyAction.Char && shifted) {
            // A key with an explicit shifted form is still ordinary input for its script (a tense
            // Hangul consonant), so it goes through onKey where the composer can see it. Plain
            // uppercasing is literal text and takes the onKeyText path as before.
            val alt = action.shiftText
            val upper = action.text.uppercase()
            when {
                alt != null -> listener.onKey(KeyAction.Char(alt, action.popup))
                // No case to change (a Hangul vowel or plain consonant, a symbol): shift doesn't
                // alter it, so it stays ordinary input. Sending it as literal text bypassed the
                // Hangul composer, so with shift or caps on ㅎ ㅏ ㄴ typed as loose jamo, not 한.
                upper == action.text -> listener.onKey(action)
                else -> listener.onKeyText(upper)
            }
        } else {
            listener.onKey(action)
        }
    }

    private fun findKey(x: Float, y: Float): Triple<RectF, Key, String>? =
        hitboxes.firstOrNull { it.first.contains(x, max(0f, y)) }
}
