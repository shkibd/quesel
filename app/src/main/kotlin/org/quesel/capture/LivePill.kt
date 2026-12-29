package org.quesel.capture

import android.annotation.SuppressLint
import android.content.Context
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import com.google.android.material.button.MaterialButton
import org.quesel.R
import org.quesel.ui.dp

/** The window of live translation's bar. */
@SuppressLint("ViewConstructor") // never in a layout file
internal class LivePill(themed: Context, private val onOutside: () -> Unit) : FrameLayout(themed) {
    // Only that the app under it was touched; Android does not say where.
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) { onOutside(); return true }
        return super.dispatchTouchEvent(e)
    }

    /**
     * Android first offers a window that wraps its content the width of a dialog, and gives it more
     * only when it says that this is too little. A row of buttons does not: it squeezes the last one.
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), heightMeasureSpec)
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED || measuredWidth <= MeasureSpec.getSize(widthMeasureSpec)) return
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        setMeasuredDimension(measuredWidth or View.MEASURED_STATE_TOO_SMALL, measuredHeight)
    }
}

/** The model that [LiveOffer] offers, in the bar beside the language. */
@SuppressLint("ViewConstructor") // never in a layout file
internal class LiveOfferButton(context: Context) : MaterialButton(context, null, androidx.appcompat.R.attr.borderlessButtonStyle) {
    init {
        setIconResource(R.drawable.ic_download)
        iconPadding = context.dp(8)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        visibility = View.GONE
    }

    fun offer(text: String?, description: String?, room: Int, onTap: (() -> Unit)?) {
        visibility = if (text == null) View.GONE else View.VISIBLE
        maxWidth = room
        this.text = text; contentDescription = description
        isEnabled = onTap != null
        setOnClickListener { onTap?.invoke() }
    }
}
