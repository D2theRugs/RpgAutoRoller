package com.rpgautoroller.service

import com.rpgautoroller.capture.ScreenCaptureManager
import com.rpgautoroller.model.OverlayConfig
import com.rpgautoroller.model.RollCriteria
import com.rpgautoroller.model.RollResult
import com.rpgautoroller.model.StatType
import com.rpgautoroller.ocr.OcrEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Runs the core loop:
 * Tap RANDOMIZE -> wait for slider delay (100ms-2000ms for 30+ FPS) ->
 * capture & OCR 6 stat regions + Points box -> double-verify on match ->
 * stop immediately and alert; otherwise repeat.
 */
class AutoRollerEngine(
    private val scope: CoroutineScope,
    private val captureManager: ScreenCaptureManager,
    private val ocrEngine: OcrEngine,
    private val onRollUpdate: (RollResult) -> Unit,
    private val onMatchFound: (RollResult) -> Unit,
    private val onError: (String) -> Unit
) {
    private var loopJob: Job? = null

    val isRunning: Boolean
        get() = loopJob?.isActive == true

    fun start(
        configProvider: () -> OverlayConfig,
        criteriaProvider: () -> RollCriteria,
        delayMsProvider: () -> Long
    ) {
        if (isRunning) return

        val accessibility = AutoTapAccessibilityService.instance
        if (accessibility == null) {
            onError("Enable Accessibility Service first.")
            return
        }

        val initialCriteria = criteriaProvider()
        if (!initialCriteria.hasAnyCriteria()) {
            onError("Enter at least one Min stat or Points target.")
            return
        }

        loopJob = scope.launch(Dispatchers.Default) {
            var rollCount = 0
            try {
                while (isActive) {
                    val tapService = AutoTapAccessibilityService.instance
                    if (tapService == null) {
                        withContext(Dispatchers.Main) {
                            onError("Accessibility Service disconnected.")
                        }
                        break
                    }

                    val config = configProvider()
                    val criteria = criteriaProvider()
                    // Cap fastest speed at 100ms so 30+ FPS games always finish rendering
                    val delayMs = delayMsProvider().coerceIn(100L, 2000L)

                    val seqBeforeTap = captureManager.currentFrameSequence()

                    // 1. Tap RANDOMIZE
                    tapService.tap(
                        config.randomizeTarget.x.toFloat(),
                        config.randomizeTarget.y.toFloat()
                    )
                    rollCount++

                    // 2. Wait for the game to render the new roll
                    delay(delayMs)

                    // 3. Capture settled frame & OCR stats + Points box
                    val frame = captureManager.captureFrame(
                        minSequence = seqBeforeTap + 1L,
                        waitTimeoutMs = 200L
                    )
                    if (frame == null) {
                        withContext(Dispatchers.Main) {
                            onError("Screen capture frame unavailable.")
                        }
                        delay(200L)
                        continue
                    }

                    var (stats, points) = try {
                        readStatsAndPoints(frame, config)
                    } finally {
                        frame.recycle()
                    }

                    var matched = criteria.evaluate(stats, points)

                    // 4. Double-verify on match after 120ms so we never stop on a mid-render frame
                    if (matched) {
                        delay(120L)
                        val verifyFrame = captureManager.captureFrame(minSequence = 0L, waitTimeoutMs = 140L)
                        if (verifyFrame != null) {
                            val verified = try {
                                readStatsAndPoints(verifyFrame, config)
                            } finally {
                                verifyFrame.recycle()
                            }
                            stats = verified.first
                            points = verified.second
                            matched = criteria.evaluate(stats, points)
                        }
                    }

                    val result = RollResult(
                        rollCount = rollCount,
                        stats = stats,
                        totalPoints = points,
                        matched = matched
                    )

                    withContext(Dispatchers.Main) {
                        onRollUpdate(result)
                    }

                    if (matched) {
                        withContext(Dispatchers.Main) {
                            onMatchFound(result)
                        }
                        break
                    }
                }
            } catch (_: CancellationException) {
                // Cleanly cancelled by user Stop action
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    onError("Loop error: ${e.message ?: "unknown"}")
                }
            }
        }
    }

    private suspend fun readStatsAndPoints(
        frame: android.graphics.Bitmap,
        config: OverlayConfig
    ): Pair<Map<StatType, Int?>, Int?> = coroutineScope {
        val statsDeferred = async { ocrEngine.readAllStats(frame, config.statBoxes) }
        val ptsDeferred = async { ocrEngine.readRegion(frame, config.pointsBox) }
        statsDeferred.await() to ptsDeferred.await()
    }

    fun stop() {
        loopJob?.cancel()
        loopJob = null
    }
}
