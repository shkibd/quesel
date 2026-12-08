package org.quesel.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.quesel.App
import org.quesel.Prefs

/**
 * Picks the launchable apps in which Quesel's screen-edge triggers stay inactive. The packages
 * are stored in the same `edge_excluded` preference as before (comma separated), so the
 * accessibility service and [Prefs.excludedApps] keep working unchanged.
 */
class AppPickerFragment : Fragment() {
    private class Entry(val pkg: String, val label: String, val icon: Drawable?)

    private var apps: List<Entry> = emptyList()
    private var shown: List<Entry> = emptyList()
    private var query = ""
    private lateinit var adapter: Adapter
    private lateinit var empty: TextView
    private lateinit var count: TextView

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), 0)
        }
        val search = TextInputLayout(ctx).apply { hint = "Search apps" }
        val field = TextInputEditText(search.context).apply {
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT
        }
        search.addView(field)
        root.addView(search, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        count = TextView(ctx).apply {
            setPadding(0, dp(4), 0, dp(8))
            text = "Loading apps…"
        }
        root.addView(count)
        empty = TextView(ctx).apply {
            text = "Loading apps…"
            setPadding(0, dp(24), 0, 0)
        }
        root.addView(empty)
        val list = ListView(ctx)
        list.emptyView = empty
        adapter = Adapter()
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ -> toggle(shown[position]) }
        root.addView(list, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) { query = s?.toString().orEmpty(); filter() }
        })
        return root
    }

    override fun onResume() {
        super.onResume()
        activity?.title = "Excluded apps"
        if (apps.isEmpty()) load() else updateCount()
    }

    /** Queries only apps with a launcher activity (see the `<queries>` entry in the manifest). */
    private fun load() {
        val ctx = requireContext().applicationContext
        App.bg.execute {
            val pm = ctx.packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val found = pm.queryIntentActivities(intent, 0).filter { it.activityInfo != null }
                .distinctBy { it.activityInfo.packageName } // one entry (and one icon load) per app
                .map { info -> val pkg = info.activityInfo.packageName
                    Entry(pkg, info.loadLabel(pm).toString().ifBlank { pkg }, info.loadIcon(pm)) }
                .sortedBy { it.label.lowercase() }
            App.ui { if (isAdded && view != null) { apps = found; filter() } }
        }
    }

    private fun filter() {
        val q = query.trim().lowercase()
        shown = if (q.isEmpty()) apps else apps.filter { q in it.label.lowercase() || q in it.pkg.lowercase() }
        adapter.notifyDataSetChanged()
        empty.text = when {
            apps.isEmpty() -> "No launchable apps found"
            shown.isEmpty() -> "No app matches “$query”"
            else -> ""
        }
        updateCount()
    }

    private fun updateCount() {
        val n = Prefs.excludedApps.size
        count.text = if (n == 0) "None: Quesel works in every app" else "$n app${if (n == 1) "" else "s"} excluded: the screen-edge triggers stay inactive there (the assistant gesture is controlled by Android)"
    }

    private fun toggle(app: Entry) {
        val selected = Prefs.excludedApps.toMutableSet()
        if (!selected.add(app.pkg)) selected.remove(app.pkg)
        Prefs.put("edge_excluded", selected.joinToString(","))
        adapter.notifyDataSetChanged()
        updateCount()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private class Holder(val icon: ImageView, val label: TextView, val pkg: TextView, val check: CheckBox)

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = position.toLong()

        @SuppressLint("SetTextI18n")
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val ctx = parent?.context ?: requireContext()
            val row: LinearLayout
            val holder: Holder
            if (convertView == null) {
                row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(0, dp(8), 0, dp(8))
                }
                val icon = ImageView(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                }
                val text = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                val label = TextView(ctx).apply { setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge) }
                val pkg = TextView(ctx).apply { setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall) }
                text.addView(label)
                text.addView(pkg)
                val check = CheckBox(ctx).apply { isClickable = false; isFocusable = false }
                row.addView(icon)
                row.addView(text, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(16) })
                row.addView(check)
                holder = Holder(icon, label, pkg, check)
                row.tag = holder
            } else {
                row = convertView as LinearLayout
                holder = row.tag as Holder
            }
            val app = shown[position]
            holder.icon.setImageDrawable(app.icon)
            holder.label.text = app.label
            holder.pkg.text = app.pkg
            holder.check.isChecked = app.pkg in Prefs.excludedApps
            return row
        }
    }
}
