package org.quesel.core.net

/**
 * Reads host names from the blocklist formats users paste or download:
 *  - hosts files: `0.0.0.0 host` or `127.0.0.1 host`, one per line, `#` starts a comment;
 *  - plain lists: one host per line;
 *  - Adblock-style rules of the form `||host^`.
 *
 * Everything else (`!` comments, exception rules, element rules, IP addresses, ports, wildcards
 * in the middle of a name) is ignored. Names are lowercased; a name blocks its subdomains too,
 * which is how the in-app result blocker compares hosts.
 */
object BlocklistParser {
    fun parse(text: String): Set<String> = HostList.parse(text)
}
