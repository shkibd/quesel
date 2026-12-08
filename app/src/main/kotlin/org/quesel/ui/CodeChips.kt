package org.quesel.ui

import android.content.res.ColorStateList
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.view.doOnLayout
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import org.quesel.Prefs
import org.quesel.R
import org.quesel.ml.Code

/**
 * The small floating chips under QR/barcode highlights, one per code. Codes found by the
 * automatic whole-screen scan stay for the whole overlay; codes found in a selection belong to
 * that area and are shown only while it is active.
 */
class CodeChips(private val activity: LensActivity, private val host: ViewGroup,
                private val lens: LensView, private val model: SelectionAreas) {
    private val auto = ArrayList<Pair<Code, View>>()
    private val autoCodes = ArrayList<Code>()
    private val enter = android.view.animation.PathInterpolator(0.05f, 0.7f, 0.1f, 1f)

    fun setAuto(codes: List<Code>) {
        auto.forEach { (_, v) -> (v.parent as? ViewGroup)?.removeView(v) }
        auto.clear(); autoCodes.clear(); autoCodes += codes
        add(codes, null)
    }

    /** Adds [codes] to [area] (null: the automatic whole-screen scan) and shows them. */
    fun add(codes: List<Code>, area: SelectionAreas.Area?) {
        val list = area?.chipViews ?: auto
        for (c in codes) {
            if (area != null) {
                if (area.codes.none { it.text == c.text }) area.codes += c
            } else if (autoCodes.none { it.text == c.text }) autoCodes += c
            if (list.any { it.first.text == c.text } || c.points.size < 2) continue
            val chip = chipFor(c)
            list += c to chip
        }
        sync()
    }

    /** Shows the chips of the active area (and the automatic scan) and hides the others. */
    fun sync() {
        val show = lens.mode != LensView.Mode.TRANSLATE
        for ((_, v) in auto) { v.isEnabled = show; v.visibility = if (show) View.VISIBLE else View.INVISIBLE }
        for (a in model.areas) for ((_, v) in a.chipViews) {
            val on = show && a === model.current
            v.isEnabled = on; v.visibility = if (on) View.VISIBLE else View.GONE
        }
        lens.codes = (autoCodes + (model.current?.codes ?: emptyList())).distinctBy { it.text }
    }

    /** Removes the chips of an area that is being dropped. */
    fun drop(area: SelectionAreas.Area) {
        area.chipViews.forEach { (_, v) -> (v.parent as? ViewGroup)?.removeView(v) }
        area.chipViews.clear()
        sync()
    }

    /** Removes every selection's chips, keeping the automatic whole-screen scan. */
    fun clearAreas() {
        model.areas.forEach { a -> a.chipViews.forEach { (_, v) -> (v.parent as? ViewGroup)?.removeView(v) } }
        model.areas.forEach { it.chipViews.clear() }
        sync()
    }

    private fun chipFor(c: Code): MaterialCardView {
        val action = Entities.forCode(c.text).firstOrNull()
        val chip = MaterialCardView(activity).apply {
            radius = activity.dp(20).toFloat(); cardElevation = activity.dp(3).toFloat(); strokeWidth = 0
            setCardBackgroundColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainerHigh))
            contentDescription = c.text
        }
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(activity.dp(14), 0, activity.dp(2), 0)
        }
        row.addView(ImageView(activity).apply {
            setImageResource(if (action != null) R.drawable.ic_open else R.drawable.ic_qr)
            imageTintList = ColorStateList.valueOf(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary))
        }, LinearLayout.LayoutParams(activity.dp(18), activity.dp(18)).apply { marginEnd = activity.dp(8) })
        row.addView(activity.tv(c.text.lineSequence().first().removePrefix("https://").removePrefix("http://").take(80),
            com.google.android.material.R.attr.textAppearanceLabelLarge,
            if (action != null) androidx.appcompat.R.attr.colorPrimary else com.google.android.material.R.attr.colorOnSurface).apply {
            isSingleLine = true; ellipsize = TextUtils.TruncateAt.END
            maxWidth = (resources.displayMetrics.widthPixels * 0.55f).toInt()
        })
        row.addView(MaterialButton(activity, null, com.google.android.material.R.attr.materialIconButtonStyle).apply {
            setIconResource(R.drawable.ic_copy); contentDescription = "Copy"; setOnClickListener { activity.copy(c.text) }
        })
        chip.addView(row)
        chip.setOnClickListener {
            if (action != null) activity.openCode(c, action.intent) else activity.showCodes(listOf(c), true)
        }
        chip.alpha = 0f
        host.addView(chip, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        chip.doOnLayout {
            val r = lens.mapToView(c.bounds() ?: return@doOnLayout)
            val m = activity.dp(8).toFloat()
            chip.x = (r.centerX() - chip.width / 2f).coerceIn(m, maxOf(m, host.width - chip.width - m))
            val y = if (r.bottom + m + chip.height < host.height - activity.dp(24)) r.bottom + m else maxOf(m, r.top - m - chip.height)
            chip.y = if (Prefs.animations) y - activity.dp(6) else y
            chip.animate().alpha(1f).y(y).setDuration(if (Prefs.animations) 280 else 0).setInterpolator(enter).start()
        }
        return chip
    }
}
