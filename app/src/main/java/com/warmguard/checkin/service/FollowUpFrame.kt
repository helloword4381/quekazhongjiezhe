package com.warmguard.checkin.service

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout
import kotlin.math.roundToInt

/** Keep the card centered when the overlay is resized or rotated. */
class FollowUpFrame(context: Context, attrs: AttributeSet) : FrameLayout(context, attrs) {
    override fun onFinishInflate() {
        super.onFinishInflate()
        // The equivalent XML attribute is ignored on Android 8–11.
        getChildAt(0).clipToOutline = true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val density = resources.displayMetrics.density
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val margins = (16 * density).roundToInt() * 2
        val cap = (384 * density).roundToInt()
        val card = getChildAt(0)
        card.layoutParams.width = (width - margins).coerceIn(0, cap)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
