package com.parakeet.voicekeyboard.text

/** Ranks emojis by how often they are used. Stored as one "emoji TAB count" line each. */
object EmojiRanking {

    /** Widely used emojis that fill the "Most used" list before there is any history. */
    val STARTERS: List<String> = listOf(
        "😂", "❤️", "🤣", "👍", "😭", "🙏", "😘", "🥰",
        "😍", "😊", "🎉", "😁", "💕", "🥺", "😅", "🔥",
        "☺️", "🤦", "🤷", "🙄", "😆", "🤗", "😉", "🎂",
        "🤔", "👏", "🙂", "😳", "🥳", "😎", "👌", "💜",
    )

    private const val LIMIT = 32
    private const val MAX_STORED = 200

    /** Entries in most-recently-used order. */
    fun parse(stored: String): LinkedHashMap<String, Int> {
        val result = LinkedHashMap<String, Int>()
        for (line in stored.split('\n')) {
            val tab = line.indexOf('\t')
            if (tab <= 0) continue
            val count = line.substring(tab + 1).toIntOrNull() ?: continue
            result[line.substring(0, tab)] = count
        }
        return result
    }

    fun record(stored: String, emoji: String): String {
        val old = parse(stored)
        val updated = LinkedHashMap<String, Int>()
        updated[emoji] = (old[emoji] ?: 0) + 1
        for ((key, value) in old) {
            if (key != emoji && updated.size < MAX_STORED) updated[key] = value
        }
        return updated.entries.joinToString("\n") { "${it.key}\t${it.value}" }
    }

    /** Most used first (ties: most recent first), topped up with [STARTERS]. */
    fun ranked(stored: String): List<String> {
        val used = parse(stored).entries.sortedByDescending { it.value }.map { it.key }
        return (used + STARTERS).distinct().take(LIMIT)
    }
}
