package org.quesel.ui

import android.content.Context
import android.os.Bundle
import android.util.AttributeSet
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.widget.PopupMenu
import com.google.android.material.materialswitch.MaterialSwitch
import org.quesel.R
import org.quesel.core.net.OwnSearchKind
import org.quesel.net.SearchList

/**
 * Settings → Search → Web search and Image search: every service in the user's order, each
 * switched on or off here, changed with a tap ([SearchServiceDialog]) and moved by its handle.
 * Services of the user's own are added below the list.
 */
abstract class SearchServicesFragment(private val list: SearchList) : OrderFragment() {
    private val icons = ProviderIconPick(this) { _, _ -> reload() }

    override val prefKey get() = list.orderKey
    override val intro get() = getString(R.string.set_services_intro)
    override val rowLayout get() = R.layout.item_service_row
    override fun current() = list.order
    override fun label(id: String) = list.name(id)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        icons.restore(savedInstanceState)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        icons.save(outState)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.findViewById<View>(R.id.order_add).run {
            visibility = View.VISIBLE
            setOnClickListener(::add)
        }
    }

    override fun bindRow(row: View, id: String) {
        val name = list.name(id)
        val own = list.own(id)
        val chosen = id == list.chosen
        ProviderIconPick.into(row.findViewById<ImageView>(R.id.service_icon), list.kind, id, name)
        row.findViewById<TextView>(R.id.service_summary).run {
            text = when {
                chosen && own != null -> getString(R.string.set_service_default_named, own.url)
                chosen -> getString(R.string.set_service_default)
                else -> own?.url
            }
            visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
        }
        row.findViewById<MaterialSwitch>(R.id.service_on).run {
            setOnCheckedChangeListener(null) // the row may have been another service's
            isChecked = list.isOffered(id)
            // Searches go there, so it is always among them: there is nothing to switch.
            visibility = if (chosen) View.INVISIBLE else View.VISIBLE
            contentDescription = getString(R.string.set_service_offer, name)
            setOnCheckedChangeListener { _, on -> list.offer(id, on) }
        }
        row.setOnClickListener { SearchServiceDialog(this, list, icons) { reload() }.edit(id) }
    }

    private fun add(anchor: View) {
        val dialog = SearchServiceDialog(this, list, icons) { reload() }
        if (list.image) { dialog.add(OwnSearchKind.UPLOAD); return }
        PopupMenu(anchor.context, anchor).apply {
            for ((kind, title) in listOf(OwnSearchKind.SEARXNG to R.string.set_service_add_searxng, OwnSearchKind.WEBSITE to R.string.set_service_add_website))
                menu.add(title).setOnMenuItemClickListener { dialog.add(kind); true }
        }.show()
    }
}

class WebServicesFragment : SearchServicesFragment(SearchList.WEB)

class ImageServicesFragment : SearchServicesFragment(SearchList.IMAGE)

/** The rows that open these pages: they name what is offered, in order. */
abstract class SearchServicesPreference(context: Context, attrs: AttributeSet?, private val list: SearchList) : OrderSummaryPreference(context, attrs) {
    override fun order() = list.offered().map { it.first }
    override fun label(id: String) = list.name(id)
}

class WebServicesPreference @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    SearchServicesPreference(context, attrs, SearchList.WEB)

class ImageServicesPreference @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    SearchServicesPreference(context, attrs, SearchList.IMAGE)
