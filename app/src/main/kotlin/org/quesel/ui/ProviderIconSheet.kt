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
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import org.quesel.R
import org.quesel.core.ui.IconDrawing
import org.quesel.core.ui.ProviderIcon
import org.quesel.core.ui.ProviderLook
import org.quesel.ui.lens.ResultKind

/** How a provider looks in its row: icon, name or both, and the icon: its first letter, a logo or symbol of the app, or a picture. */
internal object ProviderIconSheet {
    /** The icon in use is marked. [onPicture] asks for one from the phone, [onChange] runs after every other choice. */
    fun show(c: Context, kind: ResultKind, id: String, name: String, onPicture: () -> Unit, onChange: () -> Unit) {
        val chosen = ProviderIcons.chosen(kind, id)
        val onPick = { icon: ProviderIcon? -> ProviderIcons.choose(kind, id, icon); onChange() }
        val dialog = BottomSheetDialog(c)
        val root = LayoutInflater.from(dialog.context).inflate(R.layout.sheet_provider_icon, FrameLayout(dialog.context), false)
        root.findViewById<TextView>(R.id.icon_title).text = name
        root.findViewById<View>(R.id.icon_picture).setOnClickListener { dialog.dismiss(); onPicture() }
        root.findViewById<View>(R.id.icon_reset).run { isVisible = chosen != null; setOnClickListener { dialog.dismiss(); onPick(null) } }
        looks(root.findViewById(R.id.look), kind, id, onChange)
        val list = root.findViewById<RecyclerView>(R.id.icon_list)
        val grid = GridLayoutManager(dialog.context, MIN_COLUMNS)
        list.layoutManager = grid
        list.adapter = Icons(name, chosen ?: ProviderIcons.usual(kind, id, name)) { dialog.dismiss(); onPick(it) }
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

    /** The first choice follows the setting for all providers and says what that is. */
    private fun looks(field: MaterialAutoCompleteTextView, kind: ResultKind, id: String, onChange: () -> Unit) {
        val c = field.context
        val all = listOf(null) + ProviderLook.entries
        val names = all.map { if (it == null) c.getString(R.string.set_look_usual, ProviderLooks.label(c, ProviderLooks.usual)) else ProviderLooks.label(c, it) }
        field.setSimpleItems(names.toTypedArray())
        field.setText(names[all.indexOf(ProviderLooks.chosen(kind, id))], false)
        field.setOnItemClickListener { _, _, at, _ -> ProviderLooks.choose(kind, id, all[at]); onChange() }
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
