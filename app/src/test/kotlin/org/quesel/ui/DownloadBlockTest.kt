package org.quesel.ui

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.quesel.App
import org.quesel.Prefs
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

/** The reason a list was not downloaded names the setting that decides it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DownloadBlockTest {
    private val manager get() = App.instance.getSystemService(ConnectivityManager::class.java)

    @Before
    fun setUp() {
        listOf("offline", "net_models").forEach { Prefs.put(it, null) }
        network(metered = true)
    }

    private fun network(metered: Boolean) {
        val caps = ShadowNetworkCapabilities.newInstance()
        if (!metered) shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, caps)
    }

    @Test
    fun mobileDataIsNotUsedUntilAllowed() {
        assertEquals(DownloadBlock.METERED, DownloadBlock.now())
        assertEquals("net_models", DownloadBlock.METERED.setting)
        Prefs.put("net_models", "any")
        assertNull(DownloadBlock.now())
    }

    @Test
    fun wiFiIsAllowed() {
        network(metered = false)
        assertNull(DownloadBlock.now())
    }

    @Test
    fun aSettingThatForbidsAllComesBeforeTheNetwork() {
        Prefs.put("net_models", "off")
        assertEquals(DownloadBlock.TURNED_OFF, DownloadBlock.now())
        Prefs.put("offline", true)
        assertEquals("offline", DownloadBlock.now()?.setting)
    }

    @Test
    fun withoutANetworkItIsNotTheSettings() {
        shadowOf(manager).setDefaultNetworkActive(false)
        shadowOf(manager).setActiveNetworkInfo(null)
        assertEquals(DownloadBlock.NO_NETWORK, DownloadBlock.now())
    }
}
