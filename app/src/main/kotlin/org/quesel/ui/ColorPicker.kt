package org.quesel.ui

import android.annotation.SuppressLint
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
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout

/**
 * A Material 3 colour picker dialog: saturation/brightness square, hue bar, preset swatches,
 * a live preview and a hex field, all kept in step. Returns "#RRGGBB".
 */
object ColorPicker {
    // One row: purple, blue, cyan, green, amber, coral, pink.
    private val PRESETS = intArrayOf(
        0xFF6750A4.toInt(), 0xFF0B57D0.toInt(), 0xFF00B4D8.toInt(), 0xFF386A20.toInt(),
        0xFFF4B740.toInt(), 0xFFFF7B54.toInt(), 0xFFE2557B.toInt(),
    )

    fun show(ctx: Context, title: CharSequence?, initial: String?, onDismiss: () -> Unit = {}, onPick: (String) -> Unit) {
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val hsv = FloatArray(3)
        Color.colorToHSV(Theming.parseColor(initial) ?: PRESETS[0], hsv)

        val sv = SvSquare(ctx)
        val hue = HueBar(ctx)
        val preview = View(ctx)
        val hexLayout = TextInputLayout(ctx).apply { prefixText = "#"; hint = "Hex" }
        val hex = TextInputEditText(hexLayout.context).apply {
            isSingleLine = true; filters = arrayOf(InputFilter.LengthFilter(6), InputFilter.AllCaps())
        }
        hexLayout.addView(hex)
        var updating = false

        fun color() = Color.HSVToColor(hsv)
        fun sync(fromHex: Boolean = false) {
            updating = true
            sv.hue = hsv[0]; sv.s = hsv[1]; sv.v = hsv[2]; sv.invalidate()
            hue.hue = hsv[0]; hue.invalidate()
            preview.background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat(); setColor(color())
                setStroke(dp(1), MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOutline, Color.GRAY))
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

        // Fixed-size round swatches, spread evenly on one line.
        val swatches = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
        for ((i, c) in PRESETS.withIndex()) {
            if (i > 0) swatches.addView(android.widget.Space(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            swatches.addView(View(ctx).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL; setColor(c)
                    setStroke(dp(1), MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOutlineVariant, Color.GRAY))
                }
                contentDescription = String.format("#%06X", c and 0xFFFFFF)
                setOnClickListener { Color.colorToHSV(c, hsv); sync() }
            }, LinearLayout.LayoutParams(dp(32), dp(32)))
        }

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(sv, LinearLayout.LayoutParams(-1, dp(180)))
            addView(hue, LinearLayout.LayoutParams(-1, dp(28)).apply { topMargin = dp(16) })
            addView(swatches, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                addView(preview, LinearLayout.LayoutParams(dp(56), dp(56)))
                addView(hexLayout, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(16) })
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        }
        sync()
        MaterialAlertDialogBuilder(ctx).setTitle(title)
            .setView(android.widget.ScrollView(ctx).apply { addView(root, FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT)) })
            .setPositiveButton(android.R.string.ok) { _, _ -> onPick(String.format("#%06X", color() and 0xFFFFFF)) }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { onDismiss() }.show()
    }

    /** Saturation (x) and brightness (y) for the current hue. */
    @SuppressLint("ViewConstructor", "ClickableViewAccessibility")
    private class SvSquare(ctx: Context) : View(ctx) {
        var hue = 0f; var s = 1f; var v = 1f
        var onChange: (Float, Float) -> Unit = { _, _ -> }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * resources.displayMetrics.density }
        private val rect = RectF()
        private val radius = 12 * resources.displayMetrics.density

        override fun onDraw(c: Canvas) {
            rect.set(0f, 0f, width.toFloat(), height.toFloat())
            val pure = Color.HSVToColor(floatArrayOf(hue, 1f, 1f))
            paint.shader = ComposeShader(
                LinearGradient(0f, 0f, width.toFloat(), 0f, Color.WHITE, pure, Shader.TileMode.CLAMP),
                LinearGradient(0f, 0f, 0f, height.toFloat(), Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP),
                PorterDuff.Mode.SRC_OVER)
            c.drawRoundRect(rect, radius, radius, paint)
            val x = s * width; val y = (1 - v) * height; val r = 10 * resources.displayMetrics.density
            ring.color = Color.BLACK; c.drawCircle(x, y, r + ring.strokeWidth / 2, ring)
            ring.color = Color.WHITE; c.drawCircle(x, y, r - ring.strokeWidth / 2, ring)
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            parent.requestDisallowInterceptTouchEvent(true)
            onChange((e.x / width).coerceIn(0f, 1f), 1 - (e.y / height).coerceIn(0f, 1f))
            return true
        }
    }

    @SuppressLint("ViewConstructor", "ClickableViewAccessibility")
    private class HueBar(ctx: Context) : View(ctx) {
        var hue = 0f
        var onChange: (Float) -> Unit = {}
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * resources.displayMetrics.density }
        private val rect = RectF()

        override fun onDraw(c: Canvas) {
            val colors = IntArray(7) { Color.HSVToColor(floatArrayOf(it * 60f, 1f, 1f)) }
            paint.shader = LinearGradient(0f, 0f, width.toFloat(), 0f, colors, null, Shader.TileMode.CLAMP)
            rect.set(0f, height * 0.2f, width.toFloat(), height * 0.8f)
            c.drawRoundRect(rect, height / 2f, height / 2f, paint)
            val x = (hue / 360f * width).coerceIn(height / 2f, width - height / 2f); val r = height / 2f - ring.strokeWidth
            ring.color = Color.BLACK; c.drawCircle(x, height / 2f, r + ring.strokeWidth / 2, ring)
            ring.color = Color.WHITE; c.drawCircle(x, height / 2f, r - ring.strokeWidth / 2, ring)
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            parent.requestDisallowInterceptTouchEvent(true)
            onChange((e.x / width).coerceIn(0f, 1f) * 359.9f)
            return true
        }
    }
}
