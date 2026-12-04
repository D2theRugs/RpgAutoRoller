package com.rpgautoroller.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect

/**
 * Prepares cropped stat-box bitmaps for ML Kit Text Recognition:
 * 1. Safely crops the target Rect from the full screen frame.
 * 2. Upscales 3x with nearest-neighbor sampling (keeps pixel-art edges crisp and
 *    ensures small digits meet ML Kit's minimum character height).
 * 3. Applies high-contrast grayscale thresholding (white pixel-art digits on dark
 *    gray box -> crisp black digits on pure white padded canvas).
 */
object ImagePreprocessor {

    private const val SCALE_FACTOR = 3
    private const val BORDER_PADDING_PX = 24

    fun cropAndPreprocess(source: Bitmap, region: Rect): Bitmap? {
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
            false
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
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val lum = ((77 * r + 150 * g + 29 * b) shr 8).coerceIn(0, 255)
            luminance[i] = lum
            histogram[lum]++
            lumSum += lum
        }

        val meanLum = (lumSum / pixels.size.coerceAtLeast(1)).toInt()
        val otsu = computeOtsuThreshold(histogram, pixels.size)
        val threshold = maxOf(otsu, meanLum + 32).coerceIn(120, 200)

        // Invert bright pixel-font digits to crisp black on pure white background
        for (i in pixels.indices) {
            pixels[i] = if (luminance[i] >= threshold) Color.BLACK else Color.WHITE
        }

        val thresholded = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        thresholded.setPixels(pixels, 0, w, 0, 0, w, h)

        val padded = Bitmap.createBitmap(
            w + BORDER_PADDING_PX * 2,
            h + BORDER_PADDING_PX * 2,
            Bitmap.Config.ARGB_8888
        )
        val canvas = Canvas(padded)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(thresholded, BORDER_PADDING_PX.toFloat(), BORDER_PADDING_PX.toFloat(), null)
        thresholded.recycle()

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
