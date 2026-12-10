package org.quesel.core.net

/**
 * Checks for the values put into multipart/form-data headers. A field or file name comes from
 * settings (the custom image search's field), so a value that could close the quoted parameter
 * or start a new header line is refused instead of written.
 */
object FormFields {
    private val MIME = Regex("""^[A-Za-z0-9!#$&^_.+-]+/[A-Za-z0-9!#$&^_.+-]+$""")

    /** [v] unchanged, for a quoted Content-Disposition parameter; throws if it contains a control character, `"` or `\`. */
    fun param(v: String): String {
        require(v.isNotEmpty() && v.none { it < ' ' || it == '"' || it == '\\' || it == '\u007f' }) { "invalid form field name" }
        return v
    }

    /** [v] unchanged if it is a plain `type/subtype`; throws otherwise. */
    fun mime(v: String): String {
        require(MIME.matches(v)) { "invalid MIME type" }
        return v
    }
}
