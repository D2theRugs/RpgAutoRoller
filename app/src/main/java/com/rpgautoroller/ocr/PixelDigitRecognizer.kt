package com.rpgautoroller.ocr

import android.graphics.Bitmap
import android.graphics.Rect
import kotlin.math.abs

/**
 * Fast, deterministic recognizer tailored for bright cyan/red/white pixel-art digits
 * on a dark box. Strips any captured box-frame borders before segmenting digits so
 * double-digit numbers ('10', '11', etc.) never merge into '0'.
 */
object PixelDigitRecognizer {

    private const val GRID_W = 6
    private const val GRID_H = 8

    private val templates: Array<IntArray> = arrayOf(
        // 0
        intArrayOf(
            0,1,1,1,1,0,
            1,1,0,0,1,1,
            1,1,0,0,1,1,
            1,1,0,0,1,1,
            1,1,0,0,1,1,
            1,1,0,0,1,1,
            1,1,0,0,1,1,
            0,1,1,1,1,0
        ),
        // 1 (Caves of Lore serif '1': top-left hook, center-right stem, wide bottom base)
        intArrayOf(
            0,0,1,1,0,0,
            0,1,1,1,0,0,
            1,1,1,1,0,0,
            0,0,1,1,0,0,
            0,0,1,1,0,0,
            0,0,1,1,0,0,
            0,0,1,1,0,0,
            1,1,1,1,1,1
        ),
        // 2
        intArrayOf(
            0,1,1,1,1,0,
            1,1,0,0,1,1,
            0,0,0,0,1,1,
            0,0,0,1,1,0,
            0,0,1,1,0,0,
            0,1,1,0,0,0,
            1,1,0,0,0,0,
            1,1,1,1,1,1
        ),
        // 3
        intArrayOf(
            0,1,1,1,1,0,
            1,1,0,0,1,1,
            0,0,0,0,1,1,
            0,0,1,1,1,0,
            0,0,0,0,1,1,
            0,0,0,0,1,1,
            1,1,0,0,1,1,
            0,1,1,1,1,0
        ),
        // 4
        intArrayOf(
            0,0,0,1,1,0,
            0,0,1,1,1,0,
            0,1,1,0,1,0,
            1,1,0,0,1,0,
            1,1,1,1,1,1,
            0,0,0,0,1,0,
            0,0,0,0,1,0,
            0,0,0,0,1,0
        ),
        // 5
        intArrayOf(
            1,1,1,1,1,1,
            1,1,0,0,0,0,
            1,1,0,0,0,0,
            1,1,1,1,1,0,
            0,0,0,0,1,1,
            0,0,0,0,1,1,
            1,1,0,0,1,1,
            0,1,1,1,1,0
        ),
        // 6
        intArrayOf(
            0,1,1,1,1,0,
            1,1,0,0,0,0,
            1,1,0,0,0,0,
            1,1,1,1,1,0,
            1,1,0,0,1,1,
            1,1,0,0,1,1,
            1,1,0,0,1,1,
            0,1,1,1,1,0
        ),
        // 7 (Caves of Lore hooked '7')
        intArrayOf(
            1,1,1,1,1,1,
            1,1,0,0,1,1,
            1,0,0,1,1,0,
            0,0,1,1,0,0,
            0,0,1,1,0,0,
            0,0,1,0,0,0,
            0,0,1,0,0,0,
            0,0,1,0,0,0
        ),
        // 8
        intArrayOf(
            0,1,1,1,1,0,
            1,1,0,0,1,1,
            1,1,0,0,1,1,
            0,1,1,1,1,0,
            1,1,0,0,1,1,
            1,1,0,0,1,1,
            1,1,0,0,1,1,
            0,1,1,1,1,0
        ),
        // 9
        intArrayOf(
            0,1,1,1,1,0,
            1,1,0,0,1,1,
            1,1,0,0,1,1,
            0,1,1,1,1,1,
            0,0,0,0,1,1,
            0,0,0,0,1,1,
            0,0,0,0,1,1,
            0,1,1,1,1,0
        )
    )

    fun recognize(source: Bitmap, region: Rect): Int? {
        val left = region.left.coerceIn(0, source.width - 1)
        val top = region.top.coerceIn(0, source.height - 1)
        val right = region.right.coerceIn(left + 1, source.width)
        val bottom = region.bottom.coerceIn(top + 1, source.height)
        val w = right - left
        val h = bottom - top
        if (w < 8 || h < 8) return null

        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, left, top, w, h)

        val valArr = IntArray(w * h)
        var minVal = 255
        var maxVal = 0
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val v = maxOf(r, maxOf(g, b))
            valArr[i] = v
            if (v < minVal) minVal = v
            if (v > maxVal) maxVal = v
        }

        val contrast = maxVal - minVal
        if (contrast < 45 || maxVal < 130) return null

        val threshold = (maxVal - contrast * 0.40f).toInt().coerceIn(110, 215)
        val mask = BooleanArray(w * h) { valArr[it] >= threshold }

        // Strip any horizontal or vertical stone-frame border lines inside the outer edges
        stripBorderLines(mask, w, h)

        // Segment digits by vertical projection
        val colHasInk = BooleanArray(w)
        for (x in 0 until w) {
            var count = 0
            for (y in 0 until h) {
                if (mask[y * w + x]) count++
            }
            colHasInk[x] = count >= 2
        }

        val digitRanges = mutableListOf<IntRange>()
        var x = 0
        while (x < w) {
            if (colHasInk[x]) {
                val start = x
                while (x < w && colHasInk[x]) x++
                val end = x - 1
                digitRanges.add(start..end)
            } else {
                x++
            }
        }

        if (digitRanges.isEmpty()) return null

        val sb = StringBuilder()
        for (xRange in digitRanges) {
            var yTop = h
            var yBot = -1
            var inkCount = 0
            for (py in 0 until h) {
                for (px in xRange) {
                    if (mask[py * w + px]) {
                        if (py < yTop) yTop = py
                        if (py > yBot) yBot = py
                        inkCount++
                    }
                }
            }
            if (yBot < yTop) continue
            val gw = xRange.last - xRange.first + 1
            val gh = yBot - yTop + 1

            // Filter out tiny speckles (<32% of box height)
            if (gh < (h * 0.32f).toInt().coerceAtLeast(5)) continue
            if (inkCount < 6) continue

            val digit = classifyGlyph(mask, w, xRange.first, yTop, gw, gh) ?: return null
            sb.append(digit)
        }

        return sb.toString().toIntOrNull()
    }

    /**
     * Clears horizontal border lines in the top/bottom 22% of the crop and vertical
     * border lines in the left/right 15% of the crop so game frame lines never merge
     * adjacent digits (e.g. '11' or '10' merging into '0').
     */
    private fun stripBorderLines(mask: BooleanArray, w: Int, h: Int) {
        val edgeY = (h * 0.22f).toInt().coerceAtLeast(2)
        for (y in 0 until h) {
            if (y >= edgeY && y < h - edgeY) continue
            var cnt = 0
            for (x in 0 until w) if (mask[y * w + x]) cnt++
            if (cnt > w * 0.58f) {
                for (x in 0 until w) mask[y * w + x] = false
            }
        }

        val edgeX = (w * 0.15f).toInt().coerceAtLeast(2)
        for (x in 0 until w) {
            if (x >= edgeX && x < w - edgeX) continue
            var cnt = 0
            for (y in 0 until h) if (mask[y * w + x]) cnt++
            if (cnt > h * 0.65f) {
                for (y in 0 until h) mask[y * w + x] = false
            }
        }
    }

    private fun classifyGlyph(
        mask: BooleanArray,
        stride: Int,
        x0: Int,
        y0: Int,
        gw: Int,
        gh: Int
    ): Int? {
        val aspect = gw.toFloat() / gh.toFloat()
        if (aspect <= 0.44f) return 1

        val grid = FloatArray(GRID_W * GRID_H)
        for (gy in 0 until GRID_H) {
            val sy0 = y0 + (gy * gh) / GRID_H
            val sy1 = (y0 + ((gy + 1) * gh) / GRID_H).coerceAtLeast(sy0 + 1)
            for (gx in 0 until GRID_W) {
                val sx0 = x0 + (gx * gw) / GRID_W
                val sx1 = (x0 + ((gx + 1) * gw) / GRID_W).coerceAtLeast(sx0 + 1)
                var on = 0
                var total = 0
                for (sy in sy0 until sy1) {
                    for (sx in sx0 until sx1) {
                        if (mask[sy * stride + sx]) on++
                        total++
                    }
                }
                grid[gy * GRID_W + gx] = on.toFloat() / total.coerceAtLeast(1)
            }
        }

        val scores = FloatArray(10)
        for (d in 0..9) {
            val tmpl = templates[d]
            var diff = 0f
            for (i in 0 until GRID_W * GRID_H) {
                diff += abs(grid[i] - tmpl[i].toFloat())
            }
            scores[d] = 1f - (diff / (GRID_W * GRID_H))
        }

        // Topological tie-breakers
        val centerFill = (grid[3 * 6 + 2] + grid[3 * 6 + 3] + grid[4 * 6 + 2] + grid[4 * 6 + 3]) / 4f
        val topRightFill = (grid[1 * 6 + 4] + grid[1 * 6 + 5] + grid[2 * 6 + 4] + grid[2 * 6 + 5]) / 4f
        val botLeftFill = (grid[5 * 6 + 0] + grid[5 * 6 + 1] + grid[6 * 6 + 0] + grid[6 * 6 + 1]) / 4f
        val midRightFill = (grid[3 * 6 + 4] + grid[3 * 6 + 5] + grid[4 * 6 + 4] + grid[4 * 6 + 5]) / 4f
        val botRowFill = (0..5).sumOf { grid[7 * 6 + it].toDouble() }.toFloat() / 6f

        if (centerFill < 0.22f && topRightFill > 0.35f && botLeftFill > 0.35f) {
            scores[0] += 0.14f
            scores[8] -= 0.10f
        }
        if (centerFill > 0.40f && topRightFill < 0.25f && botLeftFill > 0.35f) {
            scores[6] += 0.14f
            scores[0] -= 0.12f
        }
        // Only boost '9' when right-middle stroke is present and bottom row isn't a solid '1'/'2' base
        if (centerFill > 0.40f && topRightFill > 0.35f && botLeftFill < 0.25f &&
            midRightFill > 0.35f && botRowFill < 0.78f
        ) {
            scores[9] += 0.14f
            scores[0] -= 0.12f
        }
        if (centerFill > 0.45f && topRightFill > 0.35f && botLeftFill > 0.35f) {
            scores[8] += 0.12f
            scores[0] -= 0.12f
        }
        // Caves of Lore serif '1': solid bottom base + empty right-middle
        if (midRightFill < 0.22f && botRowFill > 0.72f) {
            scores[1] += 0.18f
            scores[9] -= 0.15f
        }

        var bestDigit = 0
        var bestScore = -1f
        for (d in 0..9) {
            if (scores[d] > bestScore) {
                bestScore = scores[d]
                bestDigit = d
            }
        }

        return if (bestScore >= 0.55f) bestDigit else null
    }
}
