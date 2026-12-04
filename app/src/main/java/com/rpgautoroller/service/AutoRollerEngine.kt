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
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Runs the core loop:
 * Tap RANDOMIZE -> wait for slider delay -> capture & OCR 6 stat regions ->
 * stop immediately and alert if all active criteria are met; otherwise repeat.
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
                    val delayMs = delayMsProvider().coerceIn(25L, 2000L)

                    val seqBeforeTap = captureManager.currentFrameSequence()

                    // 1. Tap RANDOMIZE
                    tapService.tap(
                        config.randomizeTarget.x.toFloat(),
                        config.randomizeTarget.y.toFloat()
                    )
                    rollCount++

                    // 2. Wait for the user-configured slider delay
                    delay(delayMs)

                    // 3. Capture fresh post-tap screen frame & OCR the 6 stat boxes
                    val frame = captureManager.captureFrame(minSequence = seqBeforeTap + 1L, waitTimeoutMs = delayMs.coerceIn(75L, 250L))
                    if (frame == null) {
                        withContext(Dispatchers.Main) {
                            onError("Screen capture frame unavailable.")
                        }
                        delay(250L)
                        continue
                    }

                    val stats = try {
                        ocrEngine.readAllStats(frame, config.statBoxes)
                    } finally {
                        frame.recycle()
                    }

                    val allRead = StatType.ordered.all { stats[it] != null }
                    val totalPoints = if (allRead) {
                        StatType.ordered.sumOf { stats[it] ?: 0 }
                    } else {
                        null
                    }

                    val matched = criteria.evaluate(stats)
                    val result = RollResult(
                        rollCount = rollCount,
                        stats = stats,
                        totalPoints = totalPoints,
                        matched = matched
                    )

                    withContext(Dispatchers.Main) {
                        onRollUpdate(result)
                    }

                    // 4. Stop immediately & alert on match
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

    fun stop() {
        loopJob?.cancel()
        loopJob = null
    }
}
