package org.quesel.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.ProviderOrder

/**
 * A reorderable list stored as one comma-separated preference. Every reorderable list in the
 * settings is this screen with its own ids and labels: search services, selection actions and AI
 * chat providers are moved the same way, so they behave and look alike.
 */
abstract class OrderFragment : Fragment() {
    protected abstract val prefKey: String

    /** The known ids in their current order, unknown saved ids filtered out. */
    protected abstract fun current(): List<String>

    protected abstract fun label(id: String): String

    protected abstract val intro: String

    /** A row: it has the name (`order_name`) and the handle (`order_handle`), and what [bindRow] fills. */
    protected open val rowLayout: Int get() = R.layout.item_order_row

    /** Fills what a list has in its rows beside name and handle. */
    protected open fun bindRow(row: View, id: String) = Unit

    private val order = ArrayList<String>()
    private lateinit var adapter: Adapter
    private lateinit var touchHelper: ItemTouchHelper

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        order += current()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val root = inflater.inflate(R.layout.fragment_order, container, false)
        root.findViewById<TextView>(R.id.intro).text = intro
        val list = root.findViewById<RecyclerView>(R.id.order_list)
        list.layoutManager = LinearLayoutManager(requireContext())
        adapter = Adapter()
        list.adapter = adapter
        touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
            override fun onMove(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean =
                move(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit
            override fun isLongPressDragEnabled() = false
        })
        touchHelper.attachToRecyclerView(list)
        return root
    }

    override fun onResume() {
        super.onResume()
        activity?.title = arguments?.getString("title") ?: getString(R.string.set_order)
    }

    /** Shows the list anew after one of its entries was changed, added or removed. */
    protected fun reload() {
        order.clear()
        order += current()
        // The whole list: a new default changes two rows, and there are only a few.
        @Suppress("NotifyDataSetChanged") if (view != null) adapter.notifyDataSetChanged()
    }

    /** Moves one row; the order is saved after every move. */
    private fun move(from: Int, to: Int): Boolean {
        if (from == to || from !in order.indices || to !in order.indices) return false
        order.add(to, order.removeAt(from))
        adapter.notifyItemMoved(from, to)
        Prefs.put(prefKey, ProviderOrder.store(order))
        return true
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val row = LayoutInflater.from(parent.context).inflate(rowLayout, parent, false)
            return Holder(row, row.findViewById(R.id.order_name), row.findViewById(R.id.order_handle))
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val id = order[position]
            val text = label(id)
            holder.name.text = text
            bindRow(holder.itemView, id)
            holder.handle.contentDescription = getString(R.string.set_reorder_named, text)
            holder.handle.setImageResource(R.drawable.ic_drag_handle)
            holder.handle.setOnTouchListener { _, event: MotionEvent ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) touchHelper.startDrag(holder)
                false
            }
            ViewCompat.replaceAccessibilityAction(holder.handle,
                AccessibilityNodeInfoCompat.AccessibilityActionCompat(R.id.action_move_up, getString(R.string.set_move_up)), getString(R.string.set_move_up)) { _, _ ->
                move(holder.bindingAdapterPosition, holder.bindingAdapterPosition - 1)
                true
            }
            ViewCompat.replaceAccessibilityAction(holder.handle,
                AccessibilityNodeInfoCompat.AccessibilityActionCompat(R.id.action_move_down, getString(R.string.set_move_down)), getString(R.string.set_move_down)) { _, _ ->
                move(holder.bindingAdapterPosition, holder.bindingAdapterPosition + 1)
                true
            }
        }

        override fun getItemCount() = order.size
    }

    private class Holder(row: View, val name: TextView, val handle: ImageView) : RecyclerView.ViewHolder(row)
}

/** Settings → Overlay → Action order: the chips under a selection. */
class ActionOrderFragment : OrderFragment() {
    override val prefKey get() = "action_order"
    override val intro get() = getString(R.string.set_action_order_intro)
    override fun current() = SelectionActions.order()
    override fun label(id: String) = SelectionActions.label(id)
}

/** Settings → AI assistant → AI chat order: Duck.ai, Ask Brave and the custom endpoints. */
class ChatOrderFragment : OrderFragment() {
    override val prefKey get() = "chat_order"
    override val intro get() = getString(R.string.set_chat_order_intro)
    override fun current() = ChatProviders.order()
    override fun label(id: String) = ChatProviders.label(id)
}
