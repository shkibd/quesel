package org.quesel.capture

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.transition.Transition
import androidx.transition.TransitionListenerAdapter
import androidx.transition.TransitionManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.divider.MaterialDivider
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.google.android.material.transition.MaterialContainerTransform
import org.quesel.Prefs
import org.quesel.R
import org.quesel.runSafely
import org.quesel.ui.Motion
import org.quesel.ui.dp
import org.quesel.ui.dpF
import org.quesel.ui.themeColor

/**
 * The control of a long screenshot, in the style of the overlay's menus and the live translation
 * bar: an accessibility overlay window near the bottom of the screen, over the app being captured.
 *
 * It starts either as a small menu ([showChooser]: scroll down, up or both ways, or cancel), while
 * the app underneath can still be scrolled to the starting point, or directly as the running pill
 * ([showRunning]: progress, frame count, Stop, cancel). Choosing a direction turns the menu into
 * the pill with Material's container transform, as the More menu does. The window keeps the menu's
 * size until the transform ends, then wraps the pill, so the pill never jumps.
 */
class LongControl(
    svc: Context,
    private val onChoose: (LongCapture.Direction) -> Unit,
    private val onStop: () -> Unit,
    private val onCancel: () -> Unit,
    /** The window could not be restored to a touchable pill: the capture could not be stopped. */
    private val onBroken: () -> Unit,
) {
    companion object {
        /** Screen pixels above the bottom edge that the pill's window can cover; swipes start above. */
        fun reservedBottom(context: Context): Int {
            val wm = context.getSystemService(WindowManager::class.java)
            val inset = if (wm != null) OverlayWindow.bottomInset(wm) else 0
            return context.dp(128) + inset
        }
    }

    private val wm = svc.getSystemService(WindowManager::class.java)
    /** The app's Material theme; services get no activity theme of their own. */
    private val context: Context = org.quesel.ui.serviceTheme(svc)
    private val surface = context.themeColor(com.google.android.material.R.attr.colorSurfaceContainerHigh)
    private var root: FrameLayout? = null
    private var menu: View? = null
    private var pill: View? = null
    private var status: TextView? = null

    /** The direction menu; [onChoose] or [onCancel] follows a tap. False when the window could not be added. */
    fun showChooser(): Boolean {
        if (root != null) return true
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, context.dp(12), 0, context.dp(8))
            addView(TextView(context).apply {
                text = context.getString(R.string.ov_long_screenshot)
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
                setTextColor(color(com.google.android.material.R.attr.colorOnSurface))
                setPadding(context.dp(16), 0, context.dp(16), 0)
            })
            // On a short (landscape) screen the hint goes, to leave more of the app to scroll.
            if (context.resources.configuration.screenHeightDp >= 480) addView(TextView(context).apply {
                text = context.getString(R.string.ov_long_screenshot_hint)
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
                setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant))
                setPadding(context.dp(16), context.dp(2), context.dp(16), context.dp(8))
            }) else setPadding(0, context.dp(12), 0, context.dp(4))
            addView(row(R.drawable.ic_arrow_down, context.getString(R.string.ov_scroll_down), null) { choose(LongCapture.Direction.DOWN) }, LinearLayout.LayoutParams(-1, context.dp(48)))
            addView(row(R.drawable.ic_arrow_up, context.getString(R.string.ov_scroll_up), null) { choose(LongCapture.Direction.UP) }, LinearLayout.LayoutParams(-1, context.dp(48)))
            addView(row(R.drawable.ic_swap_vert, context.getString(R.string.ov_both_ways), context.getString(R.string.ov_both_ways_detail)) { choose(LongCapture.Direction.BOTH) },
                LinearLayout.LayoutParams(-1, context.dp(56)))
            addView(MaterialDivider(context), LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, context.dp(8), 0, context.dp(8)) })
            addView(row(R.drawable.ic_close, context.getString(R.string.ov_cancel), null) { onCancel() }, LinearLayout.LayoutParams(-1, context.dp(48)))
        }
        val card = card(16f).apply { addView(list, FrameLayout.LayoutParams(context.dp(264), -2)) }
        menu = card
        return addWindow(card)
    }

    /** The running pill: straight away, or grown out of the menu after a choice. False when no window could be added. */
    fun showRunning(label: String): Boolean {
        if (pill != null) return true
        val card = card(28f).apply { addView(pillRow(label), FrameLayout.LayoutParams(-2, context.dp(56))) }
        val from = menu
        val frame = root
        if (from == null || frame == null) {
            pill = card
            return addWindow(card)
        }
        menu = null
        pill = card
        if (!Prefs.animations || !from.isLaidOut) {
            frame.removeView(from); frame.addView(card, cardParams()); wrap(frame)
            return true
        }
        // The window keeps the menu's height while the menu turns into the pill, and the full width:
        // the pill can be wider than the menu and must not be squeezed on the way.
        // Untouchable meanwhile, so the wide window never takes the app's touches or the first swipe.
        (frame.layoutParams as? WindowManager.LayoutParams)?.let { lp ->
            lp.width = WindowManager.LayoutParams.MATCH_PARENT; lp.height = frame.height
            lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            runSafely { wm.updateViewLayout(frame, lp) } // the mode may have been stopped meanwhile
        }
        // In case the transform never reports its end (cancelled, window hidden): the menu goes anyway.
        frame.postDelayed({ if (root === frame && from.parent != null) { frame.removeView(from); wrap(frame) } }, 900)
        card.visibility = View.INVISIBLE
        frame.addView(card, cardParams())
        card.post {
            if (root !== frame) return@post
            val t = MaterialContainerTransform().apply {
                startView = from; endView = card; addTarget(card)
                // An overlay window has no android:id/content, the transform's default drawing view.
                drawingViewId = frame.id
                scrimColor = Color.TRANSPARENT
                setAllContainerColors(surface)
                duration = Motion.long2(context).toLong()
                addListener(object : TransitionListenerAdapter() {
                    override fun onTransitionEnd(transition: Transition) {
                        if (root !== frame || from.parent == null) return
                        frame.removeView(from)
                        wrap(frame)
                    }
                })
            }
            TransitionManager.beginDelayedTransition(frame, t)
            from.visibility = View.INVISIBLE; card.visibility = View.VISIBLE
        }
        return true
    }

    fun setStatus(text: String) {
        status?.text = text
        status?.contentDescription = context.getString(R.string.ov_long_status_desc, text)
    }

    /** For a screenshot that must not contain the control. */
    fun hide() { root?.visibility = View.INVISIBLE }

    fun showAgain() { root?.visibility = View.VISIBLE }

    fun destroy() {
        val v = root
        root = null; menu = null; pill = null; status = null
        v?.let { runSafely { wm.removeViewImmediate(it) } } // already detached by the system: harmless
    }

    private fun choose(direction: LongCapture.Direction) {
        if (menu == null) return // a second tap while the menu is turning into the pill
        onChoose(direction)
    }

    private fun addWindow(card: View): Boolean {
        // The card's shadow needs room inside the window.
        val frame = FrameLayout(context).apply {
            // A resource id: the container transform looks its name up.
            id = R.id.long_control_root
            setPadding(context.dp(8), context.dp(8), context.dp(8), context.dp(8)); clipToPadding = false; clipChildren = false
            addView(card, cardParams())
        }
        if (Prefs.animations) {
            card.alpha = 0f; card.scaleX = 0.92f; card.scaleY = 0.92f
            card.post {
                // Grows from its bottom edge, towards the middle of the screen.

                card.pivotX = card.width / 2f; card.pivotY = card.height.toFloat()
                card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(Motion.medium2(context).toLong())
                    .setInterpolator(Motion.standard(context)).start()
            }
        }
        if (logged("long screenshot control") { wm.addView(frame, windowParams()) }.isFailure) return false
        root = frame
        return true
    }

    /** Back to a window that wraps the pill, once the menu is gone. */
    private fun wrap(frame: FrameLayout) {
        val lp = frame.layoutParams as? WindowManager.LayoutParams ?: return
        lp.width = WindowManager.LayoutParams.WRAP_CONTENT; lp.height = WindowManager.LayoutParams.WRAP_CONTENT
        lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        if (logged("long screenshot controls") { wm.updateViewLayout(frame, lp) }.isFailure) onBroken()
    }

    private fun pillRow(label: String): LinearLayout {
        val progress = CircularProgressIndicator(context).apply {
            isIndeterminate = true
            indicatorSize = context.dp(20)
            trackThickness = context.dp(3)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val text = TextView(context).apply {
            this.text = label
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge)
            setTextColor(color(com.google.android.material.R.attr.colorOnSurface))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            // Room for the progress, Stop and cancel on a narrow screen.
            maxWidth = (context.resources.displayMetrics.widthPixels - context.dp(260)).coerceAtLeast(context.dp(48))
        }
        status = text
        val stop = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonTonalStyle).apply {
            this.text = context.getString(R.string.ov_stop)
            maxLines = 1
            setIconResource(R.drawable.ic_stop)
            contentDescription = context.getString(R.string.ov_stop_open_long)
            minWidth = 0; minimumWidth = 0
            setOnClickListener { onStop() }
        }
        val cancel = MaterialButton(context, null, com.google.android.material.R.attr.materialIconButtonStyle).apply {
            setIconResource(R.drawable.ic_close)
            contentDescription = context.getString(R.string.ov_cancel_long)
            tooltipText = context.getString(R.string.ov_cancel)
            setOnClickListener { onCancel() }
        }
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(16), 0, 0, 0)
            addView(progress, LinearLayout.LayoutParams(-2, -2))
            addView(text, LinearLayout.LayoutParams(-2, -2).apply { marginStart = context.dp(12); marginEnd = context.dp(12) })
            addView(stop, LinearLayout.LayoutParams(-2, -2))
            addView(cancel, LinearLayout.LayoutParams(-2, -2))
        }
    }

    /** A menu row like the overlay's More menu: icon, label and an optional second line. */
    private fun row(icon: Int, label: String, detail: String?, run: () -> Unit): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(16), 0, context.dp(16), 0)
        isClickable = true; isFocusable = true
        background = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground)).run {
            getDrawable(0).also { recycle() }
        }
        addView(ImageView(context).apply {
            setImageResource(icon)
            imageTintList = android.content.res.ColorStateList.valueOf(color(com.google.android.material.R.attr.colorOnSurfaceVariant))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(context.dp(24), context.dp(24)))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                text = label
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge)
                setTextColor(color(com.google.android.material.R.attr.colorOnSurface))
            })
            if (detail != null) addView(TextView(context).apply {
                text = detail
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
                setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant))
            })
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = context.dp(12) })
        setOnClickListener { run() }
    }

    private fun card(radiusDp: Float) = MaterialCardView(context).apply {
        radius = context.dpF(radiusDp)
        cardElevation = context.dpF(6f)
        setCardBackgroundColor(surface)
        strokeWidth = 0
    }


    private fun cardParams() = FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)

    private fun color(attr: Int) = context.themeColor(attr)

    private fun windowParams() = OverlayWindow.params(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
    ).apply {
        y = OverlayWindow.bottomInset(wm) + context.dp(48)
    }
}
