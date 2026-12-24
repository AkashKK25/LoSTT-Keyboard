package com.parakeet.voicekeyboard.ime

import android.content.Context
import android.content.SharedPreferences
import com.parakeet.voicekeyboard.text.EmojiRanking

/** Keyboard options chosen in the app, plus emoji usage. Shares the app's preference file. */
class KeyboardPrefs(context: Context) {

    val raw: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var numberRow: Boolean
        get() = raw.getBoolean(KEY_NUMBER_ROW, false)
        set(value) = raw.edit().putBoolean(KEY_NUMBER_ROW, value).apply()

    var fullEmojiPicker: Boolean
        get() = raw.getBoolean(KEY_FULL_EMOJI, false)
        set(value) = raw.edit().putBoolean(KEY_FULL_EMOJI, value).apply()

    fun recordEmoji(emoji: String) {
        val stored = raw.getString(KEY_EMOJI_USAGE, "").orEmpty()
        raw.edit().putString(KEY_EMOJI_USAGE, EmojiRanking.record(stored, emoji)).apply()
    }

    fun mostUsedEmojis(): List<String> =
        EmojiRanking.ranked(raw.getString(KEY_EMOJI_USAGE, "").orEmpty())

    companion object {
        private const val PREFS_NAME = "parakeet_prefs"
        const val KEY_NUMBER_ROW = "number_row"
        const val KEY_FULL_EMOJI = "full_emoji_picker"
        private const val KEY_EMOJI_USAGE = "emoji_usage"
    }
}
