package com.parakeet.voicekeyboard.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import androidx.emoji2.emojipicker.EmojiPickerView
import androidx.emoji2.emojipicker.RecentEmojiProvider
import com.parakeet.voicekeyboard.R

/**
 * The emoji page, either the compact built-in set or Android's full picker (AndroidX). Both list
 * the most used emojis first. The page is built the first time it is opened.
 */
class EmojiKeyboard(
    private val context: Context,
    private val container: LinearLayout,
    private val prefs: KeyboardPrefs,
    private val host: KeyboardPages.Host,
) {

    private var builtFull: Boolean? = null
    private var tabs: List<KeyView> = emptyList()
    private var grid: GridView? = null
    private var picker: EmojiPickerView? = null
    private val glyphPaint = Paint()
    private val categories: List<List<String>> by lazy {
        EmojiData.CATEGORIES.map { (_, emojis) -> emojis.filter { glyphPaint.hasGlyph(it) } }
    }
    private val adapter = EmojiAdapter()

    private val recentProvider = object : RecentEmojiProvider {
        override fun recordSelection(emoji: String) {
            // Recorded in type(), which both pickers go through.
        }

        override suspend fun getRecentEmojiList(): List<String> = prefs.mostUsedEmojis()
    }

    /** Called each time the page becomes visible. */
    fun onShown() {
        val full = prefs.fullEmojiPicker
        if (builtFull != full) {
            build(full)
            return
        }
        if (full) {
            // Re-rank, once the picker has finished loading.
            picker?.let { if (it.childCount > 0) it.setRecentEmojiProvider(recentProvider) }
        } else {
            selectTab(0)
        }
    }

    private fun build(full: Boolean) {
        container.removeAllViews()
        grid = null
        picker = null
        tabs = emptyList()
        if (full) buildFull() else buildCompact()
        builtFull = full
    }

    private fun dp(value: Float): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()

    // ---------------------------------------------------------------------------------------------
    // Compact set: category tabs, scrolling grid, bottom row

    private fun buildCompact() {
        container.orientation = LinearLayout.VERTICAL

        val tabRow = LinearLayout(context)
        val icons = listOf("🕘") + EmojiData.CATEGORIES.map { it.first }
        tabs = icons.mapIndexed { index, icon ->
            val tab = KeyView(context)
            tab.label = icon
            tab.textSizeDp = 16f
            tab.style = KeyView.Style.BARE
            tab.insetX = dp(2f)
            tab.contentDescription = if (index == 0) "Most used" else "Emoji category $icon"
            tab.setOnClickListener {
                host.performKeyHaptic(it)
                selectTab(index)
            }
            tabRow.addView(tab, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            tab
        }
        container.addView(
            tabRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(30f)),
        )

        val view = GridView(context)
        view.numColumns = 8
        view.stretchMode = GridView.STRETCH_COLUMN_WIDTH
        view.selector = ColorDrawable(Color.TRANSPARENT)
        view.adapter = adapter
        grid = view
        container.addView(
            view,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
        )

        val bottom = LinearLayout(context)
        addRowKey(bottom, abcKey(), 1.4f)
        addRowKey(bottom, micKey(), 1.2f)
        addRowKey(bottom, spaceKey(), 4f)
        addRowKey(bottom, backspaceKey(), 1.4f)
        container.addView(
            bottom,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40f)),
        )
        selectTab(0)
    }

    private fun addRowKey(row: LinearLayout, key: KeyView, weight: Float) {
        row.addView(key, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight))
    }

    private fun selectTab(index: Int) {
        tabs.forEachIndexed { i, tab ->
            tab.style = if (i == index) KeyView.Style.ACTIVE else KeyView.Style.BARE
        }
        adapter.emojis = if (index == 0) {
            prefs.mostUsedEmojis().filter { glyphPaint.hasGlyph(it) }
        } else {
            categories[index - 1]
        }
        adapter.notifyDataSetChanged()
        grid?.setSelection(0)
    }

    private inner class EmojiAdapter : BaseAdapter() {
        var emojis: List<String> = emptyList()

        override fun getCount(): Int = emojis.size
        override fun getItem(position: Int): Any = emojis[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val key = convertView as? KeyView ?: KeyView(context).apply {
                style = KeyView.Style.BARE
                textSizeDp = 24f
                layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(38f))
            }
            val emoji = emojis[position]
            key.label = emoji
            key.setOnClickListener {
                host.performKeyHaptic(it)
                type(emoji)
            }
            return key
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Android's full picker with a narrow key column beside it

    private fun buildFull() {
        container.orientation = LinearLayout.HORIZONTAL

        val view = EmojiPickerView(context)
        view.setRecentEmojiProvider(recentProvider)
        view.setOnEmojiPickedListener { item ->
            host.performKeyHaptic(view)
            type(item.emoji)
        }
        picker = view
        container.addView(
            view,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f),
        )

        val column = LinearLayout(context)
        column.orientation = LinearLayout.VERTICAL
        for (key in listOf(abcKey(), micKey(), spaceKey(), backspaceKey())) {
            column.addView(
                key,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
            )
        }
        container.addView(
            column,
            LinearLayout.LayoutParams(dp(46f), ViewGroup.LayoutParams.MATCH_PARENT),
        )
    }

    // ---------------------------------------------------------------------------------------------
    // Keys

    private fun key(): KeyView = KeyView(context).apply {
        insetX = dp(2f)
        insetY = dp(2f)
    }

    private fun abcKey(): KeyView = key().apply {
        label = "ABC"
        textSizeDp = 13f
        setOnClickListener {
            host.performKeyHaptic(it)
            host.onSwitchPage(KeyboardPages.Page.QWERTY)
        }
    }

    private fun micKey(): KeyView = key().apply {
        icon = ContextCompat.getDrawable(context, R.drawable.ic_mic)
        iconSizeDp = 20f
        style = KeyView.Style.ACTIVE
        contentDescription = "Voice keyboard"
        setOnClickListener {
            host.performKeyHaptic(it)
            host.onSwitchPage(KeyboardPages.Page.VOICE)
        }
    }

    private fun spaceKey(): KeyView = key().apply {
        icon = ContextCompat.getDrawable(context, R.drawable.ic_space)
        iconSizeDp = 22f
        muted = true
        contentDescription = context.getString(R.string.key_space)
        setOnClickListener {
            host.performKeyHaptic(it)
            host.onSpaceKey()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun backspaceKey(): KeyView = key().apply {
        icon = ContextCompat.getDrawable(context, R.drawable.ic_backspace)
        iconSizeDp = 20f
        contentDescription = "Backspace"
        setOnTouchListener { v: View, event: MotionEvent -> host.onBackspaceTouch(v, event) }
    }

    private fun type(emoji: String) {
        prefs.recordEmoji(emoji)
        host.onKeyText(emoji)
    }
}
