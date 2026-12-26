package org.quesel.ui.lens

import android.net.TrafficStats
import android.os.Process
import android.text.format.Formatter
import android.view.View
import android.view.ViewGroup
import android.widget.PopupWindow
import android.widget.TextView
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import org.quesel.App
import org.quesel.R
import org.quesel.core.net.DataTally
import org.quesel.core.net.DataTally.Traffic
import org.quesel.net.Net
import org.quesel.ui.LensActivity
import org.quesel.ui.themeColor

/**
 * The small icon at the top of the panel that stands for the data this overlay used. It takes the
 * theme's accent once something went over the network, and a tap shows how much, and where the last
 * answer came from. The numbers are Android's own count for the app, so result pages are in them;
 * [DataTally] leaves out what moves without anything being asked for. Main thread.
 */
internal class DataUse(private val activity: LensActivity) {
    /** Counts from the moment the overlay opened; null where Android does not count. */
    @Volatile private var tally: DataTally? = null
    private var answer: String? = null
    private var popup: PopupWindow? = null

    init { App.io.execute { tally = read()?.let { DataTally(it).also { t -> t.look(it, requests(), page = false) } } } }

    /** The panel's views exist from now on. */
    fun attach(button: MaterialButton) {
        button.setOnClickListener { show(button) }
        sync()
    }

    /** An answer is there; [how]: who gave it, how fast, and what was sent for it. */
    fun answered(how: String) { answer = how; sync() }

    /** Brings the icon up to date: after an answer, and when a page has loaded. */
    fun sync() = measure { used ->
        val button = button() ?: return@measure
        val none = used == null || used.sent + used.received == 0L
        button.iconTint = android.content.res.ColorStateList.valueOf(button.themeColor(
            if (none) com.google.android.material.R.attr.colorOnSurfaceVariant else androidx.appcompat.R.attr.colorPrimary))
        button.contentDescription = if (used == null) activity.getString(R.string.ov_data_title)
            else activity.getString(R.string.ov_data_used, size(used.sent), size(used.received))
    }

    private fun show(anchor: View) = measure { used ->
        if (!anchor.isAttachedToWindow || popup?.isShowing == true) return@measure
        val view = activity.layoutInflater.inflate(R.layout.data_use, activity.findViewById(R.id.root), false)
        val nothing = used != null && used.sent + used.received == 0L
        view.findViewById<View>(R.id.data_none).isVisible = nothing
        view.findViewById<TextView>(R.id.data_sent).apply {
            isVisible = used != null && !nothing
            text = activity.getString(R.string.ov_data_sent, size(used?.sent ?: 0))
        }
        view.findViewById<TextView>(R.id.data_received).apply {
            isVisible = used != null && !nothing
            text = activity.getString(R.string.ov_data_received, size(used?.received ?: 0))
        }
        view.findViewById<TextView>(R.id.data_answer).apply {
            isVisible = answer != null
            text = activity.getString(R.string.ov_data_answer, answer.orEmpty())
        }
        popup = PopupWindow(view, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
            showAsDropDown(anchor, 0, 0, android.view.Gravity.END)
        }
    }

    fun release() { popup?.dismiss(); popup = null }

    private fun button(): MaterialButton? = if (activity.sheetReady) activity.findViewById(R.id.data_use) else null

    private fun size(bytes: Long) = Formatter.formatShortFileSize(activity, bytes)

    /** What was used since the start, read off the main thread: the counters are a call to the system. */
    private fun measure(then: (Traffic?) -> Unit) {
        val page = activity.panel.webKind != null
        App.io.execute {
            val now = read()
            val used = if (now == null) null else tally?.look(now, requests(), page)
            App.ui { if (!activity.isDestroyed) then(used) }
        }
    }

    /** What the app's own requests moved. */
    private fun requests() = Traffic(Net.sent.get(), Net.received.get())

    private fun read(): Traffic? {
        val sent = TrafficStats.getUidTxBytes(Process.myUid())
        val received = TrafficStats.getUidRxBytes(Process.myUid())
        return if (sent < 0 || received < 0) null else Traffic(sent, received)
    }
}
