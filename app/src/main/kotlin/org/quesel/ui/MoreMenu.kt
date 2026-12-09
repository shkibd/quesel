package org.quesel.ui

import android.content.Intent
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.transition.Transition
import androidx.transition.TransitionListenerAdapter
import androidx.transition.TransitionManager
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.divider.MaterialDivider
import com.google.android.material.transition.MaterialContainerTransform
import org.quesel.Prefs
import org.quesel.R
import org.quesel.capture.EdgeModes
import org.quesel.capture.EdgeService

/**
 * The "More" menu of the overlay's top row: actions on the whole screen that do not belong to a
 * selection, plus Settings. The round button grows into the menu card with Material's container
 * transform and shrinks back into it on close (outside tap, back, or an item).
 */
internal class MoreMenu(private val activity: LensActivity, private val anchor: View, private val items: List<Item>) {
    class Item(val icon: Int, val label: String, val divider: Boolean = false, val run: () -> Unit)

    private val root = activity.findViewById<ViewGroup>(R.id.root)
    private val color = MaterialColors.getColor(anchor, com.google.android.material.R.attr.colorSurfaceContainerHigh)
    private var scrim: View? = null
    private var card: MaterialCardView? = null
    private val back = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() { close() }
    }

    fun open() {
        val d = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val list = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        for (item in items) {
            if (item.divider) list.addView(MaterialDivider(activity), LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(8), 0, dp(8)) })
            list.addView(row(item, ::dp), LinearLayout.LayoutParams(-1, dp(48)))
        }
        val width = dp(232)
        val loc = IntArray(2).also { anchor.getLocationInWindow(it) }
        val rootLoc = IntArray(2).also { root.getLocationInWindow(it) }
        val x = loc[0] - rootLoc[0]
        // Grow towards the side with room, keeping the button's corner as the menu's corner.
        val left = if (x + width <= root.width - dp(12)) x else (x + anchor.width - width).coerceAtLeast(dp(12))
        val menu = MaterialCardView(activity).apply {
            radius = 16 * d
            cardElevation = 6 * d
            strokeWidth = 0
            setCardBackgroundColor(color)
            addView(list)
            visibility = View.INVISIBLE
            layoutParams = CoordinatorLayout.LayoutParams(width, -2).apply {
                gravity = Gravity.TOP or Gravity.START
                leftMargin = left
                topMargin = loc[1] - rootLoc[1]
            }
        }
        val catcher = View(activity).apply {
            layoutParams = CoordinatorLayout.LayoutParams(-1, -1)
            setOnClickListener { close() }
        }
        root.addView(catcher); root.addView(menu)
        scrim = catcher; card = menu
        activity.onBackPressedDispatcher.addCallback(activity, back)
        menu.post { swap(from = anchor, to = menu, done = null) }
    }

    /** Shrinks the menu back into the button; [then] runs once the menu is gone from the screen. */
    fun close(then: (() -> Unit)? = null) {
        val menu = card ?: return
        card = null
        back.remove()
        scrim?.let { root.removeView(it) }; scrim = null
        swap(from = menu, to = anchor) { root.removeView(menu) }
        then?.let { anchor.post(it) }
    }

    private fun swap(from: View, to: View, done: (() -> Unit)?) {
        if (Prefs.animations && from.isLaidOut) {
            val t = MaterialContainerTransform().apply {
                startView = from; endView = to; addTarget(to)
                scrimColor = Color.TRANSPARENT
                setAllContainerColors(color)
                duration = if (to === anchor) 220 else 320
                if (done != null) addListener(object : TransitionListenerAdapter() {
                    override fun onTransitionEnd(transition: Transition) { done() }
                })
            }
            TransitionManager.beginDelayedTransition(root, t)
            from.visibility = View.INVISIBLE; to.visibility = View.VISIBLE
        } else {
            from.visibility = View.INVISIBLE; to.visibility = View.VISIBLE
            done?.invoke()
        }
    }

    private fun row(item: Item, dp: (Int) -> Int): View = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), 0, dp(16), 0)
        isClickable = true; isFocusable = true
        background = activity.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground)).run {
            getDrawable(0).also { recycle() }
        }
        addView(ImageView(activity).apply {
            setImageResource(item.icon)
            imageTintList = android.content.res.ColorStateList.valueOf(
                MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(24), dp(24)))
        addView(TextView(activity).apply {
            text = item.label
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge)
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface))
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
        setOnClickListener { close(item.run) }
    }
}

/** Opens the More menu from [anchor], wired to this overlay's whole-screen actions. */
internal fun LensActivity.showMoreMenu(anchor: View) {
    val items = buildList {
        if (EdgeService.instance != null) {
            add(MoreMenu.Item(R.drawable.ic_long_screenshot, "Long screenshot") {
                // The live instance at the tap: a rebind while the menu was open replaces it.
                val svc = EdgeService.instance
                if (svc == null) toast("The accessibility service is off")
                else if (EdgeModes.startLongShot(svc)) dismiss() else toast("A long screenshot is already running")
            })
            add(MoreMenu.Item(R.drawable.ic_live_translate, "Live translate") { startLiveTranslate() })
        }
        add(MoreMenu.Item(R.drawable.ic_save, "Save") { saveImage(null) })
        add(MoreMenu.Item(R.drawable.ic_share, "Share") { shareImage(null) })
        add(MoreMenu.Item(R.drawable.ic_history, "History") { startActivity(Intent(this@showMoreMenu, HistoryActivity::class.java)) })
        add(MoreMenu.Item(R.drawable.ic_settings, "Settings", divider = true) { openSettings() })
    }
    MoreMenu(this, anchor, items).open()
}
