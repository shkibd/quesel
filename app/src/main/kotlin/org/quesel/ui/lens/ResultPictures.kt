package org.quesel.ui.lens

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.AttributeSet
import android.util.Base64
import android.util.LruCache
import android.widget.ImageView
import com.google.android.material.imageview.ShapeableImageView
import org.quesel.App
import org.quesel.R
import org.quesel.core.net.Feature
import org.quesel.net.Net
import org.quesel.runSafely

/**
 * Thumbnails of a result list. Some arrive inside the page; the others are fetched from the search
 * site's own picture servers when their row comes into view, without cookies and under the network
 * rules of the [feature] that searches. Kept in memory only. Main thread, except for the reads themselves.
 */
internal class ResultPictures(context: Context, private val feature: () -> Feature) {
    private val cache = object : LruCache<String, Bitmap>(CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    /** The views waiting for each running read, so a rebound row does not fetch it again. */
    private val waiting = HashMap<String, ArrayList<ImageView>>()
    private val maxWidth = context.resources.displayMetrics.widthPixels
    /** Counts the lists shown so far: a read still queued for an earlier one is not made any more. */
    @Volatile private var list = 0

    /** Puts the picture at [url] into [view], unless the row shows something else by then; "" clears it. */
    fun show(view: ImageView, url: String) {
        view.setTag(R.id.found_image, url)
        view.setImageBitmap(cache.get(url))
        if (url.isEmpty() || cache.get(url) != null) return
        waiting[url]?.let { it += view; return }
        waiting[url] = arrayListOf(view)
        val inPage = url.startsWith("data:")
        val feature = feature(); val now = list
        (if (inPage) App.work else App.io).execute {
            // Without the picture the row still has its title: an unreadable one stays empty.
            val picture = if (list != now) null else runSafely { decode(if (inPage) Base64.decode(url.substringAfter(','), Base64.DEFAULT) else fetch(url, feature)) }.getOrNull()
            App.ui {
                if (list != now) return@ui
                val views = waiting.remove(url) ?: return@ui
                if (picture == null) return@ui
                cache.put(url, picture)
                for (v in views) if (v.getTag(R.id.found_image) == url) v.setImageBitmap(picture)
            }
        }
    }

    fun clear() { list++; waiting.clear(); cache.evictAll() }

    private fun fetch(url: String, feature: Feature): ByteArray = Net.request(feature, url, maxBytes = MAX_BYTES).let { if (it.code == 200) it.body else ByteArray(0) }

    private fun decode(bytes: ByteArray): Bitmap? {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
        val options = BitmapFactory.Options().apply { inSampleSize = (size.outWidth / maxWidth).coerceAtLeast(1) }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    private companion object {
        const val CACHE_BYTES = 24 shl 20
        const val MAX_BYTES = 1 shl 20
    }
}

/** A picture as high as its [ratio] (height by width) asks for, known before the picture itself is there. */
@SuppressLint("ViewConstructor") // always inflated
internal class RatioImageView(themed: Context, attrs: AttributeSet?) : ShapeableImageView(themed, attrs) {
    /** Very tall and very wide pictures are cropped, or one would fill the screen. */
    var ratio = 1f
        set(value) { field = value.coerceIn(0.5f, 1.8f); requestLayout() }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec((width * ratio).toInt(), MeasureSpec.EXACTLY))
    }
}
