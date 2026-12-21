package org.quesel.ui

import android.content.Context
import android.content.res.TypedArray
import android.util.AttributeSet
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputLayout
import kotlin.math.roundToInt
import org.quesel.R
import org.quesel.runSafely

/**
 * An integer setting shown as a Material slider with the exact value in a text field next to it.
 * The field takes any value in range (not only slider steps); the slider shows the nearest step.
 * Stored as an Int, like the SeekBarPreference it replaces.
 */
class SliderPreference(ctx: Context, attrs: AttributeSet?) : Preference(ctx, attrs) {
    var min: Int
        private set
    var max: Int
        private set
    private var step: Int
    private var unit: String?
    var value = 0
        private set

    init {
        layoutResource = R.layout.pref_slider
        val a = ctx.obtainStyledAttributes(attrs, R.styleable.SliderPreference)
        min = a.getInt(R.styleable.SliderPreference_sliderMin, 0)
        max = a.getInt(R.styleable.SliderPreference_sliderMax, 100)
        step = a.getInt(R.styleable.SliderPreference_sliderStep, 1).coerceAtLeast(1)
        unit = a.getString(R.styleable.SliderPreference_unit)
        a.recycle()
    }

    /** For settings built in code. */
    constructor(ctx: Context, min: Int, max: Int, step: Int, unit: String?) : this(ctx, null) {
        this.min = min; this.max = max; this.step = step.coerceAtLeast(1); this.unit = unit
    }

    override fun onGetDefaultValue(a: TypedArray, index: Int): Any = a.getInt(index, 0)

    override fun onSetInitialValue(defaultValue: Any?) {
        val d = (defaultValue as? Int) ?: min
        // Older imports could store the number as a string; read that too instead of crashing.
        val stored = runSafely { getPersistedInt(d) }
            .getOrElse { sharedPreferences?.getString(key, null)?.toIntOrNull() ?: d }
        // A corrupted or older file can hold any number; never hand Slider a value outside its range.
        value = stored.coerceIn(min, max)
    }

    /** Sets and stores [v] (clamped to the range); false if the change listener refused it. */
    fun set(v: Int): Boolean {
        val c = v.coerceIn(min, max)
        if (c == value) return true
        if (!callChangeListener(c)) return false
        value = c; persistInt(c)
        return true
    }

    private fun snap(v: Int): Float = (min + ((v - min) / step.toFloat()).roundToInt() * step).coerceIn(min, max).toFloat()

    override fun onBindViewHolder(h: PreferenceViewHolder) {
        super.onBindViewHolder(h)
        h.isDividerAllowedAbove = false; h.isDividerAllowedBelow = false
        h.itemView.isClickable = false; h.itemView.isFocusable = false
        val slider = h.findViewById(R.id.slider) as Slider
        val field = h.findViewById(R.id.value) as EditText
        (h.findViewById(R.id.value_layout) as TextInputLayout).suffixText = unit
        // TalkBack reads the value field as this setting, not as an unnamed number box.
        field.contentDescription = title
        slider.clearOnChangeListeners(); slider.clearOnSliderTouchListeners()
        slider.valueFrom = min.toFloat(); slider.valueTo = max.toFloat()
        // Slider needs (max - min) to be a multiple of the step; fall back to 1 otherwise.
        slider.stepSize = if ((max - min) % step == 0) step.toFloat() else 1f
        slider.value = if (slider.stepSize == 1f) value.toFloat() else snap(value)
        slider.setLabelFormatter { v -> unit?.let { u -> context.getString(R.string.set_slider_value, v.roundToInt(), u) } ?: v.roundToInt().toString() }
        slider.isEnabled = isEnabled; field.isEnabled = isEnabled
        field.setText(value.toString())
        slider.addOnChangeListener { _, v, fromUser -> if (fromUser) field.setText(v.roundToInt().toString()) }
        slider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(s: Slider) = Unit
            override fun onStopTrackingTouch(s: Slider) {
                if (!set(s.value.roundToInt())) s.value = snap(value)
                field.setText(value.toString())
            }
        })
        fun commit() {
            val typed = field.text.toString().trim().toIntOrNull()
            if (typed != null) set(typed)
            field.setText(value.toString())
            slider.value = if (slider.stepSize == 1f) value.toFloat() else snap(value)
        }
        field.setOnEditorActionListener { v, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) {
                commit(); v.clearFocus()
                v.context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(v.windowToken, 0)
                true
            } else false
        }
        field.setOnFocusChangeListener { _, has -> if (!has) commit() }
    }
}
