package com.rpgautoroller.ocr

import android.graphics.Bitmap
import android.graphics.Point
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.rpgautoroller.model.OverlayConfig
import com.rpgautoroller.model.StatType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.tasks.await
import kotlin.math.abs

data class AutoDetectResult(
    val config: OverlayConfig,
    val detectedRandomize: Boolean,
    val detectedStats: Set<StatType>,
    val detectedPoints: Boolean
)

class OcrEngine {

    private val recognizer: TextRecognizer =
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    private data class PassSpec(val binary: Boolean, val scale: Int, val trim: Float)

    private val ocrPasses = listOf(
        PassSpec(binary = false, scale = 4, trim = 0f),
        PassSpec(binary = true, scale = 4, trim = 0f),
        PassSpec(binary = true, scale = 5, trim = 0.08f)
    )

    /**
     * Runs up to 3 preprocessing passes per stat box and picks the consensus value.
     */
    suspend fun readRegion(screenBitmap: Bitmap, rect: Rect): Int? {
        val pixelGuess = PixelDigitRecognizer.recognize(screenBitmap, rect)
        if (pixelGuess != null) return pixelGuess

        val readings = mutableListOf<Int>()
        for (pass in ocrPasses) {
            val processed = ImagePreprocessor.cropAndPreprocess(
                source = screenBitmap,
                region = rect,
                binaryThreshold = pass.binary,
                scaleFactor = pass.scale,
                trimPercent = pass.trim
            ) ?: continue

            try {
                val result = recognizer.process(InputImage.fromBitmap(processed, 0)).await()
                val value = parseStatNumber(result.text)
                if (value != null) {
                    readings.add(value)
                    if (readings.count { it == value } >= 2) return value
                }
            } catch (_: Exception) {
                // Try next pass
            } finally {
                processed.recycle()
            }
        }

        return readings
            .groupingBy { it }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key
    }

    suspend fun readAllStats(
        screenBitmap: Bitmap,
        statBoxes: Map<StatType, Rect>
    ): Map<StatType, Int?> = coroutineScope {
        val deferred = StatType.ordered.map { stat ->
            async(Dispatchers.Default) {
                val rect = statBoxes[stat] ?: return@async stat to null
                stat to readRegion(screenBitmap, rect)
            }
        }
        deferred.awaitAll().toMap()
    }

    /**
     * Scans the full landscape screen via ML Kit OCR to automatically locate the
     * "RANDOMIZE" button and the 6 stat number boxes (STR, AGI, SPI, MND, RES, SPD),
     * then snaps/interpolates any outlier or missing box to the vertical stat column.
     */
    suspend fun autoDetectLayout(
        screenBitmap: Bitmap,
        fallbackConfig: OverlayConfig
    ): AutoDetectResult {
        val textResult = recognizer.process(InputImage.fromBitmap(screenBitmap, 0)).await()
        val elements = collectElements(textResult)

        var randomizePoint = Point(fallbackConfig.randomizeTarget.x, fallbackConfig.randomizeTarget.y)
        var detectedRandomize = false

        val rndCandidates = elements.filter { el ->
            val upper = el.text.uppercase().replace(Regex("[^A-Z]"), "")
            upper.contains("RANDOM") || upper == "RND"
        }
        val bestRnd = rndCandidates.minByOrNull { el ->
            val box = el.boundingBox ?: return@minByOrNull Int.MAX_VALUE
            box.left + box.top
        }
        bestRnd?.boundingBox?.let { box ->
            randomizePoint = Point(box.centerX(), box.centerY())
            detectedRandomize = true
        }

        val detectedBoxes = LinkedHashMap<StatType, Rect>()
        val detectedStats = mutableSetOf<StatType>()

        val numericElements = elements.filter { el ->
            el.boundingBox != null && parseStatNumber(el.text) != null
        }

        // Stat labels are on the left side of the landscape screen
        val leftMaxX = (screenBitmap.width * 0.45f).toInt()

        for (stat in StatType.ordered) {
            val labelElement = elements.firstOrNull { el ->
                val box = el.boundingBox ?: return@firstOrNull false
                if (box.left > leftMaxX) return@firstOrNull false
                val clean = el.text.uppercase().replace(Regex("[^A-Z]"), "")
                clean == stat.label || (clean.startsWith(stat.label) && clean.length <= 4)
            }
            val labelBox = labelElement?.boundingBox ?: continue

            val rightNumberBox = numericElements
                .mapNotNull { it.boundingBox }
                .filter { numBox ->
                    val sameRow = abs(numBox.centerY() - labelBox.centerY()) <= (labelBox.height() * 1.1f)
                    val toTheRight = numBox.left >= labelBox.right - 8 &&
                        numBox.left <= labelBox.right + (labelBox.width() * 4.5f)
                    sameRow && toTheRight
                }
                .minByOrNull { it.left }

            if (rightNumberBox != null) {
                val padX = (rightNumberBox.width() * 0.24f).toInt().coerceAtLeast(10)
                val padY = (rightNumberBox.height() * 0.22f).toInt().coerceAtLeast(8)
                detectedBoxes[stat] = Rect(
                    (rightNumberBox.left - padX).coerceAtLeast(0),
                    (rightNumberBox.top - padY).coerceAtLeast(0),
                    (rightNumberBox.right + padX).coerceAtMost(screenBitmap.width),
                    (rightNumberBox.bottom + padY).coerceAtMost(screenBitmap.height)
                )
                detectedStats.add(stat)
            }
        }

        // Column-align and interpolate any missing or misaligned stat box (e.g. SPI)
        val finalBoxes = LinkedHashMap<StatType, Rect>()
        fallbackConfig.statBoxes.forEach { (k, v) -> finalBoxes[k] = Rect(v) }

        if (detectedBoxes.size >= 2) {
            val sortedCenters = detectedBoxes.values.map { it.centerX() }.sorted()
            val sortedWidths = detectedBoxes.values.map { it.width() }.sorted()
            val sortedHeights = detectedBoxes.values.map { it.height() }.sorted()

            val medianCenterX = sortedCenters[sortedCenters.size / 2]
            val medianWidth = sortedWidths[sortedWidths.size / 2]
            val medianHeight = sortedHeights[sortedHeights.size / 2]

            // Enforce generous uniform box width so single-digit and double-digit numbers never clip
            val colWidth = maxOf(medianWidth, (medianHeight * 1.9f).toInt()).coerceAtLeast(72)
            val colHeight = medianHeight.coerceAtLeast(44)
            val colLeft = (medianCenterX - colWidth / 2).coerceIn(0, (screenBitmap.width - colWidth).coerceAtLeast(0))

            // Remove horizontal outliers (like RES jumping onto parchment)
            val cleanColumn = detectedBoxes.filterValues { rect ->
                abs(rect.centerX() - medianCenterX) <= (colWidth * 0.7f)
            }

            if (cleanColumn.size >= 2) {
                val indexed = StatType.ordered.mapIndexedNotNull { idx, stat ->
                    cleanColumn[stat]?.let { idx to it }
                }
                val first = indexed.first()
                val last = indexed.last()
                val stepY = if (last.first > first.first) {
                    (last.second.centerY() - first.second.centerY()).toFloat() / (last.first - first.first)
                } else {
                    colHeight * 1.5f
                }

                StatType.ordered.forEachIndexed { idx, stat ->
                    val existing = cleanColumn[stat]
                    val expectedCenterY = (first.second.centerY() + (idx - first.first) * stepY).toInt()
                    val isVerticalOutlier = existing != null && abs(existing.centerY() - expectedCenterY) > colHeight
                    val centerY = if (existing != null && !isVerticalOutlier) existing.centerY() else expectedCenterY
                    val top = (centerY - colHeight / 2).coerceIn(0, (screenBitmap.height - colHeight).coerceAtLeast(0))

                    finalBoxes[stat] = Rect(
                        colLeft,
                        top,
                        (colLeft + colWidth).coerceAtMost(screenBitmap.width),
                        (top + colHeight).coerceAtMost(screenBitmap.height)
                    )
                    detectedStats.add(stat)
                }
            } else {
                detectedBoxes.forEach { (k, v) -> finalBoxes[k] = v }
            }
        } else {
            detectedBoxes.forEach { (k, v) -> finalBoxes[k] = v }
        }

        // Locate the top "Points:" counter box
        var pointsBox = Rect(fallbackConfig.pointsBox)
        var detectedPoints = false
        val ptsLabel = elements.firstOrNull { el ->
            val box = el.boundingBox ?: return@firstOrNull false
            if (box.top > screenBitmap.height * 0.30f) return@firstOrNull false
            val clean = el.text.uppercase().replace(Regex("[^A-Z]"), "")
            clean.contains("POINT") || clean == "PTS"
        }
        ptsLabel?.boundingBox?.let { labelBox ->
            val ptsNumBox = numericElements
                .mapNotNull { it.boundingBox }
                .filter { numBox ->
                    val sameRow = abs(numBox.centerY() - labelBox.centerY()) <= (labelBox.height() * 1.1f)
                    val toTheRight = numBox.left >= labelBox.right - 8 &&
                        numBox.left <= labelBox.right + (labelBox.width() * 3.5f)
                    sameRow && toTheRight
                }
                .minByOrNull { it.left }

            if (ptsNumBox != null) {
                val padX = (ptsNumBox.width() * 0.40f).toInt().coerceAtLeast(18)
                val padY = (ptsNumBox.height() * 0.25f).toInt().coerceAtLeast(10)
                pointsBox = Rect(
                    (ptsNumBox.left - padX).coerceAtLeast(0),
                    (ptsNumBox.top - padY).coerceAtLeast(0),
                    (ptsNumBox.right + padX).coerceAtMost(screenBitmap.width),
                    (ptsNumBox.bottom + padY).coerceAtMost(screenBitmap.height)
                )
                detectedPoints = true
            }
        }

        return AutoDetectResult(
            config = OverlayConfig(randomizePoint, finalBoxes, pointsBox),
            detectedRandomize = detectedRandomize,
            detectedStats = detectedStats,
            detectedPoints = detectedPoints
        )
    }

    private fun collectElements(visionText: Text): List<Text.Element> {
        val list = mutableListOf<Text.Element>()
        for (block in visionText.textBlocks) {
            for (line in block.lines) {
                list.addAll(line.elements)
            }
        }
        return list
    }

    /**
     * Parses an integer from ML Kit output, extracting the value after ':' if the
     * "VAL:" anchor is present and normalizing common pixel-art glyph confusions.
     */
    internal fun parseStatNumber(raw: String): Int? {
        if (raw.isBlank()) return null
        val afterColon = if (raw.contains(":")) raw.substringAfterLast(":") else raw
        val normalized = afterColon.trim()
            .replace(" ", "")
            .replace('O', '0')
            .replace('o', '0')
            .replace('D', '0')
            .replace('I', '1')
            .replace('l', '1')
            .replace('|', '1')
            .replace('Z', '2')
            .replace('z', '2')
            .replace('A', '4')
            .replace('S', '5')
            .replace('s', '5')
            .replace('G', '6')
            .replace('b', '6')
            .replace('T', '7')
            .replace('B', '8')
            .replace('g', '9')
            .replace('q', '9')

        val digits = Regex("[0-9]+").find(normalized)?.value ?: return null
        return digits.toIntOrNull()
    }

    fun close() {
        recognizer.close()
    }
}
