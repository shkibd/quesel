package org.quesel.ui

import android.content.Context
import android.util.AttributeSet
import android.view.View
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import org.quesel.R

/** A row that can carry a small dot at its end: there is something new behind it. */
class DotPreference(context: Context, attrs: AttributeSet?) : Preference(context, attrs) {
    init { widgetLayoutResource = R.layout.pref_dot }

    var dot = false
        set(on) { if (field != on) { field = on; notifyChanged() } }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        holder.findViewById(R.id.dot)?.visibility = if (dot) View.VISIBLE else View.GONE
    }
}
