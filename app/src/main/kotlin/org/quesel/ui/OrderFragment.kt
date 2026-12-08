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

/**
 * A reorderable list stored as one comma-separated preference. Every reorderable list in the
 * settings is this screen with its own ids and labels: image providers, selection actions and AI
 * chat providers are moved the same way, so they behave and look alike.
 */
abstract class OrderFragment : Fragment() {
    protected abstract val prefKey: String

    /** The known ids in their current order, unknown saved ids filtered out. */
    protected abstract fun current(): List<String>

    protected abstract fun label(id: String): String

    protected abstract val intro: String

    private val order = ArrayList<String>()
    private lateinit var adapter: Adapter
    private lateinit var touchHelper: ItemTouchHelper

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        order += current()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(16))
        }
        root.addView(TextView(ctx).apply {
            text = intro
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
        activity?.title = arguments?.getString("title") ?: "Order"
    }

    /** Moves one row; the order is saved after every move. */
    private fun move(from: Int, to: Int): Boolean {
        if (from == to || from !in order.indices || to !in order.indices) return false
        order.add(to, order.removeAt(from))
        adapter.notifyItemMoved(from, to)
        Prefs.put(prefKey, ProviderOrder.store(order))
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
            val text = label(id)
            holder.name.text = text
            holder.handle.contentDescription = "Reorder $text"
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

/** Settings → Overlay → Action order: the chips under a selection. */
class ActionOrderFragment : OrderFragment() {
    override val prefKey get() = "action_order"
    override val intro get() = "Drag the handles to change the order. Only the actions that apply to the selection are shown, in this order."
    override fun current() = SelectionActions.order()
    override fun label(id: String) = SelectionActions.label(id)
}

/** Settings → AI assistant → AI chat order: Duck.ai, Ask Brave and the custom endpoints. */
class ChatOrderFragment : OrderFragment() {
    override val prefKey get() = "chat_order"
    override val intro get() = "Drag the handles to change the order. The first provider answers when you tap AI chat; the others can be picked in the panel."
    override fun current() = ChatProviders.order()
    override fun label(id: String) = ChatProviders.label(id)
}
