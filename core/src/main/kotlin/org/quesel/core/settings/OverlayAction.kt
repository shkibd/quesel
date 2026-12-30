package org.quesel.core.settings

/**
 * What the search bar's screen button does; [id] is the `screen_button` setting.
 * An unknown stored value is [IMAGE]: it searches the screen, it never uploads it to a translator or AI.
 */
enum class ScreenAction(val id: String) {
    IMAGE("image"),
    TRANSCRIBE("transcribe"),
    TRANSLATE("translate"),
    CHAT("chat"),
    ;

    companion object {
        fun of(id: String?): ScreenAction? = entries.firstOrNull { it.id == id }
    }
}

/**
 * What the overlay does right after a region is selected; [wire] is the `after_select` setting.
 * An unknown stored value is [NONE]: an unknown action must never start reading or uploading.
 */
enum class AfterSelection(val wire: String) {
    TEXT("text"),
    TRANSLATE("translate"),
    SEARCH("search_text"),
    IMAGE("image"),
    CHAT("chat"),
    NONE("none"),
    ;

    /** Whether it starts with the text of the region; the others take its picture, or nothing. */
    val reads get() = this == TEXT || this == TRANSLATE || this == SEARCH

    companion object {
        fun of(wire: String?): AfterSelection? = entries.firstOrNull { it.wire == wire }
    }
}
