package com.rpgautoroller.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect

/**
 * Prepares cropped stat-box bitmaps for ML Kit Text Recognition:
 * - Upscales 4x so small pixel-art numbers meet ML Kit's minimum glyph height.
 * - Produces both a smooth inverted-grayscale pass (best for ML Kit's neural model)
 *   and a hard binary-thresholded pass as fallback, each with a 32px white quiet-zone border.
 */
object ImagePreprocessor {

    private const val SCALE_FACTOR = 4
    private const val BORDER_PADDING_PX = 32

    fun cropAndPreprocess(source: Bitmap, region: Rect, binaryThreshold: Boolean = false): Bitmap? {
        val left = region.left.coerceIn(0, source.width - 1)
        val top = region.top.coerceIn(0, source.height - 1)
        val right = region.right.coerceIn(left + 1, source.width)
        val bottom = region.bottom.coerceIn(top + 1, source.height)
        val cropW = right - left
        val cropH = bottom - top
        if (cropW < 4 || cropH < 4) return null

        val cropped = Bitmap.createBitmap(source, left, top, cropW, cropH)
        val upscaled = Bitmap.createScaledBitmap(
            cropped,
            cropW * SCALE_FACTOR,
            cropH * SCALE_FACTOR,
            !binaryThreshold // Smooth bilinear for primary pass; sharp nearest-neighbor for binary fallback
        )
        if (upscaled !== cropped) {
            cropped.recycle()
        }

        val w = upscaled.width
        val h = upscaled.height
        val pixels = IntArray(w * h)
        upscaled.getPixels(pixels, 0, w, 0, 0, w, h)
        upscaled.recycle()

        val luminance = IntArray(pixels.size)
        val histogram = IntArray(256)
        var lumSum = 0L
        var minLum = 255
        var maxLum = 0
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val lum = ((77 * r + 150 * g + 29 * b) shr 8).coerceIn(0, 255)
            luminance[i] = lum
            histogram[lum]++
            lumSum += lum
            if (lum < minLum) minLum = lum
            if (lum > maxLum) maxLum = lum
        }

        if (binaryThreshold) {
            val meanLum = (lumSum / pixels.size.coerceAtLeast(1)).toInt()
            val otsu = computeOtsuThreshold(histogram, pixels.size)
            val threshold = maxOf(otsu, meanLum + 28).coerceIn(115, 200)
            for (i in pixels.indices) {
                pixels[i] = if (luminance[i] >= threshold) Color.BLACK else Color.WHITE
            }
        } else {
            // High-contrast inverted grayscale: bright white digits -> dark ink on pure white
            val span = (maxLum - minLum).coerceAtLeast(1)
            for (i in pixels.indices) {
                val norm = ((luminance[i] - minLum) * 255) / span
                val inv = (255 - norm).coerceIn(0, 255)
                val boosted = if (inv > 170) 255 else if (inv < 75) 0 else inv
                pixels[i] = Color.rgb(boosted, boosted, boosted)
            }
        }

        val processed = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        processed.setPixels(pixels, 0, w, 0, 0, w, h)

        val padded = Bitmap.createBitmap(
            w + BORDER_PADDING_PX * 2,
            h + BORDER_PADDING_PX * 2,
            Bitmap.Config.ARGB_8888
        )
        val canvas = Canvas(padded)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(processed, BORDER_PADDING_PX.toFloat(), BORDER_PADDING_PX.toFloat(), null)
        processed.recycle()

        return padded
    }

    private fun computeOtsuThreshold(histogram: IntArray, total: Int): Int {
        var sum = 0L
        for (t in 0..255) sum += t.toLong() * histogram[t]

        var sumB = 0L
        var wB = 0
        var maxVariance = -1.0
        var bestThreshold = 150

        for (t in 0..255) {
            wB += histogram[t]
            if (wB == 0) continue
            val wF = total - wB
            if (wF == 0) break

            sumB += t.toLong() * histogram[t]
            val mB = sumB.toDouble() / wB
            val mF = (sum - sumB).toDouble() / wF
            val diff = mB - mF
            val variance = wB.toDouble() * wF.toDouble() * diff * diff

            if (variance > maxVariance) {
                maxVariance = variance
                bestThreshold = t
            }
        }
        return bestThreshold
    }
}
