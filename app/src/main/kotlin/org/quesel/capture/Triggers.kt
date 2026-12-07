package org.quesel.capture

import org.quesel.Prefs

/**
 * Screen-edge triggers. Each one is a strip on one edge of the screen with its own gesture, size,
 * position and start mode; its settings are ordinary preferences under `trig_<id>_…` so the
 * settings screens bind to them directly. The ids in use are listed in `triggers`.
 */
class Trigger(val id: String) {
    fun key(name: String) = "trig_${id}_$name"
    private fun b(n: String, d: Boolean) = Prefs.sp.getBoolean(key(n), d)
    private fun s(n: String, d: String) = Prefs.sp.getString(key(n), d)?.takeIf { it.isNotBlank() } ?: d
    private fun i(n: String, d: Int) = runCatching { Prefs.sp.getInt(key(n), d) }.getOrElse { Prefs.sp.getString(key(n), null)?.toIntOrNull() ?: d }

    val enabled get() = b("enabled", true)
    /** bottom | top | left | right */
    val edge get() = s("edge", "bottom")
    /** hold | double | swipe */
    val gesture get() = s("gesture", "hold")
    /** Length along the edge, % of that edge. */
    val lengthPct get() = i("length", 40)
    /** Thickness across the edge, dp. */
    val thicknessDp get() = i("thickness", 20)
    /** Offset along the edge from its centre, % of the edge (right / down positive). */
    val offsetPct get() = i("offset", 0)
    val holdMs get() = i("hold", 450)
    val visible get() = b("visible", true)
    val passthrough get() = b("passthrough", true)
    val haptic get() = b("haptic", true)
    /** Hold gesture: open at the threshold ("hold") or when the finger is lifted ("release"). */
    val openOnHold get() = s("open", "hold") == "hold"
    /** default (the overlay setting) | select | text | translate */
    val mode get() = s("mode", "default")

    val vertical get() = edge == "left" || edge == "right"

    fun describe(): String {
        val g = when (gesture) { "double" -> "Double tap"; "swipe" -> "Swipe in"; else -> "Long press" }
        val m = when (mode) { "select" -> "select"; "text" -> "text"; "translate" -> "translate"; else -> null }
        return "$g · ${edge.replaceFirstChar { it.uppercase() }} edge · $lengthPct%" + (m?.let { " · opens in $it" } ?: "") +
            if (!enabled) " · off" else ""
    }
}

object Triggers {
    private const val KEY = "triggers"

    val ids: List<String> get() = (Prefs.sp.getString(KEY, null) ?: "").split(',').filter { it.isNotBlank() }
    val all: List<Trigger> get() = ids.map { Trigger(it) }

    /** Adds a trigger with default settings on [edge]; returns it. */
    fun add(edge: String = "bottom"): Trigger {
        val id = ((ids.mapNotNull { it.toIntOrNull() }.maxOrNull() ?: 0) + 1).toString()
        val t = Trigger(id)
        Prefs.sp.edit().putString(t.key("edge"), edge).putString(KEY, (ids + id).joinToString(",")).commit()
        return t
    }

    fun remove(id: String) {
        val e = Prefs.sp.edit()
        Prefs.sp.all.keys.filter { it.startsWith("trig_${id}_") }.forEach { e.remove(it) }
        e.putString(KEY, (ids - id).joinToString(",")).commit()
    }

    /**
     * First start, or settings from before triggers could be added: one bottom strip, taking
     * over the old single strip's settings (edge_*).
     */
    fun migrate() {
        val sp = Prefs.sp
        if (sp.contains(KEY)) return
        val e = sp.edit()
        fun copy(old: String, new: String) { sp.all[old]?.let { v ->
            when (v) { is Boolean -> e.putBoolean("trig_1_$new", v); is Int -> e.putInt("trig_1_$new", v); is String -> e.putString("trig_1_$new", v) }
        } }
        copy("edge_enabled", "enabled"); copy("edge_width", "length"); copy("edge_height", "thickness"); copy("edge_offset", "offset")
        copy("edge_hold", "hold"); copy("edge_visible", "visible"); copy("edge_passthrough", "passthrough"); copy("edge_haptic", "haptic")
        copy("edge_open", "open")
        e.putString(KEY, "1").commit()
    }
}
