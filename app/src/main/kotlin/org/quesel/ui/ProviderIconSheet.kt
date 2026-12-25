package org.quesel.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import org.quesel.R
import org.quesel.core.ui.IconDrawing
import org.quesel.core.ui.ProviderIcon

/** The icons a provider can have: its first letter, every logo and symbol of the app, or a picture. */
internal object ProviderIconSheet {
    /** [now] is marked; [changed]: it is the user's own choice, which [onPick] with null takes back. */
    fun show(c: Context, name: String, now: ProviderIcon, changed: Boolean, onPicture: () -> Unit, onPick: (ProviderIcon?) -> Unit) {
        val dialog = BottomSheetDialog(c)
        val root = LayoutInflater.from(dialog.context).inflate(R.layout.sheet_provider_icon, FrameLayout(dialog.context), false)
        root.findViewById<TextView>(R.id.icon_title).text = name
        root.findViewById<View>(R.id.icon_picture).setOnClickListener { dialog.dismiss(); onPicture() }
        root.findViewById<View>(R.id.icon_reset).run { isVisible = changed; setOnClickListener { dialog.dismiss(); onPick(null) } }
        val list = root.findViewById<RecyclerView>(R.id.icon_list)
        val grid = GridLayoutManager(dialog.context, MIN_COLUMNS)
        list.layoutManager = grid
        list.adapter = Icons(name, now) { dialog.dismiss(); onPick(it) }
        // As many as the sheet is wide; known only once it is there.
        list.doOnLayout {
            val columns = ((it.width - it.paddingLeft - it.paddingRight) / it.dp(CELL_DP)).coerceAtLeast(MIN_COLUMNS)
            if (columns != grid.spanCount) it.post { grid.spanCount = columns }
        }
        dialog.setContentView(root)
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        dialog.show()
    }

    private class Icons(private val name: String, private val now: ProviderIcon, private val onPick: (ProviderIcon) -> Unit) :
        RecyclerView.Adapter<Holder>() {
        private val all = listOf(ProviderIcon.Letter) + IconDrawing.entries.map(ProviderIcon::Drawing)

        override fun getItemCount() = all.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_provider_icon, parent, false) as MaterialButton)

        override fun onBindViewHolder(holder: Holder, position: Int) = holder.button.run {
            val item = all[position]
            icon = ProviderIcons.drawn(context, item, name)
            contentDescription = if (item is ProviderIcon.Drawing) ProviderIcons.label(context, item.drawing) else context.getString(R.string.set_icon_letter)
            tooltipText = contentDescription
            isChecked = item == now
            setOnClickListener { isChecked = item == now; onPick(item) }
        }
    }

    private class Holder(val button: MaterialButton) : RecyclerView.ViewHolder(button)

    private const val MIN_COLUMNS = 4
    private const val CELL_DP = 56
}
