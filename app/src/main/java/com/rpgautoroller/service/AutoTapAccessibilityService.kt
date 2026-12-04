package com.rpgautoroller.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Lightweight AccessibilityService dedicated to simulating taps on the RANDOMIZE button.
 */
class AutoTapAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // No event inspection needed; gesture dispatch only.
    }

    override fun onInterrupt() {
        // Nothing to clean up.
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    /**
     * Dispatches a single tap gesture at (x, y) and suspends until completed (with 500ms safety timeout).
     */
    suspend fun tap(x: Float, y: Float, durationMs: Long = 25L): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        val result = CompletableDeferred<Boolean>()
        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    result.complete(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    result.complete(false)
                }
            },
            null
        )
        if (!dispatched) return false
        return withTimeoutOrNull(500L) { result.await() } ?: false
    }

    companion object {
        @Volatile
        var instance: AutoTapAccessibilityService? = null
            private set

        val isRunning: Boolean
            get() = instance != null
    }
}
