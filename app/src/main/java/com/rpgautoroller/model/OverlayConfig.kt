package com.rpgautoroller.model

import android.graphics.Point
import android.graphics.Rect

/**
 * Holds calibrated screen coordinates for the RANDOMIZE button tap target
 * and the 6 OCR scan boxes for STR, AGI, SPI, MND, RES, and SPD.
 */
data class OverlayConfig(
    val randomizeTarget: Point,
    val statBoxes: MutableMap<StatType, Rect>
) {
    companion object {
        /**
         * Sensible default landscape layout matching the target RPG character creation screen:
         * RANDOMIZE button at top-left, 6 stat boxes stacked vertically along the left side.
         */
        fun defaultForScreen(screenWidth: Int, screenHeight: Int): OverlayConfig {
            val w = screenWidth.coerceAtLeast(1280)
            val h = screenHeight.coerceAtLeast(720)

            val tapTarget = Point(
                (w * 0.14f).toInt(),
                (h * 0.11f).toInt()
            )

            val boxLeft = (w * 0.15f).toInt()
            val boxWidth = (w * 0.065f).toInt().coerceAtLeast(72)
            val boxHeight = (h * 0.075f).toInt().coerceAtLeast(48)
            val startTop = (h * 0.25f).toInt()
            val rowStep = (h * 0.11f).toInt()

            val boxes = LinkedHashMap<StatType, Rect>()
            StatType.ordered.forEachIndexed { index, stat ->
                val top = startTop + index * rowStep
                boxes[stat] = Rect(boxLeft, top, boxLeft + boxWidth, top + boxHeight)
            }

            return OverlayConfig(tapTarget, boxes)
        }
    }
}
