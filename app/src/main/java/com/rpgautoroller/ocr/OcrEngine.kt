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
    val detectedStats: Set<StatType>
)

class OcrEngine {

    private val recognizer: TextRecognizer =
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    /**
     * Crops, preprocesses (2x upscale + high-contrast grayscale threshold), and runs
     * ML Kit OCR in parallel across all 6 stat boxes.
     */
    suspend fun readAllStats(
        screenBitmap: Bitmap,
        statBoxes: Map<StatType, Rect>
    ): Map<StatType, Int?> = coroutineScope {
        val deferred = StatType.ordered.map { stat ->
            async(Dispatchers.Default) {
                val rect = statBoxes[stat] ?: return@async stat to null
                var parsed: Int? = null
                for (binary in listOf(false, true)) {
                    val processed = ImagePreprocessor.cropAndPreprocess(screenBitmap, rect, binary)
                        ?: continue
                    try {
                        val result = recognizer.process(InputImage.fromBitmap(processed, 0)).await()
                        parsed = parseStatNumber(result.text)
                        if (parsed != null) break
                    } catch (_: Exception) {
                        // Try next pass
                    } finally {
                        processed.recycle()
                    }
                }
                stat to parsed
            }
        }
        deferred.awaitAll().toMap()
    }

    /**
     * Scans the full landscape screen via ML Kit OCR to automatically locate the
     * "RANDOMIZE" button and the 6 stat number boxes (STR, AGI, SPI, MND, RES, SPD).
     */
    suspend fun autoDetectLayout(
        screenBitmap: Bitmap,
        fallbackConfig: OverlayConfig
    ): AutoDetectResult {
        val textResult = recognizer.process(InputImage.fromBitmap(screenBitmap, 0)).await()
        val elements = collectElements(textResult)

        var randomizePoint = Point(fallbackConfig.randomizeTarget.x, fallbackConfig.randomizeTarget.y)
        var detectedRandomize = false

        // 1. Locate "RANDOMIZE" button (prefer top-left quadrant)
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

        // 2. Locate the 6 stat labels and their corresponding value boxes to the right
        val newBoxes = LinkedHashMap<StatType, Rect>()
        fallbackConfig.statBoxes.forEach { (k, v) -> newBoxes[k] = Rect(v) }
        val detectedStats = mutableSetOf<StatType>()

        val numericElements = elements.filter { el ->
            el.boundingBox != null && parseStatNumber(el.text) != null
        }

        for (stat in StatType.ordered) {
            val labelElement = elements.firstOrNull { el ->
                val clean = el.text.uppercase().replace(Regex("[^A-Z]"), "")
                clean == stat.label || (clean.startsWith(stat.label) && clean.length <= 4)
            }
            val labelBox = labelElement?.boundingBox ?: continue

            // Search for a numeric element immediately to the right on the same row
            val rightNumberBox = numericElements
                .mapNotNull { it.boundingBox }
                .filter { numBox ->
                    val sameRow = abs(numBox.centerY() - labelBox.centerY()) <= (labelBox.height() * 1.1f)
                    val toTheRight = numBox.left >= labelBox.right - 8 &&
                        numBox.left <= labelBox.right + (labelBox.width() * 4.5f)
                    sameRow && toTheRight
                }
                .minByOrNull { it.left }

            val statRect = if (rightNumberBox != null) {
                val padX = (rightNumberBox.width() * 0.35f).toInt().coerceAtLeast(16)
                val padY = (rightNumberBox.height() * 0.30f).toInt().coerceAtLeast(10)
                Rect(
                    (rightNumberBox.left - padX).coerceAtLeast(0),
                    (rightNumberBox.top - padY).coerceAtLeast(0),
                    (rightNumberBox.right + padX).coerceAtMost(screenBitmap.width),
                    (rightNumberBox.bottom + padY).coerceAtMost(screenBitmap.height)
                )
            } else {
                // Fallback geometry: estimate the dark gray box immediately right of the label
                val estLeft = (labelBox.right + (labelBox.width() * 0.25f).toInt())
                    .coerceAtMost(screenBitmap.width - 40)
                val estWidth = (labelBox.width() * 1.5f).toInt().coerceAtLeast(72)
                val padY = (labelBox.height() * 0.25f).toInt().coerceAtLeast(8)
                Rect(
                    estLeft,
                    (labelBox.top - padY).coerceAtLeast(0),
                    (estLeft + estWidth).coerceAtMost(screenBitmap.width),
                    (labelBox.bottom + padY).coerceAtMost(screenBitmap.height)
                )
            }

            newBoxes[stat] = statRect
            detectedStats.add(stat)
        }

        return AutoDetectResult(
            config = OverlayConfig(randomizePoint, newBoxes),
            detectedRandomize = detectedRandomize,
            detectedStats = detectedStats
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
     * Parses an integer from ML Kit output, normalizing common pixel-art glyph confusions
     * (e.g., O/D -> 0, I/l/| -> 1, S -> 5, B -> 8, Z -> 2).
     */
    internal fun parseStatNumber(raw: String): Int? {
        if (raw.isBlank()) return null
        val normalized = raw.trim()
            .replace('O', '0')
            .replace('o', '0')
            .replace('D', '0')
            .replace('I', '1')
            .replace('l', '1')
            .replace('|', '1')
            .replace('Z', '2')
            .replace('S', '5')
            .replace('s', '5')
            .replace('B', '8')

        val digits = Regex("[0-9]+").find(normalized)?.value ?: return null
        return digits.toIntOrNull()
    }

    fun close() {
        recognizer.close()
    }
}
