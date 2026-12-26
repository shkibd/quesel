package org.quesel.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.animation.doOnEnd
import androidx.core.content.res.use
import androidx.core.graphics.withClip
import androidx.core.view.children
import androidx.core.view.drawToBitmap
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.shape.RelativeCornerSize
import com.google.android.material.shape.ShapeAppearanceModel
import org.quesel.Prefs
import org.quesel.R

/**
 * A toggle group whose filled shape slides from the button that was picked to the one that is.
 * With several picked at once it spans them. Buttons that get wider or narrower on the way, as
 * their words come and go, move along with it. They are `Widget.Quesel.SwitchButton`s.
 */
internal class SlidingSwitch(ctx: Context, attrs: AttributeSet?) : MaterialButtonToggleGroup(ctx, attrs) {
    private val pill = MaterialShapeDrawable(ShapeAppearanceModel.builder().setAllCornerSizes(RelativeCornerSize(0.5f)).build()).apply {
        fillColor = ColorStateList.valueOf(themeColor(com.google.android.material.R.attr.colorSecondaryContainer))
    }
    /** Left and right edge of every button and then of the shape, and last how visible the shape is. */
    private var now = FloatArray(0)
    /** The same, where it is all heading. */
    private var goal = FloatArray(0)
    /** False until it was laid out where it can be seen: then there is nothing to move from. */
    private var placed = false
    private var slide: ValueAnimator? = null

    /** How each button looked before the switch: words that go fade out instead of being gone at once. */
    private var before: List<Bitmap?> = emptyList()
    private val fade = Paint()

    // Whoever listens may also change the words, so the way is known only once that is laid out.
    init {
        addOnButtonCheckedListener { _, _, _ ->
            // The first of the calls for one switch, before anyone changed a word. No picture while it still moves.
            if (placed && Prefs.animations && !isLayoutRequested && slide?.isRunning != true)
                before = children.map { b -> if ((b as MaterialButton).text.isNullOrEmpty() || b.width == 0) null else b.drawToBitmap() }.toList()
            if (short) name()
            requestLayout()
        }
    }

    private val shortens = ctx.obtainStyledAttributes(attrs, R.styleable.SlidingSwitch).use { it.getBoolean(R.styleable.SlidingSwitch_shortens, false) }
    /** What the buttons are called and how wide each is with its name, read once while they all have it. */
    private var names: List<CharSequence> = emptyList()
    private var widths: List<Int> = emptyList()
    /** There is no room for all the names. */
    private var short = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (shortens && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            if (names.isEmpty()) {
                names = children.map { (it as MaterialButton).text }.toList()
                super.onMeasure(MeasureSpec.UNSPECIFIED, heightMeasureSpec)
                widths = children.map { it.measuredWidth }.toList()
            }
            val tight = widths.sum() + paddingLeft + paddingRight > MeasureSpec.getSize(widthMeasureSpec)
            if (tight != short) { short = tight; name() }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /**
     * Gives the buttons their names back, or leaves only the picked one its name. The switch stays
     * as wide whichever that is; where any number can be picked it is icons alone for that.
     */
    private fun name() = children.forEachIndexed { i, v ->
        v as MaterialButton
        val named = !short || (isSingleSelection && v.isChecked)
        v.text = if (named) names[i] else null
        v.contentDescription = names[i]
        val least = if (short && named) widths.max() else dp(48)
        v.minWidth = least; v.minimumWidth = least
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val next = target()
        if (placed && next.contentEquals(goal)) return
        val old = before
        slide?.cancel() // which forgets the pictures
        before = old.takeIf { it.size == childCount }?.mapIndexed { i, b -> b?.takeIf { it.width > next[i * 2 + 1] - next[i * 2] } }.orEmpty()
        goal = next
        if (!placed || !Prefs.animations || now.size != next.size) { now = next.copyOf(); placed = isShown; follow(); return }
        val from = now.copyOf()
        val shape = next.size - 3
        // It appears in its place instead of coming from where it last was.
        if (from.last() == 0f) { from[shape] = next[shape]; from[shape + 1] = next[shape + 1] }
        now = from.copyOf()
        follow()
        slide = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = Motion.medium2(context).toLong()
            interpolator = Motion.emphasizedDecelerate(context)
            doOnEnd { before = emptyList() }
            addUpdateListener { a -> for (i in now.indices) now[i] = from[i] + (next[i] - from[i]) * a.animatedFraction; follow() }
            start()
        }
    }

    private fun target(): FloatArray {
        val out = FloatArray(childCount * 2 + 3)
        children.forEachIndexed { i, v -> out[i * 2] = v.left.toFloat(); out[i * 2 + 1] = v.right.toFloat() }
        val picked = children.filter { it.visibility != GONE && (it as MaterialButton).isChecked }.toList()
        val shape = childCount * 2
        if (picked.isNotEmpty()) { out[shape] = picked.minOf { it.left }.toFloat(); out[shape + 1] = picked.maxOf { it.right }.toFloat(); out[shape + 2] = 1f }
        else if (goal.size == out.size) { out[shape] = goal[shape]; out[shape + 1] = goal[shape + 1] } // fades out where it is
        return out
    }

    private fun follow() {
        children.forEachIndexed { i, v -> v.translationX = now[i * 2] - v.left }
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        val shape = now.size - 3
        val button = getChildAt(0) as? MaterialButton
        if (button != null && shape >= 0 && now.last() > 0f) {
            pill.setBounds(now[shape].toInt(), button.top + button.insetTop, now[shape + 1].toInt(), button.bottom - button.insetBottom)
            pill.alpha = (now.last() * 255).toInt()
            pill.draw(canvas)
        }
        super.dispatchDraw(canvas)
    }

    /** A button that is still growing shows only as much of its words as it has reached. */
    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        val i = indexOfChild(child) * 2
        if (slide?.isRunning != true || i + 1 >= now.size) return super.drawChild(canvas, child, drawingTime)
        var more = false
        canvas.withClip(now[i], 0f, now[i + 1], height.toFloat()) {
            more = super.drawChild(canvas, child, drawingTime)
            before.getOrNull(i / 2)?.let {
                fade.alpha = ((1 - (slide?.animatedFraction ?: 1f)) * 255).toInt()
                drawBitmap(it, now[i], child.top.toFloat(), fade)
            }
        }
        return more
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) placed = false
    }

    override fun onDetachedFromWindow() {
        slide?.end()
        placed = false
        super.onDetachedFromWindow()
    }
}
