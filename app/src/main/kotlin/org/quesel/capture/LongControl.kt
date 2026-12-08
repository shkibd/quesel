package org.quesel.capture

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.transition.Transition
import androidx.transition.TransitionListenerAdapter
import androidx.transition.TransitionManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.divider.MaterialDivider
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.google.android.material.transition.MaterialContainerTransform
import org.quesel.Prefs
import org.quesel.R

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
        fun reservedBottom(context: Context): Int = (128 * context.resources.displayMetrics.density).toInt()
    }

    private val wm = svc.getSystemService(WindowManager::class.java)
    /** The app's Material theme; services get no activity theme of their own. */
    private val context: Context = org.quesel.ui.Theming.themed(svc)
    private val d = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()
    private val surface = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurfaceContainerHigh, 0xFF2B2930.toInt())
    private var root: FrameLayout? = null
    private var menu: View? = null
    private var pill: View? = null
    private var status: TextView? = null

    /** The direction menu; [onChoose] or [onCancel] follows a tap. False when the window could not be added. */
    fun showChooser(): Boolean {
        if (root != null) return true
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, dp(8))
            addView(TextView(context).apply {
                text = "Long screenshot"
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
                setTextColor(color(com.google.android.material.R.attr.colorOnSurface))
                setPadding(dp(16), 0, dp(16), 0)
            })
            // On a short (landscape) screen the hint goes, to leave more of the app to scroll.
            if (context.resources.configuration.screenHeightDp >= 480) addView(TextView(context).apply {
                text = "Scroll to where it should start, then choose"
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
                setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant))
                setPadding(dp(16), dp(2), dp(16), dp(8))
            }) else setPadding(0, dp(12), 0, dp(4))
            addView(row(R.drawable.ic_arrow_down, "Scroll down", null) { choose(LongCapture.Direction.DOWN) }, LinearLayout.LayoutParams(-1, dp(48)))
            addView(row(R.drawable.ic_arrow_up, "Scroll up", null) { choose(LongCapture.Direction.UP) }, LinearLayout.LayoutParams(-1, dp(48)))
            addView(row(R.drawable.ic_swap_vert, "Both ways", "The whole page, from the top") { choose(LongCapture.Direction.BOTH) },
                LinearLayout.LayoutParams(-1, dp(56)))
            addView(MaterialDivider(context), LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(8), 0, dp(8)) })
            addView(row(R.drawable.ic_close, "Cancel", null) { onCancel() }, LinearLayout.LayoutParams(-1, dp(48)))
        }
        val card = card(16f).apply { addView(list, FrameLayout.LayoutParams(dp(264), -2)) }
        menu = card
        return addWindow(card)
    }

    /** The running pill: straight away, or grown out of the menu after a choice. False when no window could be added. */
    fun showRunning(label: String): Boolean {
        if (pill != null) return true
        val card = card(28f).apply { addView(pillRow(label), FrameLayout.LayoutParams(-2, dp(56))) }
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
            runCatching { wm.updateViewLayout(frame, lp) }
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
                duration = 320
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
        status?.contentDescription = "Long screenshot, $text"
    }

    /** For a screenshot that must not contain the control. */
    fun hide() { root?.visibility = View.INVISIBLE }

    fun showAgain() { root?.visibility = View.VISIBLE }

    fun destroy() {
        val v = root
        root = null; menu = null; pill = null; status = null
        v?.let { runCatching { wm.removeViewImmediate(it) } }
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
            setPadding(dp(8), dp(8), dp(8), dp(8)); clipToPadding = false; clipChildren = false
            addView(card, cardParams())
        }
        if (Prefs.animations) {
            card.alpha = 0f; card.scaleX = 0.92f; card.scaleY = 0.92f
            card.post {
                // Grows from its bottom edge, towards the middle of the screen.

                card.pivotX = card.width / 2f; card.pivotY = card.height.toFloat()
                card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(220)
                    .setInterpolator(PathInterpolator(0.05f, 0.7f, 0.1f, 1f)).start()
            }
        }
        if (runCatching { wm.addView(frame, windowParams()) }.isFailure) return false
        root = frame
        return true
    }

    /** Back to a window that wraps the pill, once the menu is gone. */
    private fun wrap(frame: FrameLayout) {
        val lp = frame.layoutParams as? WindowManager.LayoutParams ?: return
        lp.width = WindowManager.LayoutParams.WRAP_CONTENT; lp.height = WindowManager.LayoutParams.WRAP_CONTENT
        lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        if (runCatching { wm.updateViewLayout(frame, lp) }.isFailure) onBroken()
    }

    private fun pillRow(label: String): LinearLayout {
        val progress = CircularProgressIndicator(context).apply {
            isIndeterminate = true
            indicatorSize = dp(20)
            trackThickness = dp(3)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val text = TextView(context).apply {
            this.text = label
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge)
            setTextColor(color(com.google.android.material.R.attr.colorOnSurface))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            // Room for the progress, Stop and cancel on a narrow screen.
            maxWidth = (context.resources.displayMetrics.widthPixels - dp(260)).coerceAtLeast(dp(48))
        }
        status = text
        val stop = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonTonalStyle).apply {
            this.text = "Stop"
            maxLines = 1
            setIconResource(R.drawable.ic_stop)
            contentDescription = "Stop and open the long screenshot"
            minWidth = 0; minimumWidth = 0
            setOnClickListener { onStop() }
        }
        val cancel = MaterialButton(context, null, com.google.android.material.R.attr.materialIconButtonStyle).apply {
            setIconResource(R.drawable.ic_close)
            contentDescription = "Cancel the long screenshot"
            tooltipText = "Cancel"
            setOnClickListener { onCancel() }
        }
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, 0, 0)
            addView(progress, LinearLayout.LayoutParams(-2, -2))
            addView(text, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(12); marginEnd = dp(12) })
            addView(stop, LinearLayout.LayoutParams(-2, -2))
            addView(cancel, LinearLayout.LayoutParams(-2, -2))
        }
    }

    /** A menu row like the overlay's More menu: icon, label and an optional second line. */
    private fun row(icon: Int, label: String, detail: String?, run: () -> Unit): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), 0, dp(16), 0)
        isClickable = true; isFocusable = true
        background = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground)).run {
            getDrawable(0).also { recycle() }
        }
        addView(ImageView(context).apply {
            setImageResource(icon)
            imageTintList = android.content.res.ColorStateList.valueOf(color(com.google.android.material.R.attr.colorOnSurfaceVariant))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(24), dp(24)))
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
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
        setOnClickListener { run() }
    }

    private fun card(radiusDp: Float) = MaterialCardView(context).apply {
        radius = radiusDp * d
        cardElevation = 6 * d
        setCardBackgroundColor(surface)
        strokeWidth = 0
    }

    private fun cardParams() = FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)

    private fun color(attr: Int) = MaterialColors.getColor(context, attr, Color.GRAY)

    private fun windowParams() = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        y = dp(48)
        setFitInsetsTypes(0)
    }
}
