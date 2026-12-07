package com.rpgautoroller.ocr

import android.graphics.Bitmap
import android.graphics.Rect
import kotlin.math.abs

/**
 * High-precision pixel-art digit recognizer trained on Caves of Lore's font (8x12 soft templates).
 * - Uses Otsu thresholding on max(R, G, B) so cyan, red, and white digits separate cleanly.
 * - Strips horizontal/vertical box borders before segmenting digits.
 * - Splits any wide merged blob (aspect > 1.25) at its lowest-ink vertical valley.
 * - Scores 8x12 continuous cell densities against 0..100 empirical templates.
 */
object PixelDigitRecognizer {

    private const val GRID_W = 8
    private const val GRID_H = 12

    private val templates: Array<IntArray> = arrayOf(
        // 0 (clean Manual:OFF Caves of Lore '0')
        intArrayOf(
              0, 50,100,100,100,100,100,  0,
              0,100,100,100,100,100,100,  0,
             75,100, 75, 50, 50, 75,100,100,
            100,100, 50,  0,  0, 50,100,100,
            100,100, 50,  0,  0, 50,100,100,
            100,100, 50,  0,  0, 50,100,100,
            100,100, 50,  0,  0, 50,100,100,
            100,100, 50,  0,  0, 50,100,100,
            100,100, 50,  0,  0, 50,100,100,
            100,100, 50,  0,  0, 50,100,100,
             50,100,100,100,100,100,100,100,
              0, 75,100,100,100,100,100,  0
        ),
        // 1
        intArrayOf(
              0,  0,  0, 78, 94, 33,  0,  0,
              0,  6, 33, 78, 86, 33,  0,  0,
              0, 28, 78, 58, 44, 33,  0,  0,
              0, 19, 56, 58, 44, 33,  0,  0,
              0,  0,  0, 69, 78, 33,  0,  0,
              0,  0,  0, 72, 61, 33,  0,  0,
              0,  0,  0, 67, 61, 33,  0,  0,
              0,  0,  0, 69, 72, 39,  0,  0,
              0, 11, 22, 83, 50, 44, 22, 22,
             11, 33, 44, 83, 72, 61, 42, 31,
             22, 33, 33, 61, 56, 67, 33, 28,
             83, 83, 83, 78, 78, 86, 83, 83
        ),
        // 2
        intArrayOf(
              0, 47,100, 93, 93,100, 60,  0,
              7, 73, 97, 93, 93, 97,100,  7,
             58,100, 57, 13, 13, 57, 87, 90,
             33, 60, 30,  0,  5, 60, 68, 77,
              0,  0,  0,  0, 50, 83, 57, 90,
              0,  0, 20, 33, 65, 75, 85, 63,
              0,  3, 60, 67, 70, 90, 93,  0,
              2, 37, 68, 72, 77, 98, 33,  0,
             13, 67, 63, 95, 90, 50,  0,  0,
             77, 78, 63, 57,  7,  7,  3,  3,
            100, 70, 73, 67, 17, 13, 13, 13,
             82, 97, 92, 97, 97, 97, 97, 97
        ),
        // 3
        intArrayOf(
             30, 72,100,100,100,100, 98, 30,
             30, 68, 55, 40, 40, 55, 70, 30,
             68, 85, 71, 42, 42, 71, 91, 70,
             50, 72, 39, 15, 15, 54, 84, 69,
             30, 30, 15,  0,  0, 48, 60, 78,
              0,  0,  0, 22, 50, 75, 88, 51,
              0,  0,  0, 48, 95,100, 98, 22,
              1,  2,  0,  9, 35, 68, 92, 71,
             36, 42, 21,  0,  0, 50, 82, 86,
             66, 85, 45,  4,  2, 50, 78, 96,
             42, 98, 78, 55, 55, 78,100, 60,
              2, 61, 95, 85, 85, 85, 85,  2
        ),
        // 4
        intArrayOf(
             21, 21, 25, 58, 96, 92, 92, 17,
              4,  4, 25, 58, 79, 58, 83,  0,
              4,  4, 48, 85, 71, 52, 96,  0,
              4, 23, 75, 90, 81, 58, 96,  0,
             10, 62, 98, 60, 58, 75, 96,  0,
             35, 94, 85, 44, 58, 56, 88,  0,
             92, 75, 67, 12, 54, 54, 88,  8,
             96, 75, 83, 67, 83, 46, 77, 62,
             71, 83, 83, 83, 96, 54, 83, 88,
             12, 17, 17, 17, 58, 71, 79, 17,
              0,  0,  4,  0, 50, 62, 88,  0,
              0,  0,  0,  0, 42, 88, 92,  0
        ),
        // 5
        intArrayOf(
             75,100,100,100, 88, 88, 94, 81,
             88, 69, 75, 62, 62, 62, 62, 62,
             94, 72, 62, 25, 25, 25, 25, 25,
            100, 59, 81, 38, 38, 38, 31,  6,
             94, 88, 94, 88, 88, 88, 81,  0,
             31, 38, 38, 38, 38, 69, 78, 59,
              0,  0,  0,  0,  0, 44, 50, 69,
              3,  6,  0,  0,  0, 38, 69, 72,
             19, 25,  9,  0,  0, 38, 50, 66,
             50, 94, 53,  9,  9, 44, 94, 88,
             50,100, 69, 25, 25, 69,100, 81,
              6, 72, 94, 94, 94, 94, 94,  6
        ),
        // 6
        intArrayOf(
             25, 25, 44, 94,100, 88, 56, 25,
              6, 16, 66, 75, 62, 62, 62,  0,
             12, 47, 88, 69, 31, 31, 25,  0,
             53, 72, 84, 41, 12, 12,  9,  0,
             75, 69, 62,  9,  0,  0,  0,  0,
             91, 75, 75, 50, 50, 50, 50,  0,
            100, 69,100, 75, 75, 88, 88, 31,
             94, 78, 75, 41, 38, 72, 88, 69,
            100, 81, 62,  0,  0, 38, 75, 81,
             69,100, 75, 19, 19, 50, 94, 88,
             38, 88, 81, 56, 56, 81,100, 50,
             12, 50, 88, 81, 81, 81, 78,  9
        ),
        // 7
        intArrayOf(
             93, 71, 86,100, 71, 71, 71, 71,
             57, 71, 71,100, 86,100,100, 71,
             79, 57, 61, 64, 43, 82, 75, 82,
             64, 57, 36, 43, 21, 71, 93, 86,
             36, 21, 32, 36, 36,100, 86, 21,
             43, 43, 50, 54, 86, 86, 50,  7,
             14, 21, 14, 43, 93, 71, 14,  0,
              0,  7, 39, 96, 93, 21,  4,  0,
              0,  7, 57,100, 75,  7,  0,  0,
              0,  4, 64, 68, 75,  0,  0,  0,
              0,  0, 50, 50, 71,  0,  0,  0,
              7,  7, 50, 93, 54,  7,  7,  7
        ),
        // 8
        intArrayOf(
             50, 62, 88, 75, 75, 88, 62, 50,
             12, 69, 62, 50, 50, 62, 69, 12,
             69, 88, 69, 75, 75, 69, 88, 69,
             81, 88, 56, 25, 25, 56, 88, 81,
             75,100, 44,  0,  0, 44,100, 75,
             62,100, 62, 50, 50, 62,100, 62,
             25, 75,100,100,100,100, 75, 25,
             75,100, 94, 44, 44, 94,100, 75,
            100,100, 75,  0,  0, 75,100,100,
            100,100, 69, 25, 25, 69,100,100,
             50,100,100, 62, 62,100,100, 50,
              6, 56, 81, 81, 81, 81, 56,  6
        ),
        // 9
        intArrayOf(
             40, 30, 70, 80, 50, 60, 30,  0,
             30, 70, 70,100, 90,100, 85,  5,
             70, 70, 75, 70, 60,100,100, 60,
             60, 75, 70, 30, 10, 55, 95,100,
             70, 90, 80, 30,  0, 55, 80, 80,
             60, 80,100, 90, 75, 95, 80, 80,
              0, 60, 70, 80,100,100, 80, 80,
              0, 20, 30, 30, 50,100, 80, 75,
              0,  0,  0,  0, 10, 90,100, 90,
              0, 10, 20, 20, 60,100, 95, 20,
              0, 50, 70, 90,100,100, 40,  0,
             10, 45, 95,100,100, 70, 10, 10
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
        val hist = IntArray(256)
        var minVal = 255
        var maxVal = 0
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val v = maxOf(r, maxOf(g, b))
            valArr[i] = v
            hist[v]++
            if (v < minVal) minVal = v
            if (v > maxVal) maxVal = v
        }

        val contrast = maxVal - minVal
        if (contrast < 45 || maxVal < 130) return null

        val threshold = computeOtsuThreshold(hist, pixels.size).coerceIn(120, 185)
        val mask = BooleanArray(w * h) { valArr[it] >= threshold }

        stripBorderLines(mask, w, h)

        val colHasInk = BooleanArray(w)
        for (x in 0 until w) {
            var count = 0
            for (y in 0 until h) {
                if (mask[y * w + x]) count++
            }
            colHasInk[x] = count >= 2
        }

        val rawRanges = mutableListOf<IntRange>()
        var x = 0
        while (x < w) {
            if (colHasInk[x]) {
                val start = x
                while (x < w && colHasInk[x]) x++
                rawRanges.add(start..(x - 1))
            } else {
                x++
            }
        }
        if (rawRanges.isEmpty()) return null

        // Split any wide merged blob (aspect > 1.25) at its lowest-ink vertical valley
        val digitRanges = mutableListOf<IntRange>()
        for (r in rawRanges) {
            var y0 = h
            var y1 = -1
            for (py in 0 until h) {
                for (px in r) {
                    if (mask[py * w + px]) {
                        if (py < y0) y0 = py
                        if (py > y1) y1 = py
                    }
                }
            }
            if (y1 < y0) continue
            val gh = y1 - y0 + 1
            val gw = r.last - r.first + 1
            if (gw > gh * 1.25f && gw >= 14) {
                val mid0 = r.first + (gw * 0.30f).toInt()
                val mid1 = r.first + (gw * 0.70f).toInt()
                var bestSplit = (r.first + r.last) / 2
                var minInk = Int.MAX_VALUE
                for (cx in mid0..mid1) {
                    var colSum = 0
                    for (py in y0..y1) if (mask[py * w + cx]) colSum++
                    if (colSum < minInk) {
                        minInk = colSum
                        bestSplit = cx
                    }
                }
                if (bestSplit > r.first + 2 && bestSplit < r.last - 2) {
                    digitRanges.add(r.first..(bestSplit - 1))
                    digitRanges.add((bestSplit + 1)..r.last)
                    continue
                }
            }
            digitRanges.add(r)
        }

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

            if (gh < (h * 0.32f).toInt().coerceAtLeast(5)) continue
            if (inkCount < 6) continue

            val digit = classifyGlyph(mask, w, xRange.first, yTop, gw, gh) ?: return null
            sb.append(digit)
        }

        return sb.toString().toIntOrNull()
    }

    private fun stripBorderLines(mask: BooleanArray, w: Int, h: Int) {
        val edgeY = (h * 0.22f).toInt().coerceAtLeast(2)
        for (y in 0 until h) {
            if (y >= edgeY && y < h - edgeY) continue
            var cnt = 0
            for (x in 0 until w) if (mask[y * w + x]) cnt++
            if (cnt > w * 0.55f) {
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
        if (aspect <= 0.56f) return 1

        val grid = IntArray(GRID_W * GRID_H)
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
                grid[gy * GRID_W + gx] = (on * 100) / total.coerceAtLeast(1)
            }
        }

        val scores = IntArray(10)
        for (d in 0..9) {
            val tmpl = templates[d]
            var diffSum = 0
            for (i in 0 until GRID_W * GRID_H) {
                diffSum += abs(grid[i] - tmpl[i])
            }
            scores[d] = 10000 - (diffSum * 100) / (GRID_W * GRID_H)
        }

        // Gentle disambiguation when 6 vs 8 or 0 vs 8 are near-tied
        val topRight = (grid[3 * 8 + 6] + grid[3 * 8 + 7] + grid[4 * 8 + 6] + grid[4 * 8 + 7]) / 4
        if (abs(scores[6] - scores[8]) < 500) {
            if (topRight < 25) scores[6] += 400 else scores[8] += 300
        }
        val centerBar = (grid[5 * 8 + 3] + grid[5 * 8 + 4] + grid[6 * 8 + 3] + grid[6 * 8 + 4]) / 4
        if (abs(scores[0] - scores[8]) < 700) {
            if (centerBar < 20) scores[0] += 500 else scores[8] += 400
        }

        // Caves of Lore '1' is a center stem: col 7, left-mid (col 0), and right-mid (col 6) are empty
        val rightCol = (1..8).sumOf { grid[it * 8 + 7] } / 8
        val leftMid = (3..7).sumOf { grid[it * 8 + 0] } / 5
        val rightMid = (3..7).sumOf { grid[it * 8 + 6] } / 5
        if (rightCol < 25 && leftMid < 25 && rightMid < 25) {
            scores[1] += 2000
            scores[9] -= 1500
        }

        var bestDigit = 0
        var bestScore = -1
        for (d in 0..9) {
            if (scores[d] > bestScore) {
                bestScore = scores[d]
                bestDigit = d
            }
        }

        return if (bestScore >= 5200) bestDigit else null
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
