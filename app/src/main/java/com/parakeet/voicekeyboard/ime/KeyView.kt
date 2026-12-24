package com.parakeet.voicekeyboard.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import androidx.core.content.ContextCompat
import com.parakeet.voicekeyboard.R

/**
 * One keyboard key. It draws its own background, label and icon so that every key on every page
 * looks the same and punctuation sits exactly in the middle. The view can be larger than the
 * painted key ([insetX] / [insetY]), which leaves no untouchable gaps between keys.
 */
class KeyView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    enum class Style { NORMAL, ACTIVE, LOCKED, BARE, RAISED }

    private val density = resources.displayMetrics.density
    private val background2 = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val bounds = Rect()
    private val rect = RectF()

    var label: String = ""
        set(value) {
            field = value
            invalidate()
        }

    /** Small grey character in the corner (the long-press digit). */
    var hint: String = ""
        set(value) {
            field = value
            invalidate()
        }

    var icon: Drawable? = null
        set(value) {
            field = value?.mutate()
            invalidate()
        }

    var style: Style = Style.NORMAL
        set(value) {
            field = value
            invalidate()
        }

    var textSizeDp: Float = 20f
        set(value) {
            field = value
            invalidate()
        }

    var iconSizeDp: Float = 22f
    var insetX: Int = 0
    var insetY: Int = 0

    /** Grey instead of white label and icon. */
    var muted: Boolean = false

    init {
        isClickable = true
        isFocusable = true
        if (attrs != null) {
            val a = context.obtainStyledAttributes(attrs, R.styleable.KeyView)
            label = a.getString(R.styleable.KeyView_keyLabel).orEmpty()
            val iconRes = a.getResourceId(R.styleable.KeyView_keyIcon, 0)
            if (iconRes != 0) icon = ContextCompat.getDrawable(context, iconRes)
            textSizeDp = a.getDimension(R.styleable.KeyView_keyTextSize, 20f * density) / density
            iconSizeDp = a.getDimension(R.styleable.KeyView_keyIconSize, 22f * density) / density
            muted = a.getBoolean(R.styleable.KeyView_keyMuted, false)
            insetX = a.getDimensionPixelSize(R.styleable.KeyView_keyInsetX, 0)
            insetY = a.getDimensionPixelSize(R.styleable.KeyView_keyInsetY, 0)
            a.recycle()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val fallback = (36 * density).toInt()
        setMeasuredDimension(
            resolveSize(fallback, widthMeasureSpec),
            resolveSize(fallback, heightMeasureSpec),
        )
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (contentDescription == null) info.text = label
    }

    override fun onDraw(canvas: Canvas) {
        rect.set(
            insetX.toFloat(),
            insetY.toFloat(),
            (width - insetX).toFloat(),
            (height - insetY).toFloat(),
        )
        val fill = when {
            isPressed -> R.color.kb_key_pressed
            style == Style.ACTIVE -> R.color.kb_accent_dark
            style == Style.LOCKED -> R.color.kb_text_primary
            style == Style.RAISED -> R.color.kb_key_pressed
            style == Style.BARE -> 0
            else -> R.color.kb_key_bg
        }
        if (fill != 0) {
            background2.color = ContextCompat.getColor(context, fill)
            val radius = 9f * density
            canvas.drawRoundRect(rect, radius, radius, background2)
        }

        val content = ContextCompat.getColor(
            context,
            when {
                style == Style.LOCKED && !isPressed -> R.color.kb_accent_dark
                style == Style.ACTIVE -> R.color.kb_on_accent
                muted -> R.color.kb_text_secondary
                else -> R.color.kb_text_primary
            },
        )

        val drawable = icon
        if (drawable != null) {
            val size = minOf(iconSizeDp * density, rect.width(), rect.height()).toInt()
            val left = (rect.centerX() - size / 2f).toInt()
            val top = (rect.centerY() - size / 2f).toInt()
            drawable.setBounds(left, top, left + size, top + size)
            drawable.setTint(content)
            drawable.draw(canvas)
        } else if (label.isNotEmpty()) {
            drawLabel(canvas, content)
        }

        if (hint.isNotEmpty()) {
            textPaint.typeface = Typeface.DEFAULT
            textPaint.textSize = 10f * density
            textPaint.color = ContextCompat.getColor(context, R.color.kb_text_secondary)
            canvas.drawText(hint, rect.right - 6f * density, rect.top + 10f * density, textPaint)
        }
    }

    private fun drawLabel(canvas: Canvas, color: Int) {
        val single = label.length == 1
        val mark = single && !Character.isLetterOrDigit(label[0])
        textPaint.typeface = if (mark) MEDIUM else Typeface.DEFAULT
        textPaint.color = color
        // Never taller than the key, so short keys keep readable, unclipped labels.
        var size = minOf(textSizeDp * density, rect.height() * 0.75f)
        textPaint.textSize = size
        val room = rect.width() - 4f * density
        val measured = textPaint.measureText(label)
        if (measured > room && measured > 0f) {
            size *= room / measured
            textPaint.textSize = size
        }

        val x = rect.centerX()
        val baseline = if (mark) {
            // Centre the visible ink, then lean the way the mark sits in running text, so that
            // comma and apostrophe (the same shape) stay easy to tell apart.
            textPaint.getTextBounds(label, 0, label.length, bounds)
            val lean = when (label[0]) {
                '.', ',' -> 0.14f
                '\'', '"' -> -0.14f
                '_' -> 0.3f
                else -> 0f
            }
            rect.centerY() - bounds.exactCenterY() + lean * size
        } else {
            rect.centerY() - (textPaint.ascent() + textPaint.descent()) / 2f
        }
        canvas.drawText(label, x, baseline, textPaint)
    }

    private companion object {
        val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
}
