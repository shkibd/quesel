package org.quesel.ui

import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import com.google.android.material.bottomsheet.BottomSheetDialog
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.quesel.App
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Live Translate's language list crashed: its dialog's window manager was not the service's, which holds the window token. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ServiceThemeTest {
    @Test
    fun aDialogOverAnAppUsesTheServicesWindowManager() {
        val own = App.instance.createConfigurationContext(android.content.res.Configuration()).getSystemService(WindowManager::class.java)
        val service = object : ContextWrapper(App.instance) {
            override fun getSystemService(name: String): Any? = if (name == Context.WINDOW_SERVICE) own else super.getSystemService(name)
        }
        assertSame(own, BottomSheetDialog(serviceTheme(service)).context.getSystemService(Context.WINDOW_SERVICE))
    }
}
