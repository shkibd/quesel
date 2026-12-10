package org.quesel.ui

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import org.quesel.App
import org.quesel.R
import org.quesel.core.history.HistoryEntry
import org.quesel.core.history.HistoryKind
import org.quesel.core.net.TextEngine
import org.quesel.history.HistoryStore
import org.quesel.net.Engines

/** A date heading or one recorded search; rows are compared by identity for [DiffUtil]. */
sealed class HistoryRow {
    data class Day(val label: String) : HistoryRow()
    data class Item(val entry: HistoryEntry) : HistoryRow()
}

/**
 * The history list. Rows come from [R.layout.item_history] and [R.layout.item_history_day]; the
 * JPEG check and decode run on [App.bg], and a result is only drawn while this list is alive.
 */
class HistoryAdapter(
    private val onOpen: (HistoryEntry) -> Unit,
    private val onDelete: (HistoryEntry) -> Unit,
    private val isAlive: () -> Boolean,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private class ItemHolder(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = view.findViewById(R.id.icon)
        val title: TextView = view.findViewById(R.id.title)
        val meta: TextView = view.findViewById(R.id.meta)
        val thumb: ImageView = view.findViewById(R.id.thumb)
    }

    private class DayHolder(view: View) : RecyclerView.ViewHolder(view) {
        val text: TextView = view.findViewById(R.id.day)
    }

    private val rows = ArrayList<HistoryRow>()

    /** One time formatter, rebuilt only when the user changes the locale; binds run on the UI thread. */
    private var timeLocale: Locale? = null
    private var timeFormat: DateTimeFormatter? = null

    /** Decoded thumbnails: ~100 KB each at most, so scrolls do not decode the files again. */
    private val thumbs = object : android.util.LruCache<Long, Bitmap>(4 shl 20) {
        override fun sizeOf(key: Long, value: Bitmap) = value.byteCount
    }

    fun submit(newRows: List<HistoryRow>) {
        val old = rows.toList()
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = newRows.size
            override fun areItemsTheSame(a: Int, b: Int): Boolean = when {
                old[a] is HistoryRow.Day && newRows[b] is HistoryRow.Day ->
                    (old[a] as HistoryRow.Day).label == (newRows[b] as HistoryRow.Day).label
                old[a] is HistoryRow.Item && newRows[b] is HistoryRow.Item ->
                    (old[a] as HistoryRow.Item).entry.id == (newRows[b] as HistoryRow.Item).entry.id
                else -> false
            }
            override fun areContentsTheSame(a: Int, b: Int) = old[a] == newRows[b]
        })
        rows.clear()
        rows.addAll(newRows)
        diff.dispatchUpdatesTo(this)
    }

    fun rowAt(position: Int): HistoryRow? = rows.getOrNull(position)

    fun evictThumbnails() = thumbs.evictAll()

    override fun getItemCount() = rows.size

    override fun getItemViewType(position: Int) = if (rows[position] is HistoryRow.Day) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == 1) DayHolder(inflater.inflate(R.layout.item_history_day, parent, false))
        else ItemHolder(inflater.inflate(R.layout.item_history, parent, false))
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is HistoryRow.Day -> (holder as DayHolder).text.text = row.label
            is HistoryRow.Item -> bind(holder as ItemHolder, row.entry)
        }
    }

    private fun bind(holder: ItemHolder, entry: HistoryEntry) {
        holder.icon.setImageResource(iconFor(entry.kind))
        holder.icon.imageTintList = ColorStateList.valueOf(holder.itemView.themeColor(androidx.appcompat.R.attr.colorPrimary))
        holder.title.text = entry.text.ifBlank { titleFor(holder.itemView.context, entry.kind) }
        holder.meta.text = buildString {
            append(providerLabel(holder.itemView.context, entry))
            if (entry.from.isNotEmpty() && entry.to.isNotEmpty()) append(" · ").append(entry.from).append(" → ").append(entry.to)
            append(" · ").append(timeLabel(entry.time))
        }
        holder.thumb.setImageDrawable(null)
        holder.thumb.tag = entry.id
        holder.thumb.visibility = if (entry.thumbnail.isNotEmpty()) View.VISIBLE else View.GONE
        holder.itemView.setOnClickListener { onOpen(entry) }
        holder.itemView.setOnLongClickListener { onDelete(entry); true }
        if (entry.thumbnail.isEmpty()) return
        val cached = thumbs.get(entry.id)
        if (cached != null) { holder.thumb.setImageBitmap(cached); return }
        App.io.execute {
            // The JPEG is 320 px; the 52 dp view shows ~160 px at 3x. Reading and decrypting it
            // waits on the disk and the Keystore, so it runs on the I/O pool, never while scrolling.
            val jpeg = HistoryStore.thumbnailBytes(entry)
            val bitmap = jpeg?.let { BitmapFactory.decodeByteArray(it, 0, it.size, BitmapFactory.Options().apply { inSampleSize = 2 }) }
            if (bitmap != null && isAlive()) thumbs.put(entry.id, bitmap)
            App.ui {
                if (!isAlive() || holder.thumb.tag != entry.id) return@ui
                // The name looked like a thumbnail but the file is gone or invalid: no empty box.
                if (bitmap == null) holder.thumb.visibility = View.GONE else holder.thumb.setImageBitmap(bitmap)
            }
        }
    }

    private fun iconFor(kind: HistoryKind) = when (kind) {
        HistoryKind.TEXT -> R.drawable.ic_search
        HistoryKind.IMAGE, HistoryKind.IMAGE_TEXT -> R.drawable.ic_image_search
        HistoryKind.AI -> R.drawable.ic_ai
        HistoryKind.TRANSLATE, HistoryKind.TRANSLATE_SCREEN -> R.drawable.ic_translate
        HistoryKind.CODE -> R.drawable.ic_qr
    }

    private fun titleFor(ctx: android.content.Context, kind: HistoryKind) = when (kind) {
        HistoryKind.TEXT -> ctx.getString(R.string.set_search)
        HistoryKind.IMAGE -> ctx.getString(R.string.set_image_search)
        HistoryKind.IMAGE_TEXT -> ctx.getString(R.string.set_image_search_words)
        HistoryKind.AI -> ctx.getString(R.string.set_ai_question)
        HistoryKind.TRANSLATE -> ctx.getString(R.string.set_translation)
        HistoryKind.TRANSLATE_SCREEN -> ctx.getString(R.string.set_screen_translation)
        HistoryKind.CODE -> ctx.getString(R.string.set_code)
    }

    private fun providerLabel(ctx: android.content.Context, entry: HistoryEntry): String = when (entry.kind) {
        HistoryKind.TEXT -> TextEngine.of(entry.provider)?.label ?: entry.provider.replaceFirstChar { it.uppercase() }
        HistoryKind.IMAGE, HistoryKind.IMAGE_TEXT -> Engines.IMAGE_NAMES[entry.provider] ?: entry.provider
        HistoryKind.TRANSLATE, HistoryKind.TRANSLATE_SCREEN -> Engines.TRANSLATOR_NAMES[entry.provider]
            ?: if (entry.provider == "gt") ctx.getString(R.string.set_google_translate) else entry.provider.replaceFirstChar { it.uppercase() }
        HistoryKind.AI -> entry.provider.ifBlank { ctx.getString(R.string.set_ai) }
        HistoryKind.CODE -> ctx.getString(R.string.set_code) + if (entry.provider.isNotBlank()) " · " + entry.provider.replace('_', ' ') else ""
    }

    private fun timeLabel(time: Long): String {
        val locale = Locale.getDefault()
        val format = timeFormat?.takeIf { locale == timeLocale }
            ?: DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).also {
                timeFormat = it
                timeLocale = locale
            }
        return format.format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()))
    }
}
