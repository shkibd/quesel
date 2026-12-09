package org.quesel.ui

import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.doOnLayout
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.motion.MotionUtils
import org.quesel.Prefs
import org.quesel.R
import org.quesel.ml.Code
import org.quesel.ui.lens.LensMode

/**
 * The small floating chips under QR/barcode highlights, one per code. Codes found by the
 * automatic whole-screen scan stay for the whole overlay; codes found in a selection belong to
 * that area and are shown only while it is active.
 */
class CodeChips(
    private val context: Context,
    private val host: ViewGroup,
    private val lens: LensView,
    private val model: SelectionAreas,
    private val copy: (String) -> Unit,
    private val showCodes: (List<Code>, Boolean) -> Unit,
    private val openCode: (Code, Intent) -> Unit,
) {
    private val ctx: Context = context
    private val auto = ArrayList<Pair<Code, View>>()
    private val autoCodes = ArrayList<Code>()

    fun setAuto(codes: List<Code>) {
        auto.forEach { (_, v) -> (v.parent as? ViewGroup)?.removeView(v) }
        auto.clear(); autoCodes.clear(); autoCodes += codes
        add(codes, null)
    }

    /** Adds [codes] to [area] (null: the automatic whole-screen scan) and shows them. */
    fun add(codes: List<Code>, area: SelectionAreas.Area?) {
        val list = area?.panel?.chipViews ?: auto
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
        val show = lens.mode != LensMode.TRANSLATE
        for ((_, v) in auto) { v.isEnabled = show; v.visibility = if (show) View.VISIBLE else View.INVISIBLE }
        for (a in model.areas) for ((_, v) in a.panel.chipViews) {
            val on = show && a === model.current
            v.isEnabled = on; v.visibility = if (on) View.VISIBLE else View.GONE
        }
        lens.codes = (autoCodes + (model.current?.codes ?: emptyList())).distinctBy { it.text }
    }

    /** Removes the chips of an area that is being dropped. */
    fun drop(area: SelectionAreas.Area) {
        area.panel.chipViews.forEach { (_, v) -> (v.parent as? ViewGroup)?.removeView(v) }
        area.panel.chipViews.clear()
        sync()
    }

    /** Removes every selection's chips, keeping the automatic whole-screen scan. */
    fun clearAreas() {
        model.areas.forEach { a -> a.panel.chipViews.forEach { (_, v) -> (v.parent as? ViewGroup)?.removeView(v) } }
        model.areas.forEach { it.panel.chipViews.clear() }
        sync()
    }

    private fun chipFor(c: Code): MaterialCardView {
        val action = EntityFinder.forCode(c.text).firstOrNull()
        val chip = android.view.LayoutInflater.from(context).inflate(R.layout.item_code_chip, host, false) as MaterialCardView
        val icon = chip.findViewById<ImageView>(R.id.code_chip_icon)
        val label = chip.findViewById<TextView>(R.id.code_chip_text)
        icon.setImageResource(if (action != null) R.drawable.ic_open else R.drawable.ic_qr)
        label.text = c.text.lineSequence().first().removePrefix("https://").removePrefix("http://").take(80)
        label.maxWidth = (ctx.resources.displayMetrics.widthPixels * 0.55f).toInt()
        chip.contentDescription = c.text
        chip.findViewById<MaterialButton>(R.id.code_chip_copy).setOnClickListener { copy(c.text) }
        chip.setOnClickListener {
            if (action != null) openCode(c, action.intent) else showCodes(listOf(c), true)
        }
        chip.alpha = 0f
        host.addView(chip, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        chip.doOnLayout {
            val r = lens.mapToView(c.bounds() ?: return@doOnLayout)
            val m = ctx.dp(8)
            chip.x = (r.centerX() - chip.width / 2f).coerceIn(m.toFloat(), kotlin.math.max(m.toFloat(), host.width - chip.width - m.toFloat()))
            val y = if (r.bottom + m + chip.height < host.height - ctx.dp(24)) r.bottom + m else kotlin.math.max(m.toFloat(), r.top - m - chip.height)
            chip.y = if (Prefs.animations) y - ctx.dp(6) else y
            val duration = if (Prefs.animations)
                MotionUtils.resolveThemeDuration(context, com.google.android.material.R.attr.motionDurationMedium2, 300).toLong()
            else 0L
            val easing = MotionUtils.resolveThemeInterpolator(context,
                com.google.android.material.R.attr.motionEasingEmphasizedInterpolator, androidx.interpolator.view.animation.FastOutSlowInInterpolator())
            chip.animate().alpha(1f).y(y).setDuration(duration).setInterpolator(easing).start()
        }
        return chip
    }
}
