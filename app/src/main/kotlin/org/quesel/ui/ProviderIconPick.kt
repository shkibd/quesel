package org.quesel.ui

import android.net.Uri
import android.os.Bundle
import android.widget.ImageView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import com.google.android.material.snackbar.Snackbar
import org.quesel.App
import org.quesel.R
import org.quesel.runSafely
import org.quesel.ui.lens.ResultKind

/**
 * Changing how a provider looks, for a settings [page]: the sheet with the icons, and the picture
 * the user may pick instead. [changed] runs when the page has something new to show. Made with
 * the page, because a picked picture can arrive after the app was stopped meanwhile.
 */
internal class ProviderIconPick(private val page: Fragment, private val changed: (ResultKind, String) -> Unit) {
    private var picking: Pair<ResultKind, String>? = null
    private val picker = page.registerForActivityResult(ActivityResultContracts.OpenDocument(), ::picked)

    fun restore(state: Bundle?) {
        val kind = ResultKind.ofOrNull(state?.getString("picking_kind"))
        val id = state?.getString("picking_id")
        if (kind != null && id != null) picking = kind to id
    }

    fun save(state: Bundle) {
        picking?.let { (kind, id) -> state.putString("picking_kind", kind.id); state.putString("picking_id", id) }
    }

    fun open(kind: ResultKind, id: String, name: String) = ProviderIconSheet.show(page.requireContext(), kind, id, name,
        onPicture = { picking = kind to id; picker.launch(arrayOf("image/*")) }, onChange = { changed(kind, id) })

    private fun picked(uri: Uri?) {
        val (kind, id) = picking ?: return
        picking = null
        val resolver = page.context?.contentResolver ?: return
        uri ?: return
        App.io.execute {
            val kept = runSafely { ProviderIcons.keep(resolver, uri) }
            App.ui {
                kept.onSuccess { icon -> ProviderIcons.choose(kind, id, icon) }
                val root = page.view?.takeIf { page.isAdded } ?: return@ui
                kept.onFailure { page.getString(R.string.set_icon_picture_failed, it.message).let { text -> Snackbar.make(root, text, snackTime(text)).show() } }
                changed(kind, id)
            }
        }
    }

    companion object {
        /** Shows the provider's icon in [view]; a picture that is read later only when it is still the one wanted. */
        fun into(view: ImageView, kind: ResultKind, id: String, name: String) {
            view.tag = "${kind.id}/$id"
            val chosen = ProviderIcons.chosen(kind, id)
            ProviderIcons.show(view.context, kind, id, name) { icon, picture ->
                if (view.tag != "${kind.id}/$id" || ProviderIcons.chosen(kind, id) != chosen) return@show
                view.setImageDrawable(icon)
                view.imageTintList = if (picture) null else android.content.res.ColorStateList.valueOf(
                    view.context.themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
            }
        }
    }
}
