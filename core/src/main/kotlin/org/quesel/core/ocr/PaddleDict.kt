package org.quesel.core.ocr

/**
 * Minimal reader for PaddleOCR character dictionaries: the `PostProcess.character_dict` list of
 * an inference YAML file, and the `ppocr_keys_*.txt` form used by PP-OCRv6.
 *
 * Only the scalar forms used by PaddleOCR dictionaries are supported: plain, single-quoted and
 * double-quoted entries. This is deliberately not a general YAML parser.
 */
object PaddleDict {

    /**
     * Reads a `ppocr_keys_*.txt` dictionary: one character per line, line 0 is the CTC blank and
     * the last line is a space. [PaddleRecognizer] expects only the characters (class c = dict[c - 1],
     * with the class after the dictionary as space), so both boundary lines are removed.
     */
    fun parseTxt(text: String): List<String> {
        var lines = text.removePrefix("\uFEFF").split('\n').map { it.removeSuffix("\r") }
        // A final newline produces an empty last element; it is not a dictionary entry.
        while (lines.isNotEmpty() && lines.last().isEmpty()) lines = lines.dropLast(1)
        if (lines.isNotEmpty() && lines.first().isEmpty()) lines = lines.drop(1)
        if (lines.isNotEmpty() && lines.last() == " ") lines = lines.dropLast(1)
        return lines
    }

    fun parseYaml(yaml: String): List<String> {
        val lines = yaml.split('\n')
        var index = 0
        var postProcessIndent = -1
        while (index < lines.size) {
            val line = lines[index]
            if (line.substringBefore('#').trim() == "PostProcess:") {
                postProcessIndent = indentOf(line)
                index++
                break
            }
            index++
        }
        if (postProcessIndent < 0) return emptyList()

        var foundDict = false
        while (index < lines.size) {
            val line = lines[index]
            if (line.isBlank()) {
                index++
                continue
            }
            val trimmed = line.trimStart()
            if (trimmed.startsWith("#")) {
                index++
                continue
            }
            if (indentOf(line) <= postProcessIndent) break
            if (trimmed.substringBefore('#').trim() == "character_dict:") {
                foundDict = true
                index++
                break
            }
            index++
        }
        if (!foundDict) return emptyList()

        val result = ArrayList<String>()
        var itemIndent = -1
        while (index < lines.size) {
            val line = lines[index]
            index++
            if (line.isBlank()) continue
            val trimmed = line.trimStart()
            if (trimmed.startsWith("#")) continue
            val indent = indentOf(line)
            if (itemIndent < 0) itemIndent = indent
            if (indent != itemIndent || !trimmed.startsWith("-")) break
            val afterDash = trimmed.substring(1)
            if (afterDash.isNotEmpty() && !afterDash[0].isWhitespace()) break
            result.add(parseScalar(afterDash.trimStart()))
        }
        return result
    }

    private fun indentOf(line: String): Int {
        var i = 0
        while (i < line.length && line[i] == ' ') i++
        return i
    }

    private fun parseScalar(raw: String): String {
        if (raw.isEmpty()) return ""
        return when (raw[0]) {
            '\'' -> parseSingleQuoted(raw)
            '"' -> parseDoubleQuoted(raw)
            else -> parsePlain(raw)
        }
    }

    private fun parseSingleQuoted(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 1
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\'') {
                if (i + 1 < raw.length && raw[i + 1] == '\'') {
                    sb.append('\'')
                    i += 2
                } else {
                    return sb.toString()
                }
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    private fun parseDoubleQuoted(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 1
        while (i < raw.length) {
            val c = raw[i]
            if (c == '"') return sb.toString()
            if (c != '\\') {
                sb.append(c)
                i++
                continue
            }
            i++
            if (i >= raw.length) break
            when (val escape = raw[i]) {
                '0' -> { sb.append('\u0000'); i++ }
                'a' -> { sb.append('\u0007'); i++ }
                'b' -> { sb.append('\b'); i++ }
                't' -> { sb.append('\t'); i++ }
                'n' -> { sb.append('\n'); i++ }
                'v' -> { sb.append('\u000B'); i++ }
                'f' -> { sb.append('\u000C'); i++ }
                'r' -> { sb.append('\r'); i++ }
                'e' -> { sb.append('\u001B'); i++ }
                ' ' -> { sb.append(' '); i++ }
                '"' -> { sb.append('"'); i++ }
                '/' -> { sb.append('/'); i++ }
                '\\' -> { sb.append('\\'); i++ }
                'N' -> { sb.append('\u0085'); i++ }
                '_' -> { sb.append('\u00A0'); i++ }
                'L' -> { sb.append('\u2028'); i++ }
                'P' -> { sb.append('\u2029'); i++ }
                'x' -> i = appendHexEscape(sb, raw, i + 1, 2)
                'u' -> i = appendHexEscape(sb, raw, i + 1, 4)
                'U' -> i = appendHexEscape(sb, raw, i + 1, 8)
                else -> { sb.append(escape); i++ }
            }
        }
        return sb.toString()
    }

    /** Parses [digits] hex digits starting at [start]; returns the next unread index. */
    private fun appendHexEscape(sb: StringBuilder, raw: String, start: Int, digits: Int): Int {
        if (start + digits > raw.length) return raw.length
        val code = raw.substring(start, start + digits).toIntOrNull(16)
        if (code == null) {
            sb.append('\\')
            return start
        }
        if (code <= 0xFFFF) {
            sb.append(code.toChar())
        } else {
            sb.append(String(Character.toChars(code)))
        }
        return start + digits
    }

    private fun parsePlain(raw: String): String {
        var end = raw.length
        var i = 0
        while (i < raw.length) {
            if (raw[i] == '#' && (i == 0 || raw[i - 1].isWhitespace())) {
                end = i
                break
            }
            i++
        }
        return raw.substring(0, end).trim()
    }
}
