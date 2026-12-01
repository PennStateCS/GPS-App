package app.surrealar.ui.components

import android.content.Context
import android.util.AttributeSet
import androidx.core.widget.NestedScrollView

/**
 * A [NestedScrollView] that wraps its content up to [maxHeightPx] and then scrolls. Used by the GNSS
 * status drawer, which drops down from the toolbar: it wraps short content tightly but never grows
 * past the room available below the toolbar (the caller sets [maxHeightPx] from the screen height
 * minus the anchor), scrolling the overflow instead of running off-screen. [maxHeightPx] <= 0 means
 * no cap (ordinary NestedScrollView behaviour).
 */
class MaxHeightNestedScrollView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0,
) : NestedScrollView(context, attrs, defStyleAttr) {

    var maxHeightPx: Int = 0
        set(value) { if (field != value) { field = value; requestLayout() } }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val spec = if (maxHeightPx > 0)
            MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
        else heightMeasureSpec
        super.onMeasure(widthMeasureSpec, spec)
    }
}
