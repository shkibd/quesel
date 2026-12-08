package org.quesel.capture

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Delete intent of the optional Android bubble: a user dismissal turns the bubble setting off. */
class BubbleDismissReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = SystemBubble.dismissed(context)
}
