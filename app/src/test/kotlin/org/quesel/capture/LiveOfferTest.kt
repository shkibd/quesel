package org.quesel.capture

import android.graphics.RectF
import android.net.ConnectivityManager
import android.os.Looper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.geom.Box
import org.quesel.core.live.LiveScreen
import org.quesel.core.live.Luma
import org.quesel.ml.Models
import org.quesel.ml.NeedsModelException
import org.quesel.ui.LensView
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.time.Duration
import java.util.concurrent.CountDownLatch

/** The tap that downloads a missing language: the page is translated again when the model is there, not when it starts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveOfferTest {
    private val packs = Models.packs.filter { it.bergamot }.take(2).map { it.id }
    private val said = ArrayList<String>()
    private var ready = 0
    private val control = LiveControl(App.instance, {}, {}, {})
    private val offer = LiveOffer(App.instance, { control }, { said += it }) { ready++ }
    /** Keeps the downloads in the queue: nothing goes to the network. */
    private val hold = CountDownLatch(1)

    @Before fun setUp() {
        Prefs.put("net_models", "any")
        val manager = App.instance.getSystemService(ConnectivityManager::class.java)
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, ShadowNetworkCapabilities.newInstance())
        repeat(16) { App.io.execute { hold.await() } }
        offer.found(NeedsModelException(packs, "missing", "de"))
        shadowOf(Looper.getMainLooper()).idle()
        offer.download()
    }

    @After fun tearDown() {
        packs.forEach(Models::cancel)
        offer.close()
        hold.countDown()
    }

    @Test fun theStartIsNotTheEnd() {
        assertEquals(packs.toList(), packs.filter(Models::running))
        assertEquals(0, ready)
        offer.onChange(packs[0], 10, 100, null)
        assertEquals(0, ready)
    }

    private fun text(lacks: String?) = LiveScreen.Block(Box(0f, 0f, 9f, 9f), 9f,
        LiveText(LensView.Overlay(RectF(), "", 0, 0, 9f), "", null, Luma(1, 1, ByteArray(1)), lacks))

    private fun after(seconds: Int) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds.toLong()))

    @Test fun theOfferLeavesAfterItsLanguage() {
        packs.forEach(Models::cancel)
        offer.close()
        offer.found(NeedsModelException(packs, "missing", "de"))
        after(0)
        offer.seen(listOf(text(null), text("de")))
        after(60)
        assertEquals("de", offer.language)
        offer.seen(listOf(text(null)))
        after(Prefs.offerSeconds - 2)
        offer.seen(listOf(text("de"))) // back in time
        after(60)
        assertEquals("de", offer.language)
        offer.seen(emptyList())
        after(Prefs.offerSeconds - 2)
        offer.seen(emptyList()) // still gone: the time goes on
        after(3)
        assertEquals(null, offer.language)
    }

    @Test fun aFailureIsSaidOnce() {
        Models.cancel(packs[0])
        Models.cancel(packs[1])
        assertEquals(listOf(App.instance.getString(R.string.ml_download_cancelled)), said)
        assertEquals(0, ready)
    }
}
