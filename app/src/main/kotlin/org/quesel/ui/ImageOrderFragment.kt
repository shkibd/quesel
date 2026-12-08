package org.quesel.ui

import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.ProviderOrder
import org.quesel.net.Engines

/**
 * Settings → Search → Provider order: the reverse image search providers in the user's order,
 * moved with a drag handle or the accessibility move actions. The first provider is offered first
 * in the overlay's chip row; with "If the upload fails…" on, the provider after the chosen one is
 * tried once. The order is saved as one comma-separated preference as the rows move.
 */
class ImageOrderFragment : Fragment() {
    private val order = ArrayList<String>()
    private lateinit var adapter: Adapter
    private lateinit var touchHelper: ItemTouchHelper

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        order += Engines.imageOrder
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(16))
        }
        root.addView(TextView(ctx).apply {
            text = "Drag the handles to change the order. The providers are offered in this order; " +
                "with “If the upload fails…” on, the one after the chosen provider is tried once."
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
            setPadding(0, dp(8), 0, dp(12))
        })
        val list = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        adapter = Adapter()
        list.adapter = adapter
        touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
            override fun onMove(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean =
                move(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit
            override fun isLongPressDragEnabled() = false
        })
        touchHelper.attachToRecyclerView(list)
        root.addView(list, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    override fun onResume() {
        super.onResume()
        activity?.title = arguments?.getString("title") ?: "Provider order"
    }

    /** Moves one row; the order is saved after every move. */
    private fun move(from: Int, to: Int): Boolean {
        if (from == to || from !in order.indices || to !in order.indices) return false
        order.add(to, order.removeAt(from))
        adapter.notifyItemMoved(from, to)
        Prefs.put("image_order", ProviderOrder.store(order))
        return true
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val ctx = parent.context
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(56)
            }
            val name = TextView(ctx).apply {
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
            }
            row.addView(name, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val handle = ImageView(ctx).apply {
                setImageResource(R.drawable.ic_drag_handle)
                imageTintList = android.content.res.ColorStateList.valueOf(
                    MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
                scaleType = ImageView.ScaleType.CENTER
                isFocusable = true
            }
            row.addView(handle)
            row.layoutParams = RecyclerView.LayoutParams(
                RecyclerView.LayoutParams.MATCH_PARENT, RecyclerView.LayoutParams.WRAP_CONTENT)
            return Holder(name, handle, row)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val id = order[position]
            val label = Engines.IMAGE_NAMES[id] ?: id
            holder.name.text = label
            holder.handle.contentDescription = "Reorder $label"
            holder.handle.setOnTouchListener { _, event: MotionEvent ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) touchHelper.startDrag(holder)
                false
            }
            ViewCompat.replaceAccessibilityAction(holder.handle,
                AccessibilityNodeInfoCompat.AccessibilityActionCompat(R.id.action_move_up, "Move up"), "Move up") { _, _ ->
                move(holder.bindingAdapterPosition, holder.bindingAdapterPosition - 1)
                true
            }
            ViewCompat.replaceAccessibilityAction(holder.handle,
                AccessibilityNodeInfoCompat.AccessibilityActionCompat(R.id.action_move_down, "Move down"), "Move down") { _, _ ->
                move(holder.bindingAdapterPosition, holder.bindingAdapterPosition + 1)
                true
            }
        }

        override fun getItemCount() = order.size
    }

    private class Holder(val name: TextView, val handle: ImageView, row: View) : RecyclerView.ViewHolder(row)
}
