package org.quesel.capture

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.capture.TileAction
import org.quesel.ui.SettingsActivity

/**
 * What a Quick Settings tile (and an entry in the bubble's long-press menu) can do: one
 * [TileAction] per entry of the shared `activate_names` / `activate_values` arrays. An action
 * this build does not know parses to null in [Prefs.tileAction], so it opens Settings instead
 * of calling missing code.
 */
object TileActions {
    /** Shown when a tile is tapped without the accessibility service. */
    val A11Y_OFF: String get() = App.instance.getString(R.string.ov_tile_a11y_off)
    val BUBBLE_A11Y_OFF: String get() = App.instance.getString(R.string.ov_tile_bubble_a11y_off)
    val UNAVAILABLE: String get() = App.instance.getString(R.string.ov_tile_unavailable)
    /** The only messages the settings screen shows: it is exported, so other apps could send any text. */
    val MESSAGES: Set<String> get() = setOf(A11Y_OFF, BUBBLE_A11Y_OFF, UNAVAILABLE)

    /** The label the settings use for [action]. */
    fun label(context: Context, action: TileAction): String = label(context, action.id)

    /** The label for a stored id; an id this build does not know is shown as it is. */
    fun label(context: Context, action: String): String {
        val names = context.resources.getStringArray(R.array.activate_names)
        val values = context.resources.getStringArray(R.array.activate_values)
        val i = values.indexOf(action)
        return if (i in names.indices) names[i] else action
    }
}

/**
 * Base for the three fixed-slot tiles ("Quesel 1/2/3"). The slot's action is a setting; a tap
 * launches [TileActivity] through startActivityAndCollapse, which collapses the notification
 * shade and waits for it to slide away before the accessibility service takes the screenshot.
 */
abstract class QueselTile : TileService() {
    protected abstract val slot: Int

    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        tile.label = getString(R.string.ov_tile_label, slot)
        tile.subtitle = TileActions.label(this, Prefs.tileActionId(slot))
        tile.state = Tile.STATE_INACTIVE
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        // The shade and its tiles can be opened over the keyguard; unlock before capturing.
        if (isLocked) {
            unlockAndRun { runAction() }
        } else {
            runAction()
        }
    }

    private fun runAction() {
        val action = Prefs.tileAction(slot)
        if (action == null) {
            openSettings(TileActions.UNAVAILABLE)
            return
        }
        if (!accessibilityOn(this)) {
            openSettings(TileActions.A11Y_OFF)
            return
        }
        startActivityAndCollapseCompat(Intent(this, TileActivity::class.java)
            .putExtra(TileActivity.EXTRA_MODE, action.mode.pref)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION), slot)
    }

    private fun openSettings(message: String) {
        startActivityAndCollapseCompat(Intent(this, SettingsActivity::class.java)
            .putExtra("open", "activation")
            .putExtra("activation_message", message)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION), slot + SETTINGS_REQUEST)
    }

    /**
     * The Intent overload is the old API; it throws for apps targeting 34 and up. The
     * PendingIntent overload only exists on API 34 and up, so use each one where it works.
     * The request code identifies the tile: extras are not part of a PendingIntent, so one
     * shared code would let a second tile replace the first tile's mode.
     */
    @Suppress("DEPRECATION")
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated") // the Intent form only below 34
    private fun startActivityAndCollapseCompat(intent: Intent, requestCode: Int) {
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, requestCode, intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            startActivityAndCollapse(intent)
        }
    }

    private companion object {
        /** Keeps the settings launch apart from the three tile modes. */
        const val SETTINGS_REQUEST = 100
    }
}

class Tile1 : QueselTile() { override val slot = 1 }
class Tile2 : QueselTile() { override val slot = 2 }
class Tile3 : QueselTile() { override val slot = 3 }
