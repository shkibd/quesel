package org.quesel.ui

import android.content.Context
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
import com.google.android.material.motion.MotionUtils
import com.google.android.material.transition.MaterialContainerTransform
import org.quesel.Prefs
import org.quesel.R
import org.quesel.capture.EdgeModes
import org.quesel.capture.EdgeService
import org.quesel.core.settings.PullAction
import org.quesel.ui.lens.hideControls

/**
 * The "More" menu of the overlay's top row: actions on the whole screen that do not belong to a
 * selection, plus Settings. The round button grows into the menu card with Material's container
 * transform and shrinks back into it on close (outside tap, back, or an item).
 */
internal class MoreMenu(private val activity: LensActivity, private val anchor: View, private val items: List<Item>) {
    class Item(val icon: Int, val label: String, val divider: Boolean = false, val run: () -> Unit)

    private val root = activity.findViewById<ViewGroup>(R.id.root)
    private val context: Context = activity
    private val color = MaterialColors.getColor(anchor, com.google.android.material.R.attr.colorSurfaceContainerHigh)
    private var scrim: View? = null
    private var card: MaterialCardView? = null
    private var closing = false
    private val back = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() { close() }
    }

    fun open() {
        // A second tap in the frame before the scrim is laid out must not build a second menu,
        // and new input is ignored while the old menu is still shrinking away.
        if (card != null || closing) return
        val menu = activity.layoutInflater.inflate(R.layout.menu_more, root, false) as MaterialCardView
        val list = menu.findViewById<LinearLayout>(R.id.more_menu_items)
        for (item in items) {
            if (item.divider) {
                list.addView(MaterialDivider(activity), LinearLayout.LayoutParams(-1, -2)
                    .apply { setMargins(0, context.dp(8), 0, context.dp(8)) })
            }
            list.addView(row(item, list), LinearLayout.LayoutParams(-1, -2))
        }
        val width = context.dp(232)
        val loc = IntArray(2).also { anchor.getLocationInWindow(it) }
        val rootLoc = IntArray(2).also { root.getLocationInWindow(it) }
        val x = loc[0] - rootLoc[0]
        // Grow towards the side with room, keeping the button's corner as the menu's corner.
        val left = if (x + width <= root.width - context.dp(12)) x
            else (x + anchor.width - width).coerceAtLeast(context.dp(12))
        menu.layoutParams = CoordinatorLayout.LayoutParams(width, -2).apply {
            gravity = Gravity.TOP or Gravity.START
            leftMargin = left
            topMargin = loc[1] - rootLoc[1]
        }
        menu.visibility = View.INVISIBLE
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
        card = null; closing = true
        back.remove()
        scrim?.let { root.removeView(it) }; scrim = null
        swap(from = menu, to = anchor) {
            root.removeView(menu); closing = false
            if (anchor.getTag(R.id.more_menu) === this) anchor.setTag(R.id.more_menu, null)
            then?.invoke()
        }
    }

    private fun swap(from: View, to: View, done: (() -> Unit)?) {
        if (Prefs.animations && from.isLaidOut) {
            val t = MaterialContainerTransform().apply {
                startView = from; endView = to; addTarget(to)
                scrimColor = Color.TRANSPARENT
                setAllContainerColors(color)
                duration = MotionUtils.resolveThemeDuration(activity, com.google.android.material.R.attr.motionDurationMedium2, 300).toLong()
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

    private fun row(item: Item, parent: ViewGroup): View = activity.layoutInflater.inflate(R.layout.item_more_menu, parent, false).apply {
        findViewById<ImageView>(R.id.more_icon).setImageResource(item.icon)
        findViewById<TextView>(R.id.more_label).text = item.label
        setOnClickListener { close(item.run) }
    }
}

/** Opens the More menu from [anchor], wired to this overlay's whole-screen actions. */
internal fun LensActivity.showMoreMenu(anchor: View) {
    val items = buildList {
        if (EdgeService.instance != null) {
            add(MoreMenu.Item(R.drawable.ic_long_screenshot, getString(R.string.set_long_screenshot)) {
                // The live instance at the tap: a rebind while the menu was open replaces it.
                val svc = EdgeService.instance
                if (svc == null) snack(getString(R.string.set_a11y_off))
                else if (EdgeModes.startLongShot(svc)) dismiss() else snack(getString(R.string.set_long_running))
            })
            add(MoreMenu.Item(R.drawable.ic_live_translate, getString(R.string.set_live_translate)) { startLiveTranslate() })
        }
        add(MoreMenu.Item(R.drawable.ic_save, getString(R.string.set_save)) { saveImage(null) })
        add(MoreMenu.Item(R.drawable.ic_share, getString(R.string.set_share)) { shareImage(null) })
        add(MoreMenu.Item(R.drawable.ic_history, getString(R.string.set_history)) { startActivity(Intent(this@showMoreMenu, HistoryActivity::class.java)) })
        // With the bottom arrow hiding the controls, the menu's own item would be a second way
        // to do the same thing; the classic panel (no arrow) keeps it.
        if (!Prefs.floatingBar || Prefs.pullAction == PullAction.OPEN_PANEL) {
            add(MoreMenu.Item(R.drawable.ic_hide_controls, getString(R.string.ov_hide_controls)) { hideControls() })
        }
        add(MoreMenu.Item(R.drawable.ic_settings, getString(R.string.set_settings), divider = true) { openSettings() })
    }
    if (anchor.getTag(R.id.more_menu) != null) return
    val menu = MoreMenu(this, anchor, items)
    anchor.setTag(R.id.more_menu, menu)
    menu.open()
}
