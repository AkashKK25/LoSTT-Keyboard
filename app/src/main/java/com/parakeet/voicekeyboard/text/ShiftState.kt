package com.parakeet.voicekeyboard.text

/** Shift / caps lock behaviour of the letter keyboard. */
class ShiftState {

    enum class Mode { OFF, ONCE, LOCK }

    var mode = Mode.OFF
        private set

    /** True when ONCE was switched on by auto-capitalisation rather than by the user. */
    private var automatic = false
    private var lastTapAt = NO_TAP

    /** The shift key was tapped. Two quick taps always lock, whatever state the first one found. */
    fun tap(nowMs: Long) {
        val doubleTap = lastTapAt != NO_TAP && nowMs - lastTapAt < DOUBLE_TAP_MS
        lastTapAt = nowMs
        automatic = false
        mode = when {
            mode == Mode.LOCK -> {
                lastTapAt = NO_TAP
                Mode.OFF
            }
            doubleTap -> {
                lastTapAt = NO_TAP
                Mode.LOCK
            }
            mode == Mode.OFF -> Mode.ONCE
            else -> Mode.OFF
        }
    }

    /** A letter was typed. Returns true if the mode changed. */
    fun onLetterTyped(): Boolean {
        lastTapAt = NO_TAP
        if (mode != Mode.ONCE) return false
        mode = Mode.OFF
        automatic = false
        return true
    }

    /** Follow the text field's wish for a capital at the cursor. Returns true if the mode changed. */
    fun auto(wantsCaps: Boolean): Boolean {
        if (mode == Mode.OFF && wantsCaps) {
            mode = Mode.ONCE
            automatic = true
            return true
        }
        if (mode == Mode.ONCE && automatic && !wantsCaps) {
            mode = Mode.OFF
            automatic = false
            return true
        }
        return false
    }

    /** A new text field: drop a one-shot shift, keep caps lock. Returns true if the mode changed. */
    fun reset(): Boolean {
        lastTapAt = NO_TAP
        if (mode != Mode.ONCE) return false
        mode = Mode.OFF
        automatic = false
        return true
    }

    private companion object {
        const val NO_TAP = -1L
        const val DOUBLE_TAP_MS = 400L
    }
}
