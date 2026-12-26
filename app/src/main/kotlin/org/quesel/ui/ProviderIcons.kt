package org.quesel.ui

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.net.Uri
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toDrawable
import org.quesel.App
import org.quesel.OwnSearches
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.AiChatOrder
import org.quesel.core.net.OwnSearchKind
import org.quesel.core.ui.IconDrawing
import org.quesel.core.ui.ProviderIcon
import org.quesel.ui.lens.ResultKind
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * What stands beside a provider's name in the panel: the logo of the service, the first letter
 * where there is none, or what the user picked instead, a picture from the phone included.
 * All of it is in the app; no site is asked for its icon. Choices are read and written on the
 * main thread.
 */
object ProviderIcons {
    private const val KEY = "provider_icons"
    /** The longer side of a kept picture; an icon is 24 dp. */
    private const val SIDE = 128
    private val dir get() = File(App.instance.filesDir, "provider-icons")
    /** The user's pictures as they are drawn, by file name. */
    private val pictures = ConcurrentHashMap<String, Bitmap>()

    private fun key(kind: ResultKind, id: String) = "${kind.id}/$id"

    private fun choices() = ProviderIcon.parse(Prefs.sp.getString(KEY, null).orEmpty())

    /** What the user picked for this provider; null: nothing. */
    fun chosen(kind: ResultKind, id: String): ProviderIcon? = choices()[key(kind, id)]

    /** What a provider has as long as the user picks nothing. */
    fun usual(kind: ResultKind, id: String, name: String): ProviderIcon = when (id) {
        "google" -> when (kind) {
            ResultKind.IMAGE -> IconDrawing.GOOGLE_LENS
            ResultKind.TRANSLATE -> IconDrawing.GOOGLE_CLOUD
            else -> IconDrawing.GOOGLE
        }
        "gt" -> IconDrawing.GOOGLE_TRANSLATE
        "custom" -> if (kind == ResultKind.IMAGE) IconDrawing.IMAGE_SEARCH else IconDrawing.SEARCH
        "local" -> IconDrawing.DEVICE
        "ai" -> IconDrawing.AI
        AiChatOrder.DUCKAI -> IconDrawing.DUCKDUCKGO
        SoundPage.ID -> IconDrawing.MUSIC
        // Endpoints have the names the user gave them; the other ids are the names of the logos.
        else -> when {
            AiChatOrder.endpoint(id) != null -> IconDrawing.named(name)
            // A server or site the user added: the logo of SearXNG, or the first letter.
            OwnSearches.get(kind == ResultKind.IMAGE, id)?.kind == OwnSearchKind.SEARXNG -> IconDrawing.SEARXNG
            else -> IconDrawing.of(id)
        }
    }?.let(ProviderIcon::Drawing) ?: ProviderIcon.Letter

    /**
     * Gives [to] the provider's icon, and whether it is a picture, which keeps its own colours.
     * A picture that was not read yet comes later in a second call, on the main thread too.
     */
    fun show(ctx: Context, kind: ResultKind, id: String, name: String, to: (icon: Drawable, picture: Boolean) -> Unit) {
        val icon = chosen(kind, id) ?: usual(kind, id, name)
        val ready = (icon as? ProviderIcon.Picture)?.let { pictures[it.file] }
        if (ready != null) { to(ready.toDrawable(ctx.resources), true); return }
        drawn(ctx, if (icon is ProviderIcon.Picture) usual(kind, id, name) else icon, name)?.let { to(it, false) }
        if (icon !is ProviderIcon.Picture) return
        val size = ctx.dp(24)
        App.io.execute {
            // Null when the file is not there: the choice came with the settings of another phone.
            val picture = BitmapFactory.decodeFile(File(dir, icon.file).path)?.let { fitted(it, size) } ?: return@execute
            pictures[icon.file] = picture
            App.ui { to(picture.toDrawable(App.instance.resources), true) }
        }
    }

    /** The letter or drawing [icon] stands for, in one colour for the view to tint; null for a picture. */
    fun drawn(ctx: Context, icon: ProviderIcon, name: String): Drawable? = when (icon) {
        ProviderIcon.Letter -> letter(ctx, name)
        is ProviderIcon.Drawing -> AppCompatResources.getDrawable(ctx, res(icon.drawing))
        is ProviderIcon.Picture -> null
    }

    /** Sets the icon of a provider; null brings its usual one back. */
    fun choose(kind: ResultKind, id: String, icon: ProviderIcon?) {
        val key = key(kind, id)
        val before = choices()
        val after = if (icon == null) before - key else before + (key to icon)
        Prefs.put(KEY, ProviderIcon.store(after).ifEmpty { null })
        val old = before[key] as? ProviderIcon.Picture ?: return
        if (old == icon) return
        pictures.remove(old.file)
        App.io.execute { File(dir, old.file).delete() }
    }

    /** Keeps a small copy of a picture, without anything else its file may tell. Not on the main thread. */
    fun keep(resolver: ContentResolver, uri: Uri): ProviderIcon.Picture {
        val picture = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val scale = SIDE / maxOf(info.size.width, info.size.height).toFloat()
            if (scale < 1) decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
        }
        val file = File(dir, UUID.randomUUID().toString().replace("-", ""))
        dir.mkdirs()
        val written = file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
        if (!written) { file.delete(); throw IOException("The picture could not be written") }
        return ProviderIcon.Picture(file.name)
    }

    /** Deletes every kept picture; the choices themselves went with the settings. Not on the main thread. */
    fun forgetPictures() {
        pictures.clear()
        if (dir.exists() && !dir.deleteRecursively()) throw IOException("Pictures are left in $dir")
    }

    /** [picture] in the middle of a [size] pixel square, its corners a little rounded. */
    private fun fitted(picture: Bitmap, size: Int): Bitmap {
        val scale = size / maxOf(picture.width, picture.height).toFloat()
        val w = picture.width * scale
        val h = picture.height * scale
        val at = RectF((size - w) / 2, (size - h) / 2, (size + w) / 2, (size + h) / 2)
        val out = createBitmap(size, size)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawRoundRect(at, size / 6f, size / 6f, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(picture, null, at, paint)
        return out
    }

    /** The first letter of [name], cut out of a disc so that it goes with the logos and takes any tint. */
    private fun letter(ctx: Context, name: String): Drawable {
        val size = ctx.dp(24)
        val out = createBitmap(size, size)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
        // Drawn like the logos it stands beside, so its size goes by the disc and not by the text size.
        paint.run { textSize = size * 0.62f; isFakeBoldText = true; textAlign = Paint.Align.CENTER; xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
        val first = name.trim().run { if (isEmpty()) "?" else substring(0, offsetByCodePoints(0, 1)) }.uppercase()
        canvas.drawText(first, size / 2f, (size - paint.descent() - paint.ascent()) / 2f, paint)
        return out.toDrawable(ctx.resources)
    }

    /** What a drawing is called where only the drawing is seen. */
    fun label(ctx: Context, drawing: IconDrawing): String = drawing.label ?: ctx.getString(when (drawing) {
        IconDrawing.IMAGE_SEARCH -> R.string.set_icon_image_search
        IconDrawing.WEB -> R.string.set_icon_web
        IconDrawing.TRANSLATE -> R.string.set_icon_translate
        IconDrawing.CHAT -> R.string.set_icon_chat
        IconDrawing.AI -> R.string.set_icon_ai
        IconDrawing.ROBOT -> R.string.set_icon_robot
        IconDrawing.MUSIC -> R.string.set_icon_music
        IconDrawing.DEVICE -> R.string.set_icon_device
        IconDrawing.CLOUD -> R.string.set_icon_cloud
        IconDrawing.STAR -> R.string.set_icon_star
        IconDrawing.HEART -> R.string.set_icon_heart
        IconDrawing.LIGHTBULB -> R.string.set_icon_lightbulb
        IconDrawing.BOLT -> R.string.set_icon_bolt
        IconDrawing.ROCKET -> R.string.set_icon_rocket
        IconDrawing.SCHOOL -> R.string.set_icon_school
        IconDrawing.SHOPPING -> R.string.set_icon_shopping
        IconDrawing.PETS -> R.string.set_icon_pets
        else -> R.string.set_icon_search
    })

    private fun res(drawing: IconDrawing): Int = when (drawing) {
        IconDrawing.GOOGLE -> R.drawable.ic_brand_google
        IconDrawing.GOOGLE_LENS -> R.drawable.ic_brand_google_lens
        IconDrawing.GOOGLE_TRANSLATE -> R.drawable.ic_brand_google_translate
        IconDrawing.GOOGLE_CLOUD -> R.drawable.ic_brand_google_cloud
        IconDrawing.GEMINI -> R.drawable.ic_brand_gemini
        IconDrawing.BING -> R.drawable.ic_brand_bing
        IconDrawing.MICROSOFT -> R.drawable.ic_brand_microsoft
        IconDrawing.DUCKDUCKGO -> R.drawable.ic_brand_duckduckgo
        IconDrawing.BRAVE -> R.drawable.ic_brand_brave
        IconDrawing.STARTPAGE -> R.drawable.ic_brand_startpage
        IconDrawing.ECOSIA -> R.drawable.ic_brand_ecosia
        IconDrawing.QWANT -> R.drawable.ic_brand_qwant
        IconDrawing.SEARXNG -> R.drawable.ic_brand_searxng
        IconDrawing.DEEPL -> R.drawable.ic_brand_deepl
        IconDrawing.LIBRETRANSLATE -> R.drawable.ic_brand_libretranslate
        IconDrawing.SHAZAM -> R.drawable.ic_brand_shazam
        IconDrawing.OPENAI -> R.drawable.ic_brand_openai
        IconDrawing.CLAUDE -> R.drawable.ic_brand_claude
        IconDrawing.MISTRAL -> R.drawable.ic_brand_mistral
        IconDrawing.OLLAMA -> R.drawable.ic_brand_ollama
        IconDrawing.DEEPSEEK -> R.drawable.ic_brand_deepseek
        IconDrawing.QWEN -> R.drawable.ic_brand_qwen
        IconDrawing.PERPLEXITY -> R.drawable.ic_brand_perplexity
        IconDrawing.OPENROUTER -> R.drawable.ic_brand_openrouter
        IconDrawing.HUGGINGFACE -> R.drawable.ic_brand_huggingface
        IconDrawing.SEARCH -> R.drawable.ic_search
        IconDrawing.IMAGE_SEARCH -> R.drawable.ic_image_search
        IconDrawing.WEB -> R.drawable.ic_web
        IconDrawing.TRANSLATE -> R.drawable.ic_translate
        IconDrawing.CHAT -> R.drawable.ic_chat
        IconDrawing.AI -> R.drawable.ic_ai
        IconDrawing.ROBOT -> R.drawable.ic_robot
        IconDrawing.MUSIC -> R.drawable.ic_music
        IconDrawing.DEVICE -> R.drawable.ic_device
        IconDrawing.CLOUD -> R.drawable.ic_cloud
        IconDrawing.STAR -> R.drawable.ic_star
        IconDrawing.HEART -> R.drawable.ic_heart
        IconDrawing.LIGHTBULB -> R.drawable.ic_lightbulb
        IconDrawing.BOLT -> R.drawable.ic_bolt
        IconDrawing.ROCKET -> R.drawable.ic_rocket
        IconDrawing.SCHOOL -> R.drawable.ic_school
        IconDrawing.SHOPPING -> R.drawable.ic_shopping
        IconDrawing.PETS -> R.drawable.ic_pets
    }
}
