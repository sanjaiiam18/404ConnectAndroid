package com.os404.connect.continuity

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent
import com.os404.connect.core.common.sync.Phase5ContinuityBridge
import com.os404.connect.core.common.sync.RemoteInputCommandEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Authorized remote-input AccessibilityService.
 * Strictly requires user accessibility activation AND an active, unexpired consented session
 * recorded in [Phase5ContinuityBridge.remoteInputState].
 */
class RemoteInputAccessibilityService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var collectJob: Job? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        Phase5ContinuityBridge.setAccessibilityEnabled(true)
        collectJob?.cancel()
        collectJob = scope.launch {
            Phase5ContinuityBridge.remoteInputCommands.collect { ev ->
                handleAuthorizedEvent(ev)
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        Phase5ContinuityBridge.setAccessibilityEnabled(false)
        collectJob?.cancel()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        Phase5ContinuityBridge.setAccessibilityEnabled(false)
        scope.cancel()
        super.onDestroy()
    }

    private fun handleAuthorizedEvent(ev: RemoteInputCommandEvent) {
        val state = Phase5ContinuityBridge.remoteInputState.value
        val now = System.currentTimeMillis() / 1000L
        if (!state.active || state.sessionId != ev.sessionId || state.expiresAtUnix < now) {
            return
        }

        val dm = resources.displayMetrics
        val x = (ev.xNorm.coerceIn(0f, 1f) * dm.widthPixels).coerceIn(1f, (dm.widthPixels - 1).toFloat())
        val y = (ev.yNorm.coerceIn(0f, 1f) * dm.heightPixels).coerceIn(1f, (dm.heightPixels - 1).toFloat())

        when (ev.kind) {
            "tap" -> {
                val path = Path().apply { moveTo(x, y) }
                val stroke = GestureDescription.StrokeDescription(path, 0L, 45L)
                dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
            }
            "swipe", "scroll" -> {
                val endX = (x + ev.dx * dm.widthPixels).coerceIn(1f, (dm.widthPixels - 1).toFloat())
                val endY = (y + ev.dy * dm.heightPixels).coerceIn(1f, (dm.heightPixels - 1).toFloat())
                val path = Path().apply {
                    moveTo(x, y)
                    lineTo(endX, endY)
                }
                val stroke = GestureDescription.StrokeDescription(path, 0L, 180L)
                dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
            }
            "key" -> {
                when (ev.keyCode?.lowercase()) {
                    "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
                    "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
                    "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
                    "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
                }
            }
        }
    }
}
