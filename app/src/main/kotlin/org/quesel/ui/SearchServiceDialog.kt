package org.quesel.ui

import android.view.LayoutInflater
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.quesel.OwnSearches
import org.quesel.R
import org.quesel.core.net.OwnSearch
import org.quesel.core.net.OwnSearchKind
import org.quesel.core.settings.SettingsImport
import org.quesel.core.settings.SettingsSchema
import org.quesel.net.Net
import org.quesel.net.SearchList

/** Adds a search service of the user's own, or changes one; a built-in service has only its look and the default. */
internal class SearchServiceDialog(
    private val page: Fragment, private val list: SearchList, private val icons: ProviderIconPick, private val changed: () -> Unit,
) {
    fun add(kind: OwnSearchKind) = show(null, kind, null)

    fun edit(id: String) = list.own(id).let { show(id, it?.kind, it) }

    /** [id] null: a new service; [kind] null: a built-in one. */
    private fun show(id: String?, kind: OwnSearchKind?, own: OwnSearch?) {
        val ctx = page.requireContext()
        val box = LayoutInflater.from(ctx).inflate(R.layout.dialog_search_service, null)
        val fields = kind?.let { Fields(box, it, own) }
        if (fields == null) box.findViewById<View>(R.id.service_own).visibility = View.GONE
        val byDefault = box.findViewById<MaterialSwitch>(R.id.service_default)
        byDefault.isChecked = id != null && id == list.chosen
        byDefault.isEnabled = !byDefault.isChecked // another one is made the default instead
        box.findViewById<View>(R.id.service_look).run {
            if (id == null) visibility = View.GONE else setOnClickListener { icons.open(list.kind, id, list.name(id)) }
        }
        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(if (id == null) ctx.getString(title(kind)) else list.name(id))
            .setView(box)
            .setPositiveButton(R.string.set_save, null)
            .setNegativeButton(R.string.set_cancel, null)
            .apply { if (own != null) setNeutralButton(R.string.set_delete, null) }
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val service = if (fields == null) null else fields.read(id ?: OwnSearches.newId()) ?: return@setOnClickListener
                service?.let(OwnSearches::save)
                if (byDefault.isChecked) (service?.id ?: id)?.let(list::choose)
                dialog.dismiss()
                changed()
            }
            if (own != null) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { dialog.dismiss(); confirmRemove(own) }
        }
        dialog.show()
    }

    private fun title(kind: OwnSearchKind?) = when (kind) {
        OwnSearchKind.SEARXNG -> R.string.set_service_add_searxng
        OwnSearchKind.UPLOAD -> R.string.set_service_add_upload
        else -> R.string.set_service_add_website
    }

    private fun confirmRemove(own: OwnSearch) {
        MaterialAlertDialogBuilder(page.requireContext())
            .setTitle(page.getString(R.string.set_service_remove, own.name))
            .setPositiveButton(R.string.set_delete) { _, _ ->
                list.remove(own)
                ProviderIcons.choose(list.kind, own.id, null)
                ProviderLooks.choose(list.kind, own.id, null)
                changed()
            }
            .setNegativeButton(R.string.set_cancel, null)
            .show()
    }

    /** The fields of a service of [kind], filled from [own]. */
    private class Fields(box: View, private val kind: OwnSearchKind, own: OwnSearch?) {
        private val urlLayout = box.findViewById<TextInputLayout>(R.id.url_layout)
        private val url = box.findViewById<TextInputEditText>(R.id.url)
        private val name = box.findViewById<TextInputEditText>(R.id.name)
        private val fieldLayout = box.findViewById<TextInputLayout>(R.id.field_layout)
        private val field = box.findViewById<TextInputEditText>(R.id.field)
        private val inApp = box.findViewById<MaterialSwitch>(R.id.in_app)

        init {
            url.setText(own?.url.orEmpty())
            name.setText(own?.name.orEmpty())
            field.setText(own?.field ?: OwnSearch.DEFAULT_FIELD)
            inApp.isChecked = own?.inApp == true
            urlLayout.helperText = box.context.getString(when (kind) {
                OwnSearchKind.SEARXNG -> R.string.set_service_address_searxng
                OwnSearchKind.WEBSITE -> R.string.set_service_address_website
                OwnSearchKind.UPLOAD -> R.string.set_service_address_upload
            })
            fieldLayout.visibility = if (kind == OwnSearchKind.UPLOAD) View.VISIBLE else View.GONE
            for (id in listOf(R.id.in_app, R.id.in_app_summary))
                box.findViewById<View>(id).visibility = if (kind == OwnSearchKind.SEARXNG) View.VISIBLE else View.GONE
        }

        /** The service as typed, or null after an error was put on its field. */
        fun read(id: String): OwnSearch? {
            val address = url.text?.toString()?.trim().orEmpty().let { if (kind == OwnSearchKind.SEARXNG) it.trimEnd('/') else it }
            val part = field.text?.toString()?.trim().orEmpty()
            urlLayout.error = null; fieldLayout.error = null
            if (!OwnSearch.accepts(kind, address, Net::isAllowedUrl)) {
                val template = kind == OwnSearchKind.WEBSITE && !SettingsImport.isCustomSearchTemplate(address)
                urlLayout.error = url.context.getString(if (template) R.string.set_custom_url_template_error else R.string.set_https_error)
                return null
            }
            if (kind == OwnSearchKind.UPLOAD && !SettingsSchema.isSafeFormField(part)) {
                fieldLayout.error = field.context.getString(R.string.set_custom_image_field_error)
                return null
            }
            val called = name.text?.toString()?.trim().orEmpty().ifEmpty { OwnSearch.nameFor(address) }
            return OwnSearch(id, kind, called, address, part.ifEmpty { OwnSearch.DEFAULT_FIELD }, kind == OwnSearchKind.SEARXNG && inApp.isChecked)
        }
    }
}
