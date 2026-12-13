package dev.montb.basickeyboard.ime

import android.content.ClipboardManager
import android.inputmethodservice.InputMethodService
import android.inputmethodservice.InputMethodService.Insets
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodInfo
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.InputMethodSubtype

/**
 * An input mode offered by the globe key. [label] goes on the space bar (kept short so it fits)
 * and doubles as a script sample; [description] names it in the language picker.
 *
 * Each entry also has a matching `<subtype>` in `res/xml/method.xml`, tied to it by that subtype's
 * `mode=` extra value, which is the entry's [name] exactly. That pairing is what keeps the in-app
 * picker and the system's own input-language list showing the same thing, so adding a mode here
 * means adding a subtype there too.
 */
internal enum class Lang(val label: String, val description: String) {
    ENGLISH("English", "English"),
    RUSSIAN("Русский", "Russian"),
    PINYIN("中文", "Chinese (pinyin)"),
    HIRAGANA("あ", "Japanese (hiragana)"),
    KATAKANA("ア", "Japanese (katakana)"),
    KOREAN("한", "Korean (Hangul)")
}

/**
 * The keyboard. Switches between input modes (English, Russian, Chinese pinyin, Japanese kana,
 * Korean Hangul), a symbols layer, and an emoji panel, sending characters to the focused field via
 * the input connection.
 */
class BasicKeyboardService : InputMethodService(), KeyboardView.Listener {

    private enum class Mode { LETTERS, SYMBOLS, SYMBOLS2 }
    private enum class NumPad { NONE, NUMERIC, PHONE }

    private companion object {
        /** Key in a subtype's extra value holding the [Lang] name it stands for. */
        const val EXTRA_MODE = "mode"
    }

    private var lang = Lang.ENGLISH
    private var mode = Mode.LETTERS
    private var shifted = false
    private var capsLock = false
    private var passwordField = false   // current field is a password/secure input
    private var numPad = NumPad.NONE    // current field wants a number pad (numeric / phone)

    // The in-progress buffer, shown underlined in the field via setComposingText until it is
    // committed. Empty = not composing. What it holds depends on the mode: raw latin letters for
    // Chinese pinyin and Japanese romaji, and jamo for Korean (which renders as the composed
    // syllable block rather than as the letters themselves).
    private val composing = StringBuilder()

    // Whether the composing region in the field right now is OURS (set by setComposingText).
    // An app can mark its own text as composing (QQ is the suspect in the vanished-message
    // reports), and setComposingText / commitText / a selection delete all REPLACE whatever the
    // editor marks as composing. So before the keyboard writes anything while the region isn't
    // ours, it settles the app's region with finishComposingText; the app's text then stays put.
    private var ownsComposing = false

    // The run of text the keyboard is deleting, and the text of the last bulk run that has ended,
    // offered back through the "Restore deleted text" chip. Memory only: the text is never written
    // to storage (the log keeps counts, never text), and in a password field nothing is kept or
    // even read.
    private val deleteBurst = DeleteBurst()
    private var restorable: String? = null
    private var burstApp = ""        // the app the current run happened in, for the log
    private var burstLastAt = 0L     // when its latest delete happened, for the log
    // The keyboard's own latest edit was a delete that left nothing in front of the cursor, so an
    // empty field seen next is the keyboard's doing, not the app clearing a sent message.
    private var weEmptiedField = false
    // A Korean syllable that backspace has taken apart but not yet removed (한 -> 하 -> ㅎ -> gone):
    // it counts as deleted only once backspace empties it out of the buffer, and not at all if the
    // user types into it instead. [before] is the text that was in front of the cursor with it.
    private class Decomposed(val syllable: Char, val before: CharSequence)
    private var decomposed: Decomposed? = null

    private lateinit var keyboardView: KeyboardView
    private lateinit var topStrip: TopStripView
    private lateinit var candidatesView: CandidatesView
    private lateinit var root: android.widget.LinearLayout  // [topStrip] + swappable body
    private var dark = true

    private val vibrator: Vibrator? by lazy {
        @Suppress("DEPRECATION")
        getSystemService(VIBRATOR_SERVICE) as? Vibrator
    }

    private val clipboardManager: ClipboardManager? by lazy {
        getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager
    }

    private val inputMethodManager: InputMethodManager? by lazy {
        getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
    }
    // Live clipboard updates: when text is copied, even while the keyboard is already up on the
    // same field (where onStartInput won't fire again), fold it into history and refresh the top
    // strip, so the newest copy appears immediately instead of stale older entries.
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        captureClip()
        if (::topStrip.isInitialized) topStrip.refresh(hideChips = passwordField)
    }

    /**
     * Fold the live clipboard into history, except in a password field. A password copied from a
     * manager that doesn't flag it sensitive used to be saved to history right there and offered
     * as a chip in the next chat. Whatever is on the clipboard while a password field is focused
     * is instead marked secret (by hash, never the text) and kept out of history afterwards too.
     */
    private fun captureClip() {
        if (passwordField) ClipboardStore.markSecret(this) else ClipboardStore.capture(this)
    }

    // The row-height the current input view was built with, so we can rebuild when the
    // user changes the size in the setup screen.
    private var builtRowHeight = -1
    // Same idea for the square-keys (HTC-style) toggle: radius/gap are fixed when the view
    // is built, so we rebuild if the setting changed.
    private var builtSquareKeys = false
    // And for the Simple-Keyboard grid layout (gap/centering fixed at build time).
    private var builtCompactGrid = false

    override fun onCreate() {
        super.onCreate()
        clipboardManager?.addPrimaryClipChangedListener(clipListener)
        // Start in whatever mode the system has selected for us. The in-app mode is not persisted
        // across restarts, so without this a cold start would always land on English regardless of
        // what the system's language list says is active.
        langForSubtype(inputMethodManager?.currentInputMethodSubtype)?.let { lang = it }
        // Starting straight into Chinese never went through applyLanguage, so the dictionary was
        // never read and every candidate bar said "No dictionary loaded".
        if (lang == Lang.PINYIN) PinyinEngine.ensureLoaded(this) { onDictionaryLoaded() }
    }

    /** The dictionary finished loading in the background: give letters typed meanwhile their
     *  candidates now, rather than on the next key. */
    private fun onDictionaryLoaded() {
        if (pinyinActive() && composing.isNotEmpty()) updateComposing()
    }

    override fun onDestroy() {
        clipboardManager?.removePrimaryClipChangedListener(clipListener)
        super.onDestroy()
    }

    override fun onCreateInputView(): View {
        dark = isNightMode()
        builtRowHeight = KeyboardPrefs.rowHeightDp(this)
        builtSquareKeys = KeyboardPrefs.squareKeys(this)
        builtCompactGrid = KeyboardPrefs.compactGrid(this)
        keyboardView = KeyboardView(this, this).apply {
            dark = this@BasicKeyboardService.dark
        }
        topStrip = TopStripView(
            this, dark,
            // A rebuilt view (theme or size change) starts in the current field's state: chips
            // hidden in a password field, and a restore that is still due still offered.
            hideChips = passwordField,
            restoreOffered = restoreDue(),
            // Settle any half-typed pinyin/kana/jamo first, so the paste lands after it instead
            // of replacing it.
            onPaste = { commitComposingRaw(); commit(it) },
            onRestore = { restoreDeleted() },
            onClearAll = { ClipboardStore.clear(this); topStrip.refresh(hideChips = passwordField) },
            onOpenClipboard = { showClipboard() },
            onOpenPassword = { openPasswordManager() },
            onSettings = { openSettings() }
        )
        candidatesView = CandidatesView(this, dark, onPick = { pickCandidate(it) })
        root = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(topStrip)
            addView(keyboardView)
        }
        applyLayout()
        return root
    }

    /** Swap the body (keyboard / emoji / clipboard) below the persistent top strip. */
    private fun setBody(view: View) {
        if (!::root.isInitialized) return
        // child 0 = strip, child 1 = body
        if (root.childCount > 1) root.removeViewAt(1)
        root.addView(view)
    }

    /** Swap the top strip between the clipboard bar and the pinyin candidates bar. No-op when
     *  the requested view is already showing, so it can be called freely. */
    private fun setStrip(view: View) {
        if (!::root.isInitialized) return
        if (root.childCount > 0 && root.getChildAt(0) === view) return
        if (root.childCount > 0) root.removeViewAt(0)
        root.addView(view, 0)
    }

    private fun openSettings() {
        startActivity(
            android.content.Intent(this, dev.montb.basickeyboard.ui.MainActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /** Open the user's password manager (whichever supported one is installed) so they can
     *  copy a password, then paste it back via the clipboard strip. A keyboard can't read the
     *  vault itself (by design), so this is just a convenience shortcut. */
    private fun openPasswordManager() {
        val intent = PasswordManagers.launchIntent(this)
        if (intent != null) {
            startActivity(intent)
        } else {
            android.widget.Toast.makeText(
                this, "No supported password manager installed", android.widget.Toast.LENGTH_SHORT
            ).show()
        }
    }

    /** Rebuild the input view when day/night (or other config) changes, so the
     *  keyboard re-themes correctly, the ROG 6 supports scheduled dark mode. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        val nowDark = isNightMode()
        if (nowDark != dark) {
            dark = nowDark
            if (::keyboardView.isInitialized) {
                keyboardView.dark = dark
                setInputView(onCreateInputView())
            }
        }
    }

    private fun isNightMode(): Boolean =
        (resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    /**
     * Force the entire keyboard window to be touchable. The default region is derived from
     * the input view's measured position, which some host apps (notably QQ, with its unusual
     * window layout / floating panels) can leave collapsed, the keys then render but receive
     * no touches at all (no haptic, nothing typed), recoverable only by rebuilding the IME.
     * Our window is just the top strip + key grid with no transparent gaps, so making the
     * whole frame touchable is safe and can't swallow touches meant for the app behind it.
     */
    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_FRAME
        outInsets.contentTopInsets = outInsets.visibleTopInsets
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        // If the user changed the keyboard height in the setup screen, rebuild the view
        // so the new size takes effect the next time the keyboard opens.
        if (builtRowHeight != KeyboardPrefs.rowHeightDp(this) ||
            builtSquareKeys != KeyboardPrefs.squareKeys(this) ||
            builtCompactGrid != KeyboardPrefs.compactGrid(this)) {
            setInputView(onCreateInputView())
        } else if (::keyboardView.isInitialized) {
            // Re-assert the keyboard as the visible body every time it's shown. Some apps
            // (notably QQ) hide the system keyboard behind their own emoji / voice / "+"
            // panels and then re-show it for the SAME field, firing onStartInputView WITHOUT
            // a fresh onStartInput. Without this, the body could be left on a detached
            // emoji/clipboard panel from earlier, which looks like the keyboard "stopped
            // working" (visible, but taps go nowhere). applyLayout() restores the key grid.
            applyLayout()
        }
        // Fold the current clipboard into history AND reflect it, every time the keyboard
        // shows. This is what actually accumulates history: the OS primary-clip listener does
        // not fire for copies made in other apps (e.g. QQ) while we were hidden, so without
        // capturing on show the strip would only ever echo the single live clip.
        captureClip()
        if (::topStrip.isInitialized) topStrip.refresh(hideChips = passwordField)
    }

    /** The keyboard is being hidden. Cancel any in-flight key repeat / long-press so a held
     *  backspace whose UP the host app swallowed (QQ hides the keyboard mid-press) can't keep
     *  deleting whole words once we're no longer on screen. */
    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        if (::keyboardView.isInitialized) keyboardView.cancelPending()
        // Close the run so a bulk delete is in the log by the time anyone looks; keep the restore
        // offer, since QQ hides and re-shows the keyboard on the same message all the time.
        endDeleteBurst()
        // Don't leave a half-typed pinyin composing region behind in the field.
        clearComposing()
    }

    /**
     * The cursor or the text changed. If the field just went empty and the keyboard didn't empty
     * it, the app did: usually by sending the message from its own button. The deleted text
     * belonged to that message, so stop offering it, or one tap would put it into the next one.
     */
    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        // The user put the cursor somewhere outside our half-typed pinyin / kana / jamo: settle it
        // where it is, as typed. Carrying the buffer on would type its next letter at the new
        // spot while the old letters stay behind, duplicating them. Only when the editor still
        // reports our span, so a late update from before the span existed can't end it early.
        if (ownsComposing && composing.isNotEmpty() && candidatesStart >= 0 &&
            (newSelStart < candidatesStart || newSelEnd > candidatesEnd)
        ) {
            composing.setLength(0)
            decomposed = null
            currentInputConnection?.finishComposingText()
            ownsComposing = false
            showClipboardStrip()
        }
        if (newSelStart == 0 && newSelEnd == 0 && (oldSelStart != 0 || oldSelEnd != 0)) {
            withdrawRestoreIfAppCleared()
        }
    }

    /** Withdraw the restore offer if the field is now empty through no edit of the keyboard's.
     *  Only reads the field at all when an offer is up, the cursor is at the start, and it isn't
     *  a password field. */
    private fun withdrawRestoreIfAppCleared() {
        if (passwordField || weEmptiedField || !restoreDue()) return
        val ic = currentInputConnection ?: return
        if (ic.getTextBeforeCursor(1, 0).isNullOrEmpty() && ic.getTextAfterCursor(1, 0).isNullOrEmpty()) {
            clearRestore()
        }
    }

    override fun onStartInput(info: EditorInfo?, restarting: Boolean) {
        super.onStartInput(info, restarting)
        // A new field: drop any timer left over from the previous one before we start.
        if (::keyboardView.isInitialized) keyboardView.cancelPending()
        endDeleteBurst()
        // Deleted text belongs to the field it came from; never offer it into a different one.
        if (!restarting) clearRestore()
        // Drop any half-typed pinyin from the previous field; that input connection is gone.
        composing.setLength(0)
        decomposed = null
        ownsComposing = false
        // Reset to letters each time a new field is focused.
        mode = Mode.LETTERS
        shifted = false
        capsLock = false
        // Don't surface clipboard chips while a password field is focused, avoids
        // showing/leaking copied secrets in a login context.
        passwordField = info?.let { isPasswordField(it.inputType) } ?: false
        // Fields that only take numbers (number / date-time / phone) get a number pad
        // instead of the letter layout, so there's no character input to wade through.
        numPad = info?.let { numPadFor(it.inputType) } ?: NumPad.NONE
        // Same editor restarted: QQ does this after sending, with the field now empty. That is
        // the app clearing the message, not the keyboard, so the offer goes with it.
        if (restarting && info != null && info.initialSelStart == 0 && info.initialSelEnd == 0) {
            withdrawRestoreIfAppCleared()
        }
        if (::keyboardView.isInitialized) {
            applyLayout()
            // A new field usually follows a fresh copy elsewhere (the copy -> focus field ->
            // paste flow). Capture it now so history accumulates without relying on the OS
            // clip listener, then refresh the strip's chips.
            captureClip()
            showClipboardStrip(refresh = true)
        }
    }

    /** True for password / hidden input types (text, web, number/PIN passwords). */
    private fun isPasswordField(inputType: Int): Boolean {
        val cls = inputType and android.text.InputType.TYPE_MASK_CLASS
        val variation = inputType and android.text.InputType.TYPE_MASK_VARIATION
        return when {
            cls == android.text.InputType.TYPE_CLASS_TEXT && (
                variation == android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            ) -> true
            cls == android.text.InputType.TYPE_CLASS_NUMBER &&
                variation == android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD -> true
            else -> false
        }
    }

    /** Which number pad (if any) a field wants, from its input class: a dial pad for phone
     *  fields, a numeric pad for number and date/time fields (a numeric PIN included, which
     *  gives a secure keypad), and none for ordinary text. */
    private fun numPadFor(inputType: Int): NumPad =
        when (inputType and android.text.InputType.TYPE_MASK_CLASS) {
            android.text.InputType.TYPE_CLASS_PHONE -> NumPad.PHONE
            android.text.InputType.TYPE_CLASS_NUMBER,
            android.text.InputType.TYPE_CLASS_DATETIME -> NumPad.NUMERIC
            else -> NumPad.NONE
        }

    // --- KeyboardView.Listener ---

    override fun onKey(action: KeyAction) {
        haptic()
        // No need to end a run of deletes here: typing changes what is in front of the cursor,
        // so the next delete sees that and starts a new run itself (see DeleteBurst).
        when (action) {
            is KeyAction.Char -> {
                val ch = action.text
                // Shift/caps always types the latin letter, so names and URLs still work without
                // leaving Chinese or Japanese mode.
                val plainLetter = ch.length == 1 && ch[0] in 'a'..'z' && !shifted && !capsLock
                when {
                    // Chinese: letters build the pinyin buffer, converted by candidate choice.
                    pinyinActive() && plainLetter -> {
                        composing.append(ch)
                        updateComposing()
                    }
                    // Japanese: letters build a romaji buffer that turns into kana as soon as a
                    // syllable completes; only an incomplete tail stays pending.
                    japaneseActive() && plainLetter -> {
                        composing.append(ch)
                        convertKana()
                    }
                    // The , and . keys produce Japanese punctuation in kana mode.
                    japaneseActive() && (ch == "," || ch == ".") -> {
                        commitComposingRaw()
                        commit(if (ch == ",") "、" else "。")
                    }
                    // Korean: the keys are jamo, so every letter key feeds the composer, shifted
                    // tense consonants included. There is no plain-latin escape on this layer (the
                    // same as Russian mode); switch to English for latin.
                    koreanActive() && ch.length == 1 && HangulEngine.isJamo(ch[0]) -> {
                        // Typing into a syllable backspace took apart edits it; it wasn't deleted.
                        decomposed = null
                        composing.append(ch)
                        convertHangul()
                        if (shifted && !capsLock) { shifted = false; applyShift() }
                    }
                    else -> {
                        commitComposingRaw()
                        commit(ch)
                        if (shifted && !capsLock) { shifted = false; applyShift() }
                    }
                }
            }
            KeyAction.Backspace -> {
                // While composing, backspace edits the buffer rather than the field's text. For
                // Korean the buffer is jamo, so this peels the syllable block apart a keypress at
                // a time (한 -> 하 -> ㅎ) for free.
                if (composing.isNotEmpty()) {
                    composing.deleteCharAt(composing.length - 1)
                    if (composing.isEmpty()) {
                        discardComposing()
                        noteDecomposedGone()
                    } else updateComposing()
                } else if (!backspaceDecomposed()) backspace()
            }
            KeyAction.Space -> when {
                composing.isEmpty() -> commit(" ")
                // Chinese: space accepts the best candidate, the standard pinyin-IME gesture.
                pinyinActive() -> {
                    val best = PinyinEngine.candidates(composing.toString(), 1).firstOrNull()
                    if (best != null) pickCandidate(best) else commitComposingRaw()
                }
                // Korean has no conversion step to accept, and Korean is written with spaces
                // between words, so space settles the block AND types a real space.
                koreanActive() -> { commitComposingRaw(); commit(" ") }
                // Japanese: kana conversion is unambiguous, so there is nothing to choose;
                // space just settles the pending romaji (never consults the pinyin dictionary).
                else -> commitComposingRaw()
            }
            // Enter while composing types the pinyin as-is: the escape hatch when no candidate fits.
            // Korean needs no such escape (the block on screen is already the final text), so there
            // enter settles it and still performs the field's action, e.g. sending the message.
            KeyAction.Enter -> when {
                composing.isEmpty() -> onEnter()
                koreanActive() -> { commitComposingRaw(); onEnter() }
                else -> commitComposingRaw()
            }
            KeyAction.Shift -> toggleShift()
            KeyAction.SymbolsLayer -> { commitComposingRaw(); nextSymbolPage() }
            KeyAction.NumbersToggle -> { commitComposingRaw(); toggleNumbers() }
            KeyAction.LetterLayer -> {
                commitComposingRaw(); numPad = NumPad.NONE; mode = Mode.LETTERS; applyLayout()
            }
            KeyAction.Language -> { commitComposingRaw(); showLanguagePicker() }
            KeyAction.Emoji -> { commitComposingRaw(); showEmoji() }
            KeyAction.Clipboard -> { commitComposingRaw(); showClipboard() }
        }
    }

    override fun onKeyText(text: String) {
        haptic()
        // A long-press popup (number / accent) is literal text, so finish any pinyin first.
        commitComposingRaw()
        commit(text)
        if (shifted && !capsLock) { shifted = false; applyShift() }
    }

    /** Held-backspace bulk delete: remove the previous whole word (plus trailing
     *  whitespace), so a sustained hold clears text much faster than char-by-char. */
    override fun onBackspaceWord() {
        haptic()
        // Held backspace while composing clears the whole buffer, never the field's text (except
        // a Korean syllable backspace had already taken apart, which this finishes deleting).
        if (composing.isNotEmpty()) {
            composing.setLength(0)
            discardComposing()
            noteDecomposedGone()
            return
        }
        val ic = currentInputConnection ?: return
        // In a password field, never read the text to find a word: let the editor delete one
        // character (or the selection) itself. The hold still clears a password quickly.
        if (passwordField) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            return
        }
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            noteDelete(selected, DeleteBurst.Kind.SELECTION, ic.getTextBeforeCursor(DeleteBurst.CONTEXT, 0))
            deleteSelection(ic)
            return
        }
        // Look back and find the start of the current word.
        val before = ic.getTextBeforeCursor(DeleteBurst.CONTEXT, 0) ?: ""
        if (before.isEmpty()) return
        var i = before.length
        // Eat trailing whitespace, then the run of non-whitespace word chars.
        while (i > 0 && before[i - 1].isWhitespace()) i--
        while (i > 0 && !before[i - 1].isWhitespace()) i--
        var deleteCount = (before.length - i).takeIf { it > 0 } ?: 1
        // A run longer than the read window is cut at the window's edge. Never cut an emoji (a
        // surrogate pair) in half there: leave its second half for the next tick, which reads a
        // window that holds the whole pair.
        if (deleteCount == before.length && deleteCount > 1 && Character.isLowSurrogate(before[0])) {
            deleteCount--
        }
        // Keep exactly what is about to go, so a bulk delete can be put back.
        noteDelete(before.subSequence(before.length - deleteCount, before.length), DeleteBurst.Kind.WORD, before)
        ic.deleteSurroundingText(deleteCount, 0)
    }

    // --- actions ---

    private fun commit(text: String) {
        val ic = currentInputConnection ?: return
        weEmptiedField = false
        // commitText REPLACES whatever the editor currently marks as composing. Unless that region
        // is ours, it is the APP's: settle it into plain text first so this text is added rather
        // than written over it. Without this, an app that marked the whole message as composing
        // (QQ is the suspect) had it replaced wholesale by the next letter typed, or by a pasted
        // clip: the message "disappeared" with no backspace pressed.
        //
        // When the region IS ours, replacing it is the point (convertKana and convertHangul
        // commit settled text over their own region). Keyed on [ownsComposing], not on whether
        // our buffer is empty: the first kana vowel typed has a non-empty buffer but no region
        // of ours on screen yet, and used to write straight over the app's.
        if (!ownsComposing) ic.finishComposingText()
        ic.commitText(text, 1)
        ownsComposing = false
    }

    /** Delete the selection. commitText("") replaces the composing region if there is one, which
     *  would wipe an app's composing text instead of the selected words; settle it first. Never
     *  called while our own buffer is composing (backspace edits the buffer then). */
    private fun deleteSelection(ic: android.view.inputmethod.InputConnection) {
        ic.finishComposingText()
        ownsComposing = false
        ic.commitText("", 1)
    }

    // --- pinyin composing ---

    /** Chinese mode, on the letter layout (not a symbols page or a number-pad field). */
    private fun pinyinActive(): Boolean =
        lang == Lang.PINYIN && mode == Mode.LETTERS && numPad == NumPad.NONE

    /** Japanese mode (either kana script), on the letter layout. */
    private fun japaneseActive(): Boolean =
        (lang == Lang.HIRAGANA || lang == Lang.KATAKANA) &&
            mode == Mode.LETTERS && numPad == NumPad.NONE

    /** Korean mode, on the letter layout. */
    private fun koreanActive(): Boolean =
        lang == Lang.KOREAN && mode == Mode.LETTERS && numPad == NumPad.NONE

    /**
     * Japanese: take any completed syllables out of the romaji buffer and type them as kana,
     * leaving only an incomplete tail pending. commitText replaces the pending composing region,
     * so "kka" lands as っか with "k" briefly showing underlined in between.
     */
    private fun convertKana() {
        val (kana, rest) = KanaEngine.convert(composing.toString())
        if (kana.isNotEmpty()) {
            commit(if (lang == Lang.KATAKANA) KanaEngine.toKatakana(kana) else kana)
        }
        composing.setLength(0)
        composing.append(rest)
        updateComposing()
    }

    /**
     * Korean: move any block that can no longer change out of the buffer and into the field,
     * keeping only the live block composing. Mirrors [convertKana], except the part left pending
     * is itself already valid text, because the next keypress may still rewrite it: after ㅎㅏㄴ
     * the 한 on screen becomes 하 the moment a vowel arrives.
     */
    private fun convertHangul() {
        val (settled, live) = HangulEngine.convert(composing.toString())
        if (settled.isNotEmpty()) commit(settled)
        composing.setLength(0)
        composing.append(live)
        updateComposing()
    }

    /**
     * Korean backspace once the buffer is empty: take the finished syllable before the cursor
     * apart and put it back in the buffer minus its last jamo, so 한 goes to 하 rather than
     * vanishing whole. Returns false when there is nothing decomposable there, leaving the caller
     * to do an ordinary delete.
     */
    private fun backspaceDecomposed(): Boolean {
        // Not in a password field: taking a syllable apart means reading it.
        if (!koreanActive() || passwordField) return false
        val ic = currentInputConnection ?: return false
        if (!ic.getSelectedText(0).isNullOrEmpty()) return false   // a selection deletes as usual
        val before = ic.getTextBeforeCursor(DeleteBurst.CONTEXT, 0)
        if (before.isNullOrEmpty() || !HangulEngine.isSyllable(before[before.length - 1])) return false
        val syllable = before[before.length - 1]
        val jamos = HangulEngine.decompose(syllable)
        ic.deleteSurroundingText(1, 0)
        composing.append(jamos.dropLast(1))
        updateComposing()
        // Not deleted yet, only taken apart: see noteDecomposedGone.
        decomposed = Decomposed(syllable, before)
        return true
    }

    /** Backspace just emptied the buffer. If it held a syllable taken apart from the field's
     *  text, that syllable is now gone from the field: record it as a deletion. */
    private fun noteDecomposedGone() {
        val d = decomposed ?: return
        decomposed = null
        noteDelete(d.syllable.toString(), DeleteBurst.Kind.SINGLE, d.before)
    }

    /** Show the in-progress buffer underlined in the field and refresh the candidates bar. */
    private fun updateComposing() {
        val ic = currentInputConnection
        if (composing.isEmpty()) {
            ic?.finishComposingText()
            ownsComposing = false
            showClipboardStrip()
            return
        }
        // Starting a composition: setComposingText replaces the editor's composing region, so if
        // the app has one, settle it first. Otherwise the first pinyin letter, kana or jamo typed
        // replaced the app's whole composing text (the message vanishing, again).
        if (!ownsComposing) ic?.finishComposingText()
        // Korean composes its jamo into a syllable block; the other modes show the letters typed.
        ic?.setComposingText(
            if (koreanActive()) HangulEngine.compose(composing.toString()) else composing, 1
        )
        ownsComposing = ic != null
        // Only Chinese needs a candidates bar. Kana conversion is unambiguous, so the pending
        // romaji showing underlined in the field is feedback enough.
        if (pinyinActive() && ::candidatesView.isInitialized) {
            val typed = composing.toString()
            candidatesView.show(typed, PinyinEngine.candidates(typed))
            setStrip(candidatesView)
        }
    }

    /**
     * Commit a chosen Hanzi. It consumed [PinyinEngine.Candidate.keyLen] letters, so any leftover
     * pinyin keeps composing, e.g. typing "nihaoma" and picking 你好 leaves "ma" still pending.
     */
    private fun pickCandidate(c: PinyinEngine.Candidate) {
        haptic()
        weEmptiedField = false
        val ic = currentInputConnection
        if (!ownsComposing) ic?.finishComposingText()
        ic?.commitText(c.word, 1)
        ownsComposing = false
        val leftover = if (c.keyLen in 1 until composing.length) composing.substring(c.keyLen) else ""
        composing.setLength(0)
        composing.append(leftover)
        updateComposing()
    }

    /** Settle whatever is pending: pinyin types its letters as-is, Japanese resolves a trailing
     *  lone "n" to ん (anything else stays literal), Korean composes its jamo into blocks. */
    private fun commitComposingRaw() {
        if (composing.isEmpty()) return
        val pending = composing.toString()
        composing.setLength(0)
        decomposed = null      // what is left of a taken-apart syllable stays, as typed text
        weEmptiedField = false
        val text = when {
            japaneseActive() -> {
                val settled = KanaEngine.flush(pending)
                if (lang == Lang.KATAKANA) KanaEngine.toKatakana(settled) else settled
            }
            koreanActive() -> HangulEngine.compose(pending)
            else -> pending
        }
        val ic = currentInputConnection
        if (!ownsComposing) ic?.finishComposingText()
        ic?.commitText(text, 1)
        ownsComposing = false
        showClipboardStrip()
    }

    /**
     * The buffer was emptied by a DELETE, not a commit, so take the underlined text off the
     * screen as well. updateComposing's empty case calls finishComposingText, which by definition
     * KEEPS the composing text as ordinary typed text: right after a commit that is a no-op, but
     * after a backspace it left the deleted letter behind (pinyin "n", a lone jamo ㅎ), and it
     * took a second press to remove. Only empties the region when it is ours: emptying an
     * app's composing region would delete the app's text.
     */
    private fun discardComposing() {
        val ic = currentInputConnection
        if (ownsComposing) ic?.setComposingText("", 1)
        ic?.finishComposingText()
        ownsComposing = false
        showClipboardStrip()
    }

    /** Drop the buffer without typing anything (new field, or the keyboard was hidden). */
    private fun clearComposing() {
        decomposed = null
        if (composing.isEmpty()) return
        composing.setLength(0)
        currentInputConnection?.finishComposingText()
        ownsComposing = false
        showClipboardStrip()
    }

    /**
     * Put the clipboard strip back in the top slot once we're done composing. The chips are only
     * rebuilt when the strip actually comes back (or [refresh] asks): in Japanese and Korean
     * every keypress settles the buffer, and rebuilding the chips each time (re-reading the
     * clipboard and history) made typing lag.
     */
    private fun showClipboardStrip(refresh: Boolean = false) {
        if (!::topStrip.isInitialized) return
        val swappedIn = !::root.isInitialized || root.getChildAt(0) !== topStrip
        setStrip(topStrip)
        if (swappedIn || refresh) topStrip.refresh(hideChips = passwordField)
    }

    private fun backspace() {
        val ic = currentInputConnection ?: return
        // In a password field, read nothing, not even the character going: the editor deletes
        // the character before the cursor, or the selection, itself.
        if (passwordField) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            return
        }
        val selected = ic.getSelectedText(0)
        // With a selection this is the text in front of it; otherwise it ends with the character
        // about to go. One read serves both the restore and recognising the spot next time.
        val before = ic.getTextBeforeCursor(DeleteBurst.CONTEXT, 0)
        if (selected.isNullOrEmpty()) {
            when {
                // The app won't say what is there: the spot can't be recognised, so close the run,
                // and delete one whole code point so an emoji is never cut in half.
                before == null -> {
                    endDeleteBurst()
                    ic.deleteSurroundingTextInCodePoints(1, 0)
                }
                before.isNotEmpty() -> {
                    // One whole character as the user sees it: an emoji (a surrogate pair, a
                    // skin tone, a family joined with ZWJ) or a letter with its accent. Deleting
                    // one UTF-16 unit left half an emoji behind, shown as a broken character.
                    val n = lastGraphemeLength(before)
                    noteDelete(before.subSequence(before.length - n, before.length), DeleteBurst.Kind.SINGLE, before)
                    ic.deleteSurroundingText(n, 0)
                }
            }
        } else {
            noteDelete(selected, DeleteBurst.Kind.SELECTION, before)
            deleteSelection(ic)
        }
    }

    /** UTF-16 length of the last user-perceived character in [text] (at least 1). The read window
     *  ends at the cursor, so the last character is always whole inside it. */
    private fun lastGraphemeLength(text: CharSequence): Int {
        val it = android.icu.text.BreakIterator.getCharacterInstance()
        it.setText(text.toString())
        val start = it.preceding(text.length)
        return if (start == android.icu.text.BreakIterator.DONE) text.length.coerceAtLeast(1)
        else (text.length - start).coerceAtLeast(1)
    }

    // --- bulk-delete safety net ---

    /**
     * Remember text the keyboard is about to delete. [before] is what was in front of the cursor
     * (or the selection) just before it. Once a run of deletes is big enough to be "where did my
     * text go" rather than a typo fix, offer it back. Never called in a password field.
     */
    private fun noteDelete(chunk: CharSequence, kind: DeleteBurst.Kind, before: CharSequence?) {
        if (chunk.isEmpty()) return
        // Without the text in front of the cursor the spot can't be recognised, so the run can't
        // be trusted to be one piece: close it rather than risk gluing two places together.
        if (before == null) {
            endDeleteBurst()
            return
        }
        // A delete somewhere else, or after anything changed the text, starts a new run.
        if (!deleteBurst.continues(before, kind)) endDeleteBurst()
        if (deleteBurst.isEmpty()) burstApp = currentInputEditorInfo?.packageName ?: "unknown"
        deleteBurst.record(chunk, kind, before)
        burstLastAt = System.currentTimeMillis()
        weEmptiedField = deleteBurst.clearedToFieldStart
        // The run's text is NOT copied out here: that happens once, when the run ends or the chip
        // is tapped, so a long hold does no more work per tick than the delete itself.
        if (deleteBurst.isBulk && ::topStrip.isInitialized) topStrip.setRestore(true)
    }

    /** A restore is on offer: a finished bulk run, or the run in progress being bulk. */
    private fun restoreDue(): Boolean = restorable != null || deleteBurst.isBulk

    /** Close the current run. If it was bulk, log it and keep its text as the restore offer. */
    private fun endDeleteBurst() {
        if (deleteBurst.isEmpty()) return
        if (deleteBurst.isBulk) {
            restorable = deleteBurst.text()
            DeleteLog.add(
                this,
                DeleteLog.Entry(
                    at = burstLastAt,
                    // Captured when the run started: by the time a new field closes the run,
                    // the editor info already belongs to the new app.
                    app = burstApp,
                    chars = deleteBurst.length,
                    singles = deleteBurst.singles,
                    words = deleteBurst.words,
                    selections = deleteBurst.selections
                )
            )
        }
        deleteBurst.clear()
    }

    /** Withdraw the restore offer, a bulk run still in progress included (it is logged first). */
    private fun clearRestore() {
        endDeleteBurst()
        restorable = null
        if (::topStrip.isInitialized) topStrip.setRestore(false)
    }

    /** The "Restore deleted text" chip: put back what the last bulk delete removed, at the
     *  cursor, which is where it was taken from unless the cursor has since been moved. */
    private fun restoreDeleted() {
        endDeleteBurst()   // a bulk run still in progress becomes the offer (and is logged)
        val text = restorable ?: return
        clearRestore()
        commitComposingRaw()
        commit(text)
    }

    private fun onEnter() {
        val action = currentInputEditorInfo?.imeOptions ?: 0
        val actionId = action and EditorInfo.IME_MASK_ACTION
        if (actionId != EditorInfo.IME_ACTION_NONE &&
            (action and EditorInfo.IME_FLAG_NO_ENTER_ACTION) == 0
        ) {
            // Enter is the field's action (send, go, search, done): the message is leaving, so
            // stop offering text deleted from it, or one tap would put it into the next message.
            clearRestore()
            currentInputConnection?.performEditorAction(actionId)
        } else {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        }
    }

    private fun toggleShift() {
        // tap = shift once; quick double handled simply: if already shifted, caps-lock.
        if (shifted && !capsLock) capsLock = true
        else if (capsLock) { capsLock = false; shifted = false }
        else shifted = true
        applyShift()
    }

    private fun applyShift() {
        keyboardView.shifted = shifted || capsLock
    }

    /** The bottom-left 123/ABC key: a plain toggle between letters and the numbers/
     *  symbols page 1. Never advances to the extra symbol pages. */
    private fun toggleNumbers() {
        mode = if (mode == Mode.LETTERS) Mode.SYMBOLS else Mode.LETTERS
        applyLayout()
    }

    /** The row-3 "=\<" / "?123" key: flips between the two extra symbol pages. It only
     *  appears on symbol pages, so it just swaps page 1 <-> page 2 (back to letters is
     *  the 123/ABC key's job). */
    private fun nextSymbolPage() {
        mode = if (mode == Mode.SYMBOLS) Mode.SYMBOLS2 else Mode.SYMBOLS
        applyLayout()
    }

    /** Long-pressing the globe opens the picker, so any mode is one tap away rather than several
     *  long-presses of a cycle. */
    private fun showLanguagePicker() {
        setBody(
            LanguagePickerView(
                this, dark,
                current = lang,
                onPick = { selectLanguage(it) },
                onBack = { setBody(keyboardView) }
            )
        )
    }

    /** Picked from the in-app globe list: switch, then tell the system so its own input-language
     *  list agrees with what the keyboard is actually doing. */
    private fun selectLanguage(choice: Lang) {
        applyLanguage(choice)
        announceSubtype(choice)
    }

    private fun applyLanguage(choice: Lang) {
        lang = choice
        // Read the pinyin dictionary the first time Chinese is chosen, so a session that never
        // uses it pays nothing.
        if (lang == Lang.PINYIN) PinyinEngine.ensureLoaded(this) { onDictionaryLoaded() }
        mode = Mode.LETTERS
        // The system can switch our subtype while the keyboard is hidden, before the input view
        // has ever been built, so only re-lay-out when there is something to lay out. The picker
        // path always has a view; this guard is for the system-driven one.
        if (::keyboardView.isInitialized) applyLayout()   // also restores the key grid as the body
    }

    /**
     * The system switched our subtype (its own language switcher, or the keyboard picker). Follow
     * it, so the two never disagree. Before this existed the declared subtypes were decorative:
     * choosing one did nothing, because the service never read them.
     */
    override fun onCurrentInputMethodSubtypeChanged(newSubtype: InputMethodSubtype) {
        super.onCurrentInputMethodSubtypeChanged(newSubtype)
        val choice = langForSubtype(newSubtype) ?: return
        // Also the loop-breaker: selectLanguage set [lang] before telling the system, so the
        // change notification it causes comes back in already matching and stops here.
        if (choice == lang) return
        commitComposingRaw()   // never carry a half-composed buffer into a different script
        applyLanguage(choice)
    }

    /** The mode a subtype stands for, from its `mode=` extra value. Null for anything we do not
     *  recognise, including another IME's subtype, so an unexpected value is ignored rather than
     *  switching the keyboard to something arbitrary. */
    private fun langForSubtype(subtype: InputMethodSubtype?): Lang? {
        val mode = subtype?.getExtraValueOf(EXTRA_MODE) ?: return null
        return Lang.entries.firstOrNull { it.name == mode }
    }

    private fun myInputMethodInfo(): InputMethodInfo? =
        inputMethodManager?.inputMethodList?.firstOrNull { it.packageName == packageName }

    private fun subtypeFor(info: InputMethodInfo, choice: Lang): InputMethodSubtype? {
        for (i in 0 until info.subtypeCount) {
            val subtype = info.getSubtypeAt(i)
            if (subtype.getExtraValueOf(EXTRA_MODE) == choice.name) return subtype
        }
        return null
    }

    /**
     * Tell the system which subtype we switched to, so Settings and the system language switcher
     * show the current mode instead of a stale one.
     *
     * Needs API 28. On 26/27 the in-app picker still works and the system list still switches the
     * keyboard (that direction is [onCurrentInputMethodSubtypeChanged], which is older); only this
     * one direction is missing there, so the system label can lag on those two versions.
     */
    private fun announceSubtype(choice: Lang) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val info = myInputMethodInfo() ?: return
        val subtype = subtypeFor(info, choice) ?: return
        try {
            // info.id rather than a hand-built ComponentName: it is the exact id the system
            // registered us under, so there is no chance of the two spellings disagreeing.
            switchInputMethod(info.id, subtype)
        } catch (_: Throwable) {
            // A ROM that refuses the switch must not take the keyboard down with it; the in-app
            // mode has already changed and typing carries on regardless.
        }
    }

    private fun showEmoji() {
        val emojiView = EmojiView(
            this, dark,
            onEmoji = { commit(it) },
            onBack = { setBody(keyboardView) }
        )
        setBody(emojiView)
    }

    private fun showClipboard() {
        // The strip already hides copied text in a password field; the full panel listed it all
        // anyway. Keep the history out of login screens entirely.
        if (passwordField) {
            android.widget.Toast.makeText(
                this, "Clipboard is hidden in password fields", android.widget.Toast.LENGTH_SHORT
            ).show()
            return
        }
        // Fold the live system clipboard into our saved history, then show the panel.
        captureClip()
        topStrip.refresh(hideChips = passwordField)
        val view = ClipboardView(
            this, dark,
            onPaste = { commitComposingRaw(); commit(it); setBody(keyboardView) },
            onClearAll = { ClipboardStore.clear(this); topStrip.refresh(hideChips = passwordField); setBody(keyboardView) },
            onBack = { setBody(keyboardView) }
        )
        setBody(view)
    }

    private fun applyLayout() {
        // A numeric / phone field gets a dedicated number pad, no letters to wade through.
        if (numPad != NumPad.NONE) {
            keyboardView.layout =
                if (numPad == NumPad.PHONE) Layouts.phonePad() else Layouts.numericPad()
            if (::root.isInitialized) setBody(keyboardView)
            return
        }
        // Narrow (1x) vs. wide (1.5x) modifier keys, per the user's setup-screen toggle.
        val mw = if (KeyboardPrefs.narrowModifiers(this)) Layouts.NARROW_MOD else Layouts.WIDE_MOD
        keyboardView.layout = when (mode) {
            Mode.SYMBOLS -> Layouts.symbols(mw)
            Mode.SYMBOLS2 -> Layouts.symbols2(mw)
            // Russian and Korean have their own key faces (Cyrillic, jamo). The rest type on the
            // QWERTY letters, pinyin and romaji included, and differ only in how the keys are
            // routed. The space-bar label comes from the mode itself.
            Mode.LETTERS -> when (lang) {
                Lang.RUSSIAN -> Layouts.russian(mw, lang.label)
                Lang.KOREAN -> Layouts.korean(mw, lang.label)
                else -> Layouts.english(mw, lang.label)
            }
        }
        applyShift()
        // Make sure the keyboard (not an emoji/clipboard panel) is the visible body.
        if (::root.isInitialized) setBody(keyboardView)
    }

    private fun haptic() {
        if (!KeyboardPrefs.vibrationEnabled(this)) return
        if (::keyboardView.isInitialized &&
            keyboardView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        ) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator?.vibrate(VibrationEffect.createOneShot(12, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            @Suppress("DEPRECATION") vibrator?.vibrate(12)
        }
    }
}
