package org.quesel.core.net

/**
 * The known blocklists offered by "Add a preset list", plus the one-way migration from the old
 * "Use a full host list" switch. Kept in core so the URL bookkeeping and migration are tested
 * without Android.
 */
object BlocklistPresets {
    data class Preset(val name: String, val url: String, val description: String)

    const val STEVEN_BLACK_URL = "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts"

    val all: List<Preset> = listOf(
        Preset(
            "StevenBlack unified hosts",
            STEVEN_BLACK_URL,
            "Ads, trackers and malware; hosts-file format, about 80,000 entries.",
        ),
        Preset(
            "HaGeZi Light",
            "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/light.txt",
            "Basic protection against ads, trackers and telemetry; ||host^ rules.",
        ),
        Preset(
            "HaGeZi Multi Pro",
            "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/pro.txt",
            "Extended protection against ads, trackers, malware and scams; ||host^ rules.",
        ),
        Preset(
            "OISD small",
            "https://small.oisd.nl/domainswild2",
            "Small ads and tracking list; plain domains, subdomains included.",
        ),
    )

    /** Adds [url] once, preserving the order of the existing list. */
    fun add(urls: List<String>, url: String): List<String> = if (url in urls) urls else urls + url

    /** The removed full-list switch becomes the StevenBlack preset on the next start. */
    fun migrated(urls: List<String>, fullListWasOn: Boolean): List<String> =
        if (fullListWasOn) add(urls, STEVEN_BLACK_URL) else urls
}
