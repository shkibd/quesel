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
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.geom.Box
import org.quesel.core.ui.ChipPlacement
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
    private val auto = ArrayList<Pair<Code, View>>()
    private val autoCodes = ArrayList<Code>()
    /** Chips that have faded in once; the others still start their fade when first placed. */
    private val shown = HashSet<View>()

    fun setAuto(codes: List<Code>) {
        auto.forEach { (_, v) -> (v.parent as? ViewGroup)?.removeView(v); shown -= v }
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
        placeAll() // another area's chips may now share the screen with the automatic ones
    }

    /** Removes [area]'s codes and chips: its shape changed, or the area is being dropped. */
    fun drop(area: SelectionAreas.Area) {
        area.codes.clear()
        area.panel.chipViews.forEach { (_, v) -> (v.parent as? ViewGroup)?.removeView(v); shown -= v }
        area.panel.chipViews.clear()
        sync()
    }

    /** Removes every selection's chips, keeping the automatic whole-screen scan. */
    fun clearAreas() {
        model.areas.forEach { a -> a.panel.chipViews.forEach { (_, v) -> (v.parent as? ViewGroup)?.removeView(v); shown -= v } }
        model.areas.forEach { it.panel.chipViews.clear() }
        sync()
    }

    /** Places every chip again after the panel, the floating bar or the canvas host moved. */
    fun reposition() = placeAll()

    /**
     * Places the shown chips together inside the [visibleBand] ([ChipPlacement] picks the spots),
     * so a code at the bottom does not get its chip under the search bar and two codes close
     * together do not stack their chips. A chip shown for the first time fades in there.
     */
    private fun placeAll() {
        if (host.width == 0) return
        val m = context.dp(8)
        val (top, bottom) = visibleBand(host, m)
        // Size, not isLaidOut: a view is flagged laid out only after its own layout listeners ran.
        val visible = (auto + (model.current?.panel?.chipViews ?: emptyList()))
            .filter { (_, v) -> v.visibility == View.VISIBLE && v.width > 0 }
            .mapNotNull { (c, v) -> c.bounds()?.let { lens.mapToView(it) to v } }
        val spots = ChipPlacement.place(visible.map { (r, v) ->
            ChipPlacement.Chip(Box(r.left, r.top, r.right, r.bottom), v.width.toFloat(), v.height.toFloat())
        }, host.width.toFloat(), top.toFloat(), bottom.toFloat(), m.toFloat())
        visible.forEachIndexed { i, (_, v) -> show(v, spots[i].first, spots[i].second) }
    }

    private fun show(chip: View, x: Float, y: Float) {
        chip.x = x
        if (!shown.add(chip)) { chip.animate().cancel(); chip.alpha = 1f; chip.y = y; return }
        chip.y = if (Prefs.animations) y - context.dp(6) else y
        val duration = if (Prefs.animations) context.motionDuration(com.google.android.material.R.attr.motionDurationMedium2, 300) else 0L
        val easing = context.emphasizedEasing()
        chip.animate().alpha(1f).y(y).setDuration(duration).setInterpolator(easing).start()
    }

    private fun chipFor(c: Code): MaterialCardView {
        val action = EntityFinder.forCode(c.text).firstOrNull()
        val chip = android.view.LayoutInflater.from(context).inflate(R.layout.item_code_chip, host, false) as MaterialCardView
        val icon = chip.findViewById<ImageView>(R.id.code_chip_icon)
        val label = chip.findViewById<TextView>(R.id.code_chip_text)
        icon.setImageResource(if (action != null) R.drawable.ic_open else R.drawable.ic_qr)
        label.text = c.text.lineSequence().first().removePrefix("https://").removePrefix("http://").take(80)
        label.maxWidth = (context.resources.displayMetrics.widthPixels * 0.55f).toInt()
        chip.contentDescription = c.text
        chip.findViewById<MaterialButton>(R.id.code_chip_copy).setOnClickListener { copy(c.text) }
        chip.setOnClickListener {
            if (action != null) openCode(c, action.intent) else showCodes(listOf(c), true)
        }
        chip.alpha = 0f
        host.addView(chip, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        chip.doOnLayout { placeAll() }
        return chip
    }
}
