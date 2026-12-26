package org.quesel.core.net

/** DeepL's target codes: English and Portuguese need a regional variant, other languages do not. */
object DeepLTarget {
    /** Countries whose English spelling is British; every other region gets EN-US. */
    private val BRITISH = setOf("GB", "IE", "AU", "NZ", "IN", "ZA", "SG", "MT")

    /**
     * The DeepL `target_lang` for the two-letter setting [language], using [country] (an ISO 3166
     * code, e.g. `Locale.getDefault().country`) for the variant. Source codes stay plain: DeepL
     * takes no variant there.
     */
    fun target(language: String, country: String): String = when (language.lowercase()) {
        "en" -> if (country.uppercase() in BRITISH) "EN-GB" else "EN-US"
        "pt" -> if (country.uppercase() == "BR") "PT-BR" else "PT-PT"
        else -> language.uppercase()
    }

    /**
     * The `source_lang` for [language], or null when DeepL has to find out itself. It refuses the
     * whole request for a code it does not know, and a guess for a few words of a user interface
     * is often such a language.
     */
    fun source(language: String?): String? = when (val code = language?.lowercase()) {
        "no", "nn" -> "NB"
        in SOURCES -> code?.uppercase()
        else -> null
    }

    private val SOURCES = setOf(
        "ar", "bg", "cs", "da", "de", "el", "en", "es", "et", "fi", "fr", "he", "hu", "id", "it", "ja", "ko", "lt", "lv", "nb",
        "nl", "pl", "pt", "ro", "ru", "sk", "sl", "sv", "th", "tr", "uk", "vi", "zh",
    )
}
