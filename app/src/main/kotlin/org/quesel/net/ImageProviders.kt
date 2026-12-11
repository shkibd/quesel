package org.quesel.net

import android.util.Base64
import org.json.JSONObject
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.Feature
import org.quesel.core.net.ImageProvider
import org.quesel.core.net.ProviderUrls
import org.quesel.core.settings.SettingsSchema
import org.quesel.runSafely
import java.io.IOException

/** One reverse-image upload: the provider's request and the result-page URL it answers. */
private interface ImageUpload {
    fun upload(jpeg: ByteArray, cookies: (String) -> String?, setCookies: (String, List<String>?) -> Unit): String
}

/** Reverse-image providers, one object each, keyed by the typed provider the settings name. */
object ImageProviders {
    private val providers = mapOf(
        ImageProvider.GOOGLE to GoogleLens, ImageProvider.BING to Bing, ImageProvider.YANDEX to Yandex,
        ImageProvider.TINEYE to TinEye, ImageProvider.CUSTOM to Custom,
    )

    fun upload(engine: ImageProvider, jpeg: ByteArray, cookies: (String) -> String?, setCookies: (String, List<String>?) -> Unit): String =
        (providers[engine] ?: throw IOException(App.instance.getString(R.string.net_unknown_engine, engine.id))).upload(jpeg, cookies, setCookies)
}

private object Bing : ImageUpload {
    override fun upload(jpeg: ByteArray, cookies: (String) -> String?, setCookies: (String, List<String>?) -> Unit): String {
        val mp = Multipart().field("imgurl", "").field("cbir", "sbi")
            .field("imageBin", Base64.encodeToString(jpeg, Base64.NO_WRAP))
        val r = Net.request(Feature.IMAGE, "https://www.bing.com/images/search?view=detailv2&iss=sbiupload&FORM=SBIHMP",
            "POST", body = mp.build(), contentType = mp.contentType, maxBytes = 256 shl 10)
        // The result page must be Bing's own: the redirect opens in the WebView or the browser.
        return r.location?.takeIf { r.code in 300..399 && "insightsToken" in it && ProviderUrls.isBingResult(it) }
            ?: throw IOException(App.instance.getString(R.string.net_bing_rejected))
    }
}

private object Yandex : ImageUpload {
    override fun upload(jpeg: ByteArray, cookies: (String) -> String?, setCookies: (String, List<String>?) -> Unit): String {
        val mp = Multipart().file("upfile", "image.jpg", "image/jpeg", jpeg)
        val req = Engines.enc("""{"blocks":[{"block":"b-page_type_search-by-image__link"}]}""")
        val r = Net.request(Feature.IMAGE, "https://yandex.com/images/search?rpt=imageview&format=json&request=$req",
            "POST", body = mp.build(), contentType = mp.contentType, maxBytes = 256 shl 10)
        val id = runSafely {
            JSONObject(r.text).getJSONArray("blocks").getJSONObject(0).getJSONObject("params").getString("cbirId")
        }.getOrNull() ?: throw IOException(App.instance.getString(R.string.net_yandex_rejected, r.code))
        return "https://yandex.com/images/search?rpt=imageview&cbir_id=${Engines.enc(id)}"
    }
}

private object TinEye : ImageUpload {
    override fun upload(jpeg: ByteArray, cookies: (String) -> String?, setCookies: (String, List<String>?) -> Unit): String {
        val mp = Multipart().file("image", "image.jpg", "image/jpeg", jpeg)
        val r = Net.request(Feature.IMAGE, "https://tineye.com/api/v1/result_json/?sort=score&order=desc",
            "POST", body = mp.build(), contentType = mp.contentType, maxBytes = 1 shl 20)
        // TinEye answers 4xx with a JSON body when nothing matched; the hash still opens a result page.
        val hash = runSafely { JSONObject(r.text).getString("query_hash") }.getOrNull()
        val safe = hash?.let(ProviderUrls::tinEyeHash)
            ?: throw IOException(App.instance.getString(R.string.net_tineye_rejected, r.code))
        return "https://tineye.com/search/$safe"
    }
}

private object GoogleLens : ImageUpload {
    override fun upload(jpeg: ByteArray, cookies: (String) -> String?, setCookies: (String, List<String>?) -> Unit): String {
        val mp = Multipart().file("encoded_image", "image.jpg", "image/jpeg", jpeg)
        val url = "https://lens.google.com/v3/upload?hl=${java.util.Locale.getDefault().language}&re=df&ep=gsbubb&st=${System.currentTimeMillis()}"
        val r = Net.request(Feature.IMAGE, url, "POST", headers = listOfNotNull(cookies("https://lens.google.com")?.let { "Cookie" to it }).toMap(),
            body = mp.build(), contentType = mp.contentType, maxBytes = 256 shl 10)
        setCookies("https://lens.google.com", r.headers.entries.firstOrNull { it.key.equals("Set-Cookie", true) }?.value)
        val loc = r.location ?: throw IOException(App.instance.getString(R.string.net_lens_rejected, r.code))
        // Without a stored consent choice (EU) Google answers with its consent page. The user
        // answers it in the WebView once; the caller then uploads again with that choice.
        val uri = android.net.Uri.parse(loc)
        if (ProviderUrls.isGoogleConsent(uri.host.orEmpty())) {
            if (uri.scheme.equals("https", true)) throw ConsentNeeded(loc)
            throw IOException(App.instance.getString(R.string.net_lens_rejected, r.code))
        }
        // Google's own result page only (HTTPS, a Google domain), not any URL the network allows.
        if (!ProviderUrls.isGoogleResult(loc)) throw IOException(App.instance.getString(R.string.net_lens_rejected, r.code))
        return loc
    }
}

private object Custom : ImageUpload {
    override fun upload(jpeg: ByteArray, cookies: (String) -> String?, setCookies: (String, List<String>?) -> Unit): String {
        val url = Prefs.imageCustomUrl.takeIf { it.isNotBlank() } ?: throw IOException(App.instance.getString(R.string.net_no_custom_endpoint))
        // An old value outside the safe token set falls back to the default field name.
        val field = SettingsSchema.formFieldName(Prefs.imageCustomField)
        val mp = Multipart().file(field, "image.jpg", "image/jpeg", jpeg)
        val r = Net.request(Feature.IMAGE, url, "POST", body = mp.build(), contentType = mp.contentType, maxBytes = 256 shl 10)
        val loc = r.location ?: throw IOException(App.instance.getString(R.string.net_custom_no_redirect, r.code))
        if (!Net.isAllowedPageUrl(loc)) throw IOException(App.instance.getString(R.string.net_custom_bad_redirect))
        return loc
    }
}
