package org.quesel.ui

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.AdapterListUpdateCallback
import androidx.recyclerview.widget.AsyncDifferConfig
import androidx.recyclerview.widget.AsyncListDiffer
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
 * The history list. Rows come from [R.layout.item_history] and [R.layout.item_history_day];
 * [AsyncListDiffer] computes the diff off the UI thread, and the JPEG check and decode run on
 * [App.io], only for a holder that still shows the row that asked for them.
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
        /** The entry this holder shows now; [App.io] reads it before touching the disk. */
        @Volatile var rowId: Long = 0
    }

    private class DayHolder(view: View) : RecyclerView.ViewHolder(view) {
        val text: TextView = view.findViewById(R.id.day)
    }

    private val differ = AsyncListDiffer(
        AdapterListUpdateCallback(this),
        AsyncDifferConfig.Builder(object : DiffUtil.ItemCallback<HistoryRow>() {
            override fun areItemsTheSame(a: HistoryRow, b: HistoryRow): Boolean = when {
                a is HistoryRow.Day && b is HistoryRow.Day -> a.label == b.label
                a is HistoryRow.Item && b is HistoryRow.Item -> a.entry.id == b.entry.id
                else -> false
            }
            override fun areContentsTheSame(a: HistoryRow, b: HistoryRow) = a == b
        }).setBackgroundThreadExecutor { App.bg.execute(it) }.build(),
    )

    /** The row icon's tint, resolved once: one adapter shows one theme. */
    private var iconTint: ColorStateList? = null

    /** One time formatter, rebuilt only when the user changes the locale; binds run on the UI thread. */
    private var timeLocale: Locale? = null
    private var timeFormat: DateTimeFormatter? = null

    /** Decoded thumbnails: ~100 KB each at most, so scrolls do not decode the files again. */
    private val thumbs = object : android.util.LruCache<Long, Bitmap>(4 shl 20) {
        override fun sizeOf(key: Long, value: Bitmap) = value.byteCount
    }
    /** One in-flight thumbnail read and the holders still waiting for it (touched on the UI thread). */
    private class ThumbRead {
        val holders = ArrayList<ItemHolder>()
        @Volatile var cancelled = false
    }
    /** Thumbnail reads by entry id: a second bind waits for the running read instead of repeating it. */
    private val inflight = HashMap<Long, ThumbRead>()

    fun submit(newRows: List<HistoryRow>) = differ.submitList(newRows)

    fun rowAt(position: Int): HistoryRow? = differ.currentList.getOrNull(position)

    fun evictThumbnails() = thumbs.evictAll()

    /**
     * Which history the decoded thumbnails belong to: [forget] bumps it, so a decrypt still
     * running for a cleared or hidden list neither fills the cache nor reaches a row.
     */
    @Volatile private var generation = 0

    /**
     * Drops every row, decoded thumbnail and pending thumbnail read at once (a clear, or the screen
     * going away): nothing decrypted stays in memory, nothing old can be tapped meanwhile.
     */
    fun forget() {
        generation++
        inflight.values.forEach { it.cancelled = true }
        inflight.clear()
        thumbs.evictAll()
        // null, unlike an empty list, removes the rows synchronously instead of after a diff.
        differ.submitList(null)
    }

    override fun getItemCount() = differ.currentList.size

    override fun getItemViewType(position: Int) = if (differ.currentList[position] is HistoryRow.Day) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == 1) DayHolder(inflater.inflate(R.layout.item_history_day, parent, false))
        else ItemHolder(inflater.inflate(R.layout.item_history, parent, false))
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = differ.currentList[position]) {
            is HistoryRow.Day -> (holder as DayHolder).text.text = row.label
            is HistoryRow.Item -> bind(holder as ItemHolder, row.entry)
        }
    }

    private fun bind(holder: ItemHolder, entry: HistoryEntry) {
        val tint = iconTint ?: ColorStateList.valueOf(holder.itemView.themeColor(androidx.appcompat.R.attr.colorPrimary)).also { iconTint = it }
        holder.icon.setImageResource(iconFor(entry.kind))
        holder.icon.imageTintList = tint
        holder.title.text = entry.text.ifBlank { titleFor(holder.itemView.context, entry.kind) }
        holder.meta.text = buildString {
            append(providerLabel(holder.itemView.context, entry))
            if (entry.from.isNotEmpty() && entry.to.isNotEmpty()) append(" · ").append(entry.from).append(" → ").append(entry.to)
            append(" · ").append(timeLabel(entry.time))
            if (entry.shortened) append(" · ").append(holder.itemView.context.getString(R.string.set_history_shortened))
        }
        holder.thumb.setImageDrawable(null)
        // Tag before the I/O starts: a scroll that rebinds this holder makes the task a no-op.
        holder.rowId = entry.id
        holder.thumb.visibility = if (entry.thumbnail.isNotEmpty()) View.VISIBLE else View.GONE
        holder.itemView.setOnClickListener { onOpen(entry) }
        holder.itemView.setOnLongClickListener { onDelete(entry); true }
        if (entry.thumbnail.isEmpty()) return
        val cached = thumbs.get(entry.id)
        if (cached != null) { holder.thumb.setImageBitmap(cached); return }
        // A DiffUtil change can bind the same entry to another holder while its read runs: that
        // holder waits for the running read instead of starting another Keystore decrypt.
        inflight[entry.id]?.let { read ->
            if (holder !in read.holders) read.holders += holder
            return
        }
        val read = ThumbRead()
        read.holders += holder
        inflight[entry.id] = read
        val gen = generation
        App.io.execute {
            if (read.cancelled) return@execute // every holder that wanted the read was recycled
            // The JPEG is 320 px; the 52 dp view shows ~160 px at 3x. Reading and decrypting it
            // waits on the disk and the Keystore, so it runs on the I/O pool, never while scrolling.
            val jpeg = HistoryStore.thumbnailBytes(entry)
            val bitmap = jpeg?.let { BitmapFactory.decodeByteArray(it, 0, it.size, BitmapFactory.Options().apply { inSampleSize = 2 }) }
            App.ui {
                if (gen != generation || inflight[entry.id] !== read) return@ui // forgotten, or a later bind started a fresh read
                inflight.remove(entry.id)
                if (!isAlive()) return@ui
                if (bitmap != null) thumbs.put(entry.id, bitmap)
                for (waiting in read.holders) {
                    if (waiting.rowId != entry.id) continue
                    // The name looked like a thumbnail but the file is gone or invalid: no empty box.
                    if (bitmap == null) waiting.thumb.visibility = View.GONE else waiting.thumb.setImageBitmap(bitmap)
                }
            }
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder !is ItemHolder) return
        // Remove only this holder: another holder may still be waiting for the same read.
        val read = inflight[holder.rowId]
        if (read != null) {
            read.holders.remove(holder)
            if (read.holders.isEmpty()) {
                read.cancelled = true
                inflight.remove(holder.rowId)
            }
        }
        holder.rowId = 0
    }

    private fun iconFor(kind: HistoryKind) = when (kind) {
        HistoryKind.TEXT -> R.drawable.ic_search
        HistoryKind.IMAGE, HistoryKind.IMAGE_TEXT -> R.drawable.ic_image_search
        HistoryKind.AI -> R.drawable.ic_ai
        HistoryKind.TRANSLATE, HistoryKind.TRANSLATE_SCREEN -> R.drawable.ic_translate
        HistoryKind.CODE -> R.drawable.ic_qr
        HistoryKind.SOUND -> R.drawable.ic_music
    }

    private fun titleFor(ctx: android.content.Context, kind: HistoryKind) = when (kind) {
        HistoryKind.TEXT -> ctx.getString(R.string.set_search)
        HistoryKind.IMAGE -> ctx.getString(R.string.set_image_search)
        HistoryKind.IMAGE_TEXT -> ctx.getString(R.string.set_image_search_words)
        HistoryKind.AI -> ctx.getString(R.string.set_ai_question)
        HistoryKind.TRANSLATE -> ctx.getString(R.string.set_translation)
        HistoryKind.TRANSLATE_SCREEN -> ctx.getString(R.string.set_screen_translation)
        HistoryKind.CODE -> ctx.getString(R.string.set_code)
        HistoryKind.SOUND -> ctx.getString(R.string.set_song)
    }

    private fun providerLabel(ctx: android.content.Context, entry: HistoryEntry): String = when (entry.kind) {
        HistoryKind.TEXT -> TextEngine.of(entry.provider)?.label ?: entry.provider.replaceFirstChar { it.uppercase() }
        HistoryKind.IMAGE, HistoryKind.IMAGE_TEXT -> Engines.IMAGE_NAMES[entry.provider] ?: entry.provider
        HistoryKind.TRANSLATE, HistoryKind.TRANSLATE_SCREEN -> Engines.TRANSLATOR_NAMES[entry.provider]
            ?: if (entry.provider == "gt") ctx.getString(R.string.set_google_translate) else entry.provider.replaceFirstChar { it.uppercase() }
        HistoryKind.SOUND -> ctx.getString(R.string.ov_shazam)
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
