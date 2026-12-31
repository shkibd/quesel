package org.quesel.ui

import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.quesel.App
import org.quesel.R
import org.quesel.capture.A11yState
import org.quesel.ml.NeedsModelException
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A language's own model or the one for many, and what the quick setup says of the service. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ModelChoiceTest {
    private val context = ContextThemeWrapper(App.instance, com.google.android.material.R.style.Theme_Material3_DayNight)

    @Test fun aTapPicksTheOtherModel() {
        val choice = checkNotNull(ModelChoice.of(NeedsModelException(listOf("own"), "missing", "de", listOf("mt-mul-en"))))
        val root = LayoutInflater.from(context).inflate(R.layout.view_model_choice, null)
        val picked = ArrayList<List<String>>()
        choice.bind(root) { picked += it }
        assertTrue(root.findViewById<TextView>(R.id.choice_own).text.startsWith("German only"))
        root.findViewById<TextView>(R.id.choice_many).performClick()
        root.findViewById<TextView>(R.id.choice_own).performClick()
        assertEquals(listOf(listOf("mt-mul-en"), listOf("own")), picked)
    }

    @Test fun oneWayIsNoChoice() {
        assertNull(ModelChoice.of(null))
        assertNull(ModelChoice.of(NeedsModelException(listOf("own"), "missing", "ko")))
        assertNull(ModelChoice.of(NeedsModelException(listOf("mt-mul-en"), "missing")))
    }

    @Test fun theServiceStatusFollowsWhatWorks() {
        assertTrue(ServiceStatus(A11yState.RUNNING, assistant = false).ready)
        assertTrue(ServiceStatus(A11yState.OFF, assistant = true).ready)
        assertEquals(App.instance.getString(R.string.set_setup_service_off), ServiceStatus(A11yState.OFF, assistant = false).text(context))
        val stopped = ServiceStatus(A11yState.STOPPED, assistant = false)
        assertEquals(false, stopped.ready)
        assertEquals(App.instance.getString(R.string.set_a11y_stopped_hint), stopped.text(context))
    }
}
