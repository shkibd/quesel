package org.quesel.ui

import android.content.Intent
import android.net.Uri
import android.util.Patterns

/** Smart actions for text found on screen: links, e-mail, phone numbers, Wi-Fi QR, geo, etc. */
object Entities {
    class Action(val label: String, val intent: Intent)

    fun find(text: String): List<Action> {
        val out = LinkedHashMap<String, Action>()
        fun add(key: String, a: Action) { if (out.size < 8) out.putIfAbsent(key, a) }
        Patterns.WEB_URL.matcher(text).let { m ->
            while (m.find()) {
                val raw = m.group().trimEnd('.', ',', ')', ';')
                if (raw.contains('@') || !raw.contains('.')) continue
                if (!raw.contains("://") && raw.count { it == '.' } < 1) continue
                val url = if (raw.startsWith("http", true)) raw else "https://$raw"
                add("u:$url", Action(raw.removePrefix("https://").removePrefix("http://").take(40), Intent(Intent.ACTION_VIEW, Uri.parse(url))))
            }
        }
        Patterns.EMAIL_ADDRESS.matcher(text).let { m ->
            while (m.find()) add("e:" + m.group(), Action(m.group(), Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + m.group()))))
        }
        Patterns.PHONE.matcher(text).let { m ->
            while (m.find()) {
                val p = m.group(); val digits = p.count { it.isDigit() }
                if (digits in 7..15 && !p.contains('.') && !Regex("""^\d{4}-\d{2}-\d{2}$""").matches(p.trim()))
                    add("p:$digits" + p.filter { it.isDigit() }, Action(p.trim(), Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + p.filter { it.isDigit() || it == '+' }))))
            }
        }
        return out.values.toList()
    }

    /** Actions for a decoded QR/barcode payload. */
    fun forCode(payload: String): List<Action> {
        val t = payload.trim()
        return when {
            t.startsWith("http://", true) || t.startsWith("https://", true) ->
                listOf(Action("Open link", Intent(Intent.ACTION_VIEW, Uri.parse(t))))
            t.startsWith("mailto:", true) || t.startsWith("tel:", true) || t.startsWith("sms:", true) || t.startsWith("geo:", true) ->
                listOf(Action("Open", Intent(Intent.ACTION_VIEW, Uri.parse(t))))
            t.startsWith("WIFI:", true) -> listOf(Action("Wi-Fi settings", Intent(android.provider.Settings.ACTION_WIFI_SETTINGS)))
            t.startsWith("BEGIN:VCARD", true) || t.startsWith("BEGIN:VEVENT", true) -> emptyList()
            else -> find(t)
        }
    }
}
