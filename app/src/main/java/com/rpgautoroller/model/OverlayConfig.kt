package com.rpgautoroller.model

import android.graphics.Point
import android.graphics.Rect

/**
 * Holds calibrated screen coordinates for the RANDOMIZE button tap target,
 * the 6 stat OCR boxes (STR..SPD), and the 7th top "Points:" OCR box.
 */
data class OverlayConfig(
    val randomizeTarget: Point,
    val statBoxes: MutableMap<StatType, Rect>,
    val pointsBox: Rect
) {
    companion object {
        fun defaultForScreen(screenWidth: Int, screenHeight: Int): OverlayConfig {
            val w = screenWidth.coerceAtLeast(1280)
            val h = screenHeight.coerceAtLeast(720)

            val tapTarget = Point(
                (w * 0.14f).toInt(),
                (h * 0.18f).toInt()
            )

            val boxLeft = (w * 0.28f).toInt()
            val boxWidth = (w * 0.065f).toInt().coerceAtLeast(72)
            val boxHeight = (h * 0.075f).toInt().coerceAtLeast(44)
            val startTop = (h * 0.25f).toInt()
            val rowStep = (h * 0.095f).toInt()

            val boxes = LinkedHashMap<StatType, Rect>()
            StatType.ordered.forEachIndexed { index, stat ->
                val top = startTop + index * rowStep
                boxes[stat] = Rect(boxLeft, top, boxLeft + boxWidth, top + boxHeight)
            }

            // Default 7th box for "Points:" near top center-left
            val ptsLeft = (w * 0.49f).toInt()
            val ptsTop = (h * 0.16f).toInt()
            val ptsBox = Rect(ptsLeft, ptsTop, ptsLeft + boxWidth, ptsTop + boxHeight)

            return OverlayConfig(tapTarget, boxes, ptsBox)
        }
    }
}
