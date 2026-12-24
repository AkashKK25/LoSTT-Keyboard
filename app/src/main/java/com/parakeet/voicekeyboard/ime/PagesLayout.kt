package com.parakeet.voicekeyboard.ime

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout

/**
 * Stacks the keyboard pages. The first child (the voice page) alone decides the height and every
 * other page is measured to exactly that size, so switching pages never resizes the app above.
 * The first child must stay VISIBLE or INVISIBLE, never GONE.
 */
class PagesLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val reference = getChildAt(0)
        if (reference == null) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val width = View.MeasureSpec.getSize(widthMeasureSpec)
        val exactWidth = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
        reference.measure(
            exactWidth,
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val height = reference.measuredHeight
        val exactHeight = View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
        for (i in 1 until childCount) {
            val child = getChildAt(i)
            if (child.visibility != View.GONE) child.measure(exactWidth, exactHeight)
        }
        setMeasuredDimension(width, height)
    }
}
