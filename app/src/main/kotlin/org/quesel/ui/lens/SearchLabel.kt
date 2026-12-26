package org.quesel.ui.lens

import com.google.android.material.search.SearchBar

/**
 * On a narrow screen the icons beside it can leave the search field too little room for its hint:
 * then it shows its icon alone instead of a letter or a dot of the word.
 */
internal fun SearchBar.hideHintWithoutRoom() {
    textView.addOnLayoutChangeListener { _, l, _, r, _, _, _, _, _ ->
        val room = r - l - textView.compoundPaddingLeft - textView.compoundPaddingRight
        textView.alpha = if (textView.paint.measureText(hint.toString()) <= room) 1f else 0f
    }
}
