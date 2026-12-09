package org.quesel.ui

import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.textfield.TextInputEditText
import java.util.Locale
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R

/**
 * Picks the launchable apps in which Quesel's screen-edge triggers stay inactive. The packages
 * are stored in the same `edge_excluded` preference as before (comma separated), so the
 * accessibility service and [Prefs.excludedApps] keep working unchanged.
 */
class AppPickerFragment : Fragment() {
    private data class Entry(val pkg: String, val label: String, val icon: Drawable?)

    private var apps: List<Entry> = emptyList()
    private var shown: List<Entry> = emptyList()
    private var query = ""
    private lateinit var adapter: Adapter
    private lateinit var empty: TextView
    private lateinit var count: TextView

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val root = inflater.inflate(R.layout.fragment_app_picker, container, false)
        count = root.findViewById(R.id.count)
        count.text = getString(R.string.set_loading_apps)
        empty = root.findViewById(R.id.empty)
        empty.text = getString(R.string.set_loading_apps)
        val list = root.findViewById<RecyclerView>(R.id.apps)
        list.layoutManager = LinearLayoutManager(requireContext())
        adapter = Adapter()
        list.adapter = adapter
        val field = root.findViewById<TextInputEditText>(R.id.search)
        field.addTextChangedListener(SimpleTextWatcher { query = it; filter() })
        return root
    }

    override fun onResume() {
        super.onResume()
        activity?.title = getString(R.string.set_excluded_apps)
        if (apps.isEmpty()) load() else { filter(); adapter.notifyDataSetChanged() }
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
                .sortedBy { it.label.lowercase(Locale.ROOT) }
            App.ui { if (isAdded && view != null) { apps = found; filter() } }
        }
    }

    private fun filter() {
        val q = query.trim().lowercase(Locale.ROOT)
        shown = if (q.isEmpty()) apps else apps.filter { q in it.label.lowercase(Locale.ROOT) || q in it.pkg.lowercase(Locale.ROOT) }
        adapter.submitList(shown)
        empty.text = when {
            apps.isEmpty() -> getString(R.string.set_no_apps)
            shown.isEmpty() -> getString(R.string.set_no_app_match, query)
            else -> ""
        }
        empty.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        updateCount()
    }

    private fun updateCount() {
        val n = Prefs.excludedApps.size
        count.text = if (n == 0) getString(R.string.set_no_apps_excluded) else resources.getQuantityString(R.plurals.set_n_apps_excluded_long, n, n)
    }

    private fun toggle(position: Int) {
        val app = shown.getOrNull(position) ?: return
        val selected = Prefs.excludedApps.toMutableSet()
        if (!selected.add(app.pkg)) selected.remove(app.pkg)
        Prefs.put("edge_excluded", selected.joinToString(","))
        adapter.notifyItemChanged(position)
        updateCount()
    }

    private inner class Adapter : ListAdapter<Entry, Holder>(Diff) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val row = LayoutInflater.from(parent.context).inflate(R.layout.item_app_choice, parent, false) as ViewGroup
            return Holder(row, row.findViewById(R.id.app_icon), row.findViewById(R.id.app_label),
                row.findViewById(R.id.app_package), row.findViewById(R.id.app_check))
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val app = getItem(position)
            holder.icon.setImageDrawable(app.icon)
            holder.label.text = app.label
            holder.pkg.text = app.pkg
            holder.check.isChecked = app.pkg in Prefs.excludedApps
            holder.itemView.setOnClickListener { toggle(holder.bindingAdapterPosition) }
        }
    }

    private class Holder(row: View, val icon: ImageView, val label: TextView, val pkg: TextView, val check: MaterialCheckBox) :
        RecyclerView.ViewHolder(row)

    private object Diff : DiffUtil.ItemCallback<Entry>() {
        override fun areItemsTheSame(a: Entry, b: Entry) = a.pkg == b.pkg
        override fun areContentsTheSame(a: Entry, b: Entry) = a.label == b.label
    }
}

/** The one callback a plain text watcher needs. */
private class SimpleTextWatcher(private val after: (String) -> Unit) : android.text.TextWatcher {
    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
    override fun afterTextChanged(s: android.text.Editable?) = after(s?.toString().orEmpty())
}
