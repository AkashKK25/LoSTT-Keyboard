package com.parakeet.voicekeyboard.ime

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import com.parakeet.voicekeyboard.R
import com.parakeet.voicekeyboard.text.ShiftState

/**
 * Builds the numbers/symbols page and the QWERTY page into the containers of keyboard_view.xml.
 * The voice page stays in XML; this class never touches it.
 *
 * Key previews and long-press choices are drawn inside [root] (not in popup windows), so they are
 * always placed exactly above the pressed key.
 */
class KeyboardPages(
    private val context: Context,
    private val root: FrameLayout,
    private val host: Host,
) {

    enum class Page { VOICE, SYMBOLS, QWERTY, EMOJI }

    interface Host {
        /** Insert [text] exactly as given (no extra spaces). */
        fun onKeyText(text: String)
        fun onSpaceKey()
        fun onEnterKey()

        /** Backspace press / hold-to-repeat; return value is the touch result. */
        fun onBackspaceTouch(view: View, event: MotionEvent): Boolean
        fun onSwitchPage(page: Page)
        fun performKeyHaptic(view: View)

        /** True when the text field wants a capital letter at the cursor (start of sentence etc.). */
        fun wantsAutoCaps(): Boolean
    }

    /** A key that is being held down and has not typed yet. */
    private class Press(val commit: () -> Unit) {
        var longPress: Runnable? = null
        var choices: Choices? = null
    }

    /** The long-press bar above a key. */
    private class Choices(val view: LinearLayout, val keys: List<KeyView>, val itemWidth: Int) {
        var selected = 0
    }

    private val shift = ShiftState()
    private val letterKeys = ArrayList<KeyView>()
    private var shiftKey: KeyView? = null
    private var symbolsContainer: LinearLayout? = null
    private var qwertyContainer: LinearLayout? = null
    private var numberRow = false
    private var symbolsSubPage = 1
    private var pending: Press? = null
    private val handler = Handler(Looper.getMainLooper())
    private var preview: KeyView? = null
    private val hidePreviewRunnable = Runnable { preview?.visibility = View.INVISIBLE }

    fun build(symbols: LinearLayout, qwerty: LinearLayout, showNumberRow: Boolean) {
        symbolsContainer = symbols
        qwertyContainer = qwerty
        numberRow = showNumberRow
        buildQwerty()
        buildSymbols()
    }

    fun setNumberRow(show: Boolean) {
        if (show == numberRow) return
        numberRow = show
        dismissPopups()
        buildQwerty()
    }

    /** Called by the service whenever [page] becomes visible. */
    fun onShown(page: Page) {
        dismissPopups()
        when (page) {
            Page.QWERTY -> updateAutoShift()
            Page.SYMBOLS -> {
                if (symbolsSubPage != 1) {
                    symbolsSubPage = 1
                    buildSymbols()
                }
            }
            Page.VOICE, Page.EMOJI -> Unit
        }
    }

    fun updateAutoShift() {
        if (shift.auto(host.wantsAutoCaps())) applyShift()
    }

    /** New text field: drop a one-shot shift (caps lock is kept). */
    fun resetShift() {
        if (shift.reset()) applyShift()
    }

    /** Forget a held key without typing it, and remove any preview or choice bar. */
    fun dismissPopups() {
        pending?.let { release(it) }
        pending = null
        handler.removeCallbacks(hidePreviewRunnable)
        preview?.visibility = View.INVISIBLE
    }

    // ---------------------------------------------------------------------------------------------
    // QWERTY page

    private fun buildQwerty() {
        val container = qwertyContainer ?: return
        container.removeAllViews()
        letterKeys.clear()
        val insetY = dp(if (numberRow) 1.5f else 2.5f)

        if (numberRow) {
            val numbers = newRow(container)
            "1234567890".forEach { addCharKey(numbers, it.toString(), insetY) }
        }

        val top = newRow(container)
        "qwertyuiop".forEachIndexed { index, c ->
            val digit = if (numberRow) null else ((index + 1) % 10).toString()
            addCharKey(top, c.toString(), insetY, isLetter = true, digit = digit)
        }

        val home = newRow(container)
        addSpacer(home, 0.5f)
        "asdfghjkl".forEach { addCharKey(home, it.toString(), insetY, isLetter = true) }
        addSpacer(home, 0.5f)

        val bottomLetters = newRow(container)
        val shiftView = newKey(insetY)
        shiftView.contentDescription = "Shift"
        shiftView.setOnClickListener {
            host.performKeyHaptic(it)
            flushPending()
            shift.tap(SystemClock.elapsedRealtime())
            applyShift()
        }
        shiftKey = shiftView
        addKey(bottomLetters, shiftView, 1.5f)
        "zxcvbnm".forEach { addCharKey(bottomLetters, it.toString(), insetY, isLetter = true) }
        addBackspaceKey(bottomLetters, 1.5f, insetY)

        val bottom = newRow(container)
        addBottomRow(bottom, insetY, Page.SYMBOLS, "?123")
        applyShift()
    }

    // ---------------------------------------------------------------------------------------------
    // Numbers & symbols page

    private fun buildSymbols() {
        val container = symbolsContainer ?: return
        container.removeAllViews()
        val insetY = dp(2.5f)

        if (symbolsSubPage == 1) {
            val r0 = newRow(container)
            "1234567890".forEach { addCharKey(r0, it.toString(), insetY) }
            val r1 = newRow(container)
            listOf("@", "#", "$", "%", "&", "-", "+", "(", ")", "/")
                .forEach { addCharKey(r1, it, insetY) }
            val r2 = newRow(container)
            addTextKey(r2, "=\\<", 1.5f, insetY) {
                symbolsSubPage = 2
                buildSymbols()
            }
            listOf("*", "\"", "'", ":", ";", "!", "?").forEach { addCharKey(r2, it, insetY) }
            addBackspaceKey(r2, 1.5f, insetY)
        } else {
            val r0 = newRow(container)
            listOf("[", "]", "{", "}", "<", ">", "^", "~", "`", "\\")
                .forEach { addCharKey(r0, it, insetY) }
            val r1 = newRow(container)
            listOf("_", "=", "|", "€", "£", "¥", "°", "•", "…", "§")
                .forEach { addCharKey(r1, it, insetY) }
            val r2 = newRow(container)
            addTextKey(r2, "?123", 1.5f, insetY) {
                symbolsSubPage = 1
                buildSymbols()
            }
            listOf("©", "®", "™", "±", "×", "÷", "¿", "¡")
                .forEach { addCharKey(r2, it, insetY) }
            addBackspaceKey(r2, 1.5f, insetY)
        }

        val bottom = newRow(container)
        addBottomRow(bottom, insetY, Page.QWERTY, "ABC")
    }

    /** [switchLabel]/[switchTo]: the page key at the left end (ABC from symbols, ?123 from QWERTY). */
    private fun addBottomRow(row: LinearLayout, insetY: Int, switchTo: Page, switchLabel: String) {
        addTextKey(row, switchLabel, 1.4f, insetY) { host.onSwitchPage(switchTo) }

        val mic = newKey(insetY)
        mic.icon = ContextCompat.getDrawable(context, R.drawable.ic_mic)
        mic.style = KeyView.Style.ACTIVE
        mic.contentDescription = "Voice keyboard"
        mic.setOnClickListener {
            host.performKeyHaptic(it)
            flushPending()
            host.onSwitchPage(Page.VOICE)
        }
        addKey(row, mic, 1.2f)

        addCharKey(row, ",", insetY)

        val space = newKey(insetY)
        space.label = context.getString(R.string.key_space)
        space.textSizeDp = 13f
        space.muted = true
        attachTyping(space, previewed = false, options = null) { host.onSpaceKey() }
        addKey(row, space, 4f)

        addCharKey(row, ".", insetY)

        val enter = newKey(insetY)
        enter.icon = ContextCompat.getDrawable(context, R.drawable.ic_enter)
        enter.contentDescription = "Enter"
        enter.setOnClickListener {
            host.performKeyHaptic(it)
            flushPending()
            host.onEnterKey()
        }
        addKey(row, enter, 1.4f)
    }

    // ---------------------------------------------------------------------------------------------
    // Key factories

    private fun dp(value: Float): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()

    private fun newRow(container: LinearLayout): LinearLayout {
        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL
        row.isBaselineAligned = false
        container.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return row
    }

    private fun newKey(insetY: Int): KeyView {
        val key = KeyView(context)
        key.insetX = dp(2f)
        key.insetY = insetY
        return key
    }

    private fun addKey(row: LinearLayout, view: View, weight: Float) {
        row.addView(view, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight))
    }

    private fun addSpacer(row: LinearLayout, weight: Float) {
        addKey(row, View(context), weight)
    }

    private fun addTextKey(
        row: LinearLayout,
        label: String,
        weight: Float,
        insetY: Int,
        onClick: () -> Unit,
    ) {
        val key = newKey(insetY)
        key.label = label
        key.textSizeDp = 14f
        key.setOnClickListener {
            host.performKeyHaptic(it)
            flushPending()
            onClick()
        }
        addKey(row, key, weight)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun addBackspaceKey(row: LinearLayout, weight: Float, insetY: Int) {
        val key = newKey(insetY)
        key.icon = ContextCompat.getDrawable(context, R.drawable.ic_backspace)
        key.contentDescription = "Backspace"
        key.setOnTouchListener { v, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) flushPending()
            host.onBackspaceTouch(v, event)
        }
        addKey(row, key, weight)
    }

    private fun addCharKey(
        row: LinearLayout,
        value: String,
        insetY: Int,
        isLetter: Boolean = false,
        digit: String? = null,
    ) {
        val key = newKey(insetY)
        if (isLetter) {
            letterKeys.add(key)
            key.tag = value
        }
        key.label = if (isLetter) cased(value) else value
        key.hint = digit.orEmpty()

        val accents = if (isLetter) ACCENTS[value].orEmpty() else emptyList()
        val options = listOfNotNull(digit) + accents
        attachTyping(key, previewed = true, options = options.ifEmpty { null }) {
            typeText(key.label, isLetter)
        }
        addKey(row, key, 1f)
    }

    // ---------------------------------------------------------------------------------------------
    // Touch handling: keys type on release, or as soon as the next key goes down (fast typing).

    @SuppressLint("ClickableViewAccessibility")
    private fun attachTyping(
        key: KeyView,
        previewed: Boolean,
        options: List<String>?,
        commit: () -> Unit,
    ) {
        var press: Press? = null
        // Only reached through accessibility services: the touch listener handles real touches.
        key.setOnClickListener { commit() }
        key.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    flushPending()
                    val current = Press(commit)
                    press = current
                    pending = current
                    v.isPressed = true
                    host.performKeyHaptic(v)
                    if (previewed) showPreview(key, key.label)
                    if (options != null) {
                        val runnable = Runnable {
                            preview?.visibility = View.INVISIBLE
                            current.choices = showChoices(key, options)
                        }
                        current.longPress = runnable
                        handler.postDelayed(runnable, LONG_PRESS_MS)
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    press?.choices?.let { select(it, event.rawX) }
                }
                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    press?.let { if (pending === it) flushPending() }
                    press = null
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    press?.let {
                        release(it)
                        if (pending === it) pending = null
                    }
                    press = null
                    preview?.visibility = View.INVISIBLE
                }
            }
            true
        }
    }

    /** Types the held key (or its highlighted choice) now. */
    private fun flushPending() {
        val press = pending ?: return
        pending = null
        val choices = press.choices
        val chosen = choices?.let { it.keys[it.selected].label }
        release(press)
        if (chosen != null) typeText(chosen, chosen.first().isLetter()) else press.commit()
        // Leave the preview up for a moment so that quick taps can still be seen.
        handler.removeCallbacks(hidePreviewRunnable)
        handler.postDelayed(hidePreviewRunnable, PREVIEW_LINGER_MS)
    }

    private fun release(press: Press) {
        press.longPress?.let { handler.removeCallbacks(it) }
        press.longPress = null
        press.choices?.let { root.removeView(it.view) }
        press.choices = null
    }

    // ---------------------------------------------------------------------------------------------
    // Typing, shift, previews

    private fun cased(value: String): String = when {
        shift.mode == ShiftState.Mode.OFF -> value
        value == "ß" -> "ẞ"
        else -> value.uppercase()
    }

    private fun typeText(text: String, isLetter: Boolean) {
        host.onKeyText(text)
        if (isLetter && shift.onLetterTyped()) applyShift()
    }

    private fun applyShift() {
        for (key in letterKeys) {
            val base = key.tag as? String ?: continue
            key.label = cased(base)
        }
        val key = shiftKey ?: return
        val iconRes: Int
        when (shift.mode) {
            ShiftState.Mode.OFF -> {
                key.style = KeyView.Style.NORMAL
                iconRes = R.drawable.ic_shift
            }
            ShiftState.Mode.ONCE -> {
                key.style = KeyView.Style.ACTIVE
                iconRes = R.drawable.ic_shift_on
            }
            ShiftState.Mode.LOCK -> {
                key.style = KeyView.Style.LOCKED
                iconRes = R.drawable.ic_shift_lock
            }
        }
        key.icon = ContextCompat.getDrawable(context, iconRes)
    }

    /** Position of [anchor]'s top-left corner inside [root]. */
    private fun positionInRoot(anchor: View): IntArray {
        val anchorAt = IntArray(2)
        val rootAt = IntArray(2)
        anchor.getLocationInWindow(anchorAt)
        root.getLocationInWindow(rootAt)
        return intArrayOf(anchorAt[0] - rootAt[0], anchorAt[1] - rootAt[1])
    }

    private fun showPreview(anchor: View, text: String) {
        handler.removeCallbacks(hidePreviewRunnable)
        val width = maxOf(anchor.width, dp(46f))
        val height = dp(52f)
        var view = preview
        if (view == null) {
            view = KeyView(context)
            view.style = KeyView.Style.RAISED
            view.textSizeDp = 30f
            view.isClickable = false
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            root.addView(view, FrameLayout.LayoutParams(width, height))
            preview = view
        } else if (view.layoutParams.width != width) {
            view.layoutParams = FrameLayout.LayoutParams(width, height)
        }
        val at = positionInRoot(anchor)
        view.label = text
        view.translationX = (at[0] + anchor.width / 2 - width / 2)
            .coerceIn(0, maxOf(0, root.width - width)).toFloat()
        view.translationY = maxOf(0, at[1] - height).toFloat()
        view.visibility = View.VISIBLE
        view.bringToFront()
    }

    private fun showChoices(anchor: View, options: List<String>): Choices {
        val bar = LinearLayout(context)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.setBackgroundResource(R.drawable.bg_choices)
        val padding = dp(4f)
        bar.setPadding(padding, padding, padding, padding)

        val itemWidth = minOf(dp(40f), (root.width - 2 * padding) / options.size)
        val keys = options.map { option ->
            val item = KeyView(context)
            item.label = if (option.first().isLetter()) cased(option) else option
            item.textSizeDp = 22f
            item.style = KeyView.Style.BARE
            bar.addView(item, LinearLayout.LayoutParams(itemWidth, dp(46f)))
            item
        }
        keys[0].style = KeyView.Style.ACTIVE

        val width = itemWidth * options.size + 2 * padding
        val height = dp(46f) + 2 * padding
        root.addView(bar, FrameLayout.LayoutParams(width, height))
        val at = positionInRoot(anchor)
        // The first (default) choice starts above the finger where there is room.
        bar.translationX = (at[0] + anchor.width / 2 - itemWidth / 2 - padding)
            .coerceIn(0, maxOf(0, root.width - width)).toFloat()
        bar.translationY = maxOf(0, at[1] - height).toFloat()
        return Choices(bar, keys, itemWidth)
    }

    /** Highlights the choice under the finger. */
    private fun select(choices: Choices, rawX: Float) {
        val at = IntArray(2)
        root.getLocationOnScreen(at)
        val left = at[0] + choices.view.translationX + choices.view.paddingLeft
        val index = ((rawX - left) / choices.itemWidth).toInt().coerceIn(0, choices.keys.size - 1)
        if (index == choices.selected) return
        choices.keys[choices.selected].style = KeyView.Style.BARE
        choices.keys[index].style = KeyView.Style.ACTIVE
        choices.selected = index
    }

    companion object {
        private const val LONG_PRESS_MS = 350L
        private const val PREVIEW_LINGER_MS = 60L

        private val ACCENTS: Map<String, List<String>> = mapOf(
            "a" to listOf("à", "á", "â", "ä", "ã", "å", "æ", "ā"),
            "c" to listOf("ç", "ć", "č"),
            "d" to listOf("ð"),
            "e" to listOf("è", "é", "ê", "ë", "ē", "ę"),
            "i" to listOf("ì", "í", "î", "ï", "ī"),
            "l" to listOf("ł"),
            "n" to listOf("ñ", "ń"),
            "o" to listOf("ò", "ó", "ô", "ö", "õ", "ø", "œ", "ō"),
            "s" to listOf("ß", "š", "ś"),
            "u" to listOf("ù", "ú", "û", "ü", "ū"),
            "y" to listOf("ý", "ÿ"),
            "z" to listOf("ž", "ź", "ż"),
        )
    }
}
