package org.quesel.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.quesel.R

/** A Material 3 colour picker dialog: SV square, hue bar, preset swatches and a hex field. */
object ColorPicker {
    // Preset accent colours are data, not theme roles: each swatch shows the colour it sets.
    private val PRESETS = intArrayOf(
        0xFF6750A4.toInt(), 0xFF0B57D0.toInt(), 0xFF00B4D8.toInt(), 0xFF386A20.toInt(),
        0xFFF4B740.toInt(), 0xFFFF7B54.toInt(), 0xFFE2557B.toInt(),
    )
    private val PRESET_NAMES = intArrayOf(R.string.set_colour_purple, R.string.set_colour_blue, R.string.set_colour_cyan, R.string.set_colour_green, R.string.set_colour_amber, R.string.set_colour_coral, R.string.set_colour_pink)

    fun show(ctx: Context, title: CharSequence?, initial: String?, onCancel: () -> Unit = {}, onPick: (String) -> Unit) {
        val hsv = FloatArray(3)
        Color.colorToHSV(Theming.parseColor(initial) ?: PRESETS[0], hsv)
        val box = LayoutInflater.from(ctx).inflate(R.layout.dialog_color_picker, null)
        val sv = box.findViewById<SvSquare>(R.id.sv)
        val hue = box.findViewById<HueBar>(R.id.hue)
        val preview = box.findViewById<View>(R.id.preview)
        val hexLayout = box.findViewById<TextInputLayout>(R.id.hex_layout)
        val hex = box.findViewById<TextInputEditText>(R.id.hex).apply {
            filters = arrayOf(InputFilter.LengthFilter(6), InputFilter.AllCaps())
        }
        var updating = false

        fun color() = Color.HSVToColor(hsv)
        fun sync(fromHex: Boolean = false) {
            updating = true
            sv.hue = hsv[0]; sv.s = hsv[1]; sv.v = hsv[2]; sv.invalidate()
            hue.hue = hsv[0]; hue.invalidate()
            preview.background = GradientDrawable().apply {
                cornerRadius = ctx.dpF(12f); setColor(color())
                setStroke(ctx.dp(1), ctx.themeColor(com.google.android.material.R.attr.colorOutline))
            }
            if (!fromHex) { hex.setText(String.format("%06X", color() and 0xFFFFFF)); hex.setSelection(hex.length()) }
            updating = false
        }
        sv.onChange = { s, v -> hsv[1] = s; hsv[2] = v; sync() }
        hue.onChange = { h -> hsv[0] = h; sync() }
        hex.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (updating) return
                Theming.parseColor(s?.toString())?.let { Color.colorToHSV(it, hsv); sync(fromHex = true) }
            }
        })

        // Two rows of 48 dp touch targets around 32 dp visuals: seven fit a narrow dialog.
        val rows = arrayOf(
            box.findViewById<LinearLayout>(R.id.swatch_row_1),
            box.findViewById<LinearLayout>(R.id.swatch_row_2),
        )
        val inflater = LayoutInflater.from(ctx)
        for ((i, c) in PRESETS.withIndex()) {
            val item = inflater.inflate(R.layout.item_color_swatch, rows[i / 4], false)
            item.contentDescription = ctx.getString(PRESET_NAMES[i])
            item.findViewById<View>(R.id.swatch).background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(c)
                setStroke(ctx.dp(1), ctx.themeColor(com.google.android.material.R.attr.colorOutlineVariant))
            }
            item.setOnClickListener { Color.colorToHSV(c, hsv); sync() }
            rows[i / 4].addView(item)
        }
        sync()

        var picked = false
        MaterialAlertDialogBuilder(ctx).setTitle(title)
            .setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ -> picked = true; onPick(String.format("#%06X", color() and 0xFFFFFF)) }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { if (!picked) onCancel() }.show()
    }

}

/** Saturation (x) and brightness (y) for the current hue. */
class SvSquare @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    var hue = 0f; var s = 1f; var v = 1f
    var onChange: (Float, Float) -> Unit = { _, _ -> }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = context.dpF(3f)
    }
    private val rect = RectF()
    private val corner = context.dpF(12f)
    private val marker = context.dpF(10f)
    /** The gradient's hue and size: scalars, so a draw allocates nothing. */
    private var shaderHue = -1f; private var shaderWidth = 0; private var shaderHeight = 0

    init {
        isClickable = true
        isFocusable = true
        ViewCompat.addAccessibilityAction(this, context.getString(R.string.set_colour_more_saturated)) { _, _ -> s = (s + 0.1f).coerceAtMost(1f); onChange(s, v); announceForAccessibility(context.getString(R.string.set_colour_saturation, Math.round(s * 100f))); true }
        ViewCompat.addAccessibilityAction(this, context.getString(R.string.set_colour_less_saturated)) { _, _ -> s = (s - 0.1f).coerceAtLeast(0f); onChange(s, v); announceForAccessibility(context.getString(R.string.set_colour_saturation, Math.round(s * 100f))); true }
        ViewCompat.addAccessibilityAction(this, context.getString(R.string.set_colour_brighter)) { _, _ -> v = (v + 0.1f).coerceAtMost(1f); onChange(s, v); announceForAccessibility(context.getString(R.string.set_colour_brightness, Math.round(v * 100f))); true }
        ViewCompat.addAccessibilityAction(this, context.getString(R.string.set_colour_darker)) { _, _ -> v = (v - 0.1f).coerceAtLeast(0f); onChange(s, v); announceForAccessibility(context.getString(R.string.set_colour_brightness, Math.round(v * 100f))); true }
    }

    override fun onDraw(c: Canvas) {
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        if (hue != shaderHue || width != shaderWidth || height != shaderHeight) {
            shaderHue = hue; shaderWidth = width; shaderHeight = height
            val pure = Color.HSVToColor(floatArrayOf(hue, 1f, 1f))
            // White, black and transparent are colour-space primitives of the gradient, not roles.
            paint.shader = ComposeShader(
                LinearGradient(0f, 0f, width.toFloat(), 0f, Color.WHITE, pure, Shader.TileMode.CLAMP),
                LinearGradient(0f, 0f, 0f, height.toFloat(), Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP),
                PorterDuff.Mode.SRC_OVER)
        }
        c.drawRoundRect(rect, corner, corner, paint)
        val x = s * width; val y = (1 - v) * height
        ring.color = Color.BLACK; c.drawCircle(x, y, marker + ring.strokeWidth / 2, ring)
        ring.color = Color.WHITE; c.drawCircle(x, y, marker - ring.strokeWidth / 2, ring)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (width == 0 || height == 0) return false
        parent.requestDisallowInterceptTouchEvent(true)
        onChange((e.x / width).coerceIn(0f, 1f), 1 - (e.y / height).coerceIn(0f, 1f))
        if (e.actionMasked == MotionEvent.ACTION_UP) performClick()
        return true
    }
}

class HueBar @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    var hue = 0f
    var onChange: (Float) -> Unit = {}
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = context.dpF(3f)
    }
    private val rect = RectF()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        paint.shader = LinearGradient(0f, 0f, w.toFloat(), 0f, IntArray(7) { Color.HSVToColor(floatArrayOf(it * 60f, 1f, 1f)) }, null, Shader.TileMode.CLAMP)
    }
    init {
        isClickable = true
        isFocusable = true
        ViewCompat.addAccessibilityAction(this, context.getString(R.string.set_colour_previous_hue)) { _, _ -> hue = (hue - 10f + 360f) % 360f; onChange(hue); announceForAccessibility(context.getString(R.string.set_colour_hue, Math.round(hue))); true }
        ViewCompat.addAccessibilityAction(this, context.getString(R.string.set_colour_next_hue)) { _, _ -> hue = (hue + 10f) % 360f; onChange(hue); announceForAccessibility(context.getString(R.string.set_colour_hue, Math.round(hue))); true }
    }

    override fun onDraw(c: Canvas) {
        // A 28 dp visual track inside the 48 dp touch target from the layout.
        rect.set(0f, height * 0.2f, width.toFloat(), height * 0.8f)
        c.drawRoundRect(rect, height / 2f, height / 2f, paint)
        val x = (hue / 360f * width).coerceIn(height / 2f, width - height / 2f)
        val r = height / 2f - ring.strokeWidth
        ring.color = Color.BLACK; c.drawCircle(x, height / 2f, r + ring.strokeWidth / 2, ring)
        ring.color = Color.WHITE; c.drawCircle(x, height / 2f, r - ring.strokeWidth / 2, ring)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (width == 0) return false
        parent.requestDisallowInterceptTouchEvent(true)
        onChange((e.x / width).coerceIn(0f, 1f) * 359.9f)
        if (e.actionMasked == MotionEvent.ACTION_UP) performClick()
        return true
    }
}
