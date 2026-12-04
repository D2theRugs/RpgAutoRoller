package com.rpgautoroller.service

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Gravity
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.widget.doAfterTextChanged
import com.rpgautoroller.MainActivity
import com.rpgautoroller.R
import com.rpgautoroller.capture.ScreenCaptureManager
import com.rpgautoroller.databinding.ItemStatRowBinding
import com.rpgautoroller.databinding.OverlayPanelBinding
import com.rpgautoroller.model.OverlayConfig
import com.rpgautoroller.model.RollCriteria
import com.rpgautoroller.model.RollResult
import com.rpgautoroller.model.StatBound
import com.rpgautoroller.model.StatType
import com.rpgautoroller.ocr.OcrEngine
import com.rpgautoroller.storage.CalibrationStore
import com.rpgautoroller.ui.DraggableTargetView
import com.rpgautoroller.ui.ResizableScanBoxView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

class FloatingOverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var calibrationStore: CalibrationStore
    private lateinit var captureManager: ScreenCaptureManager
    private lateinit var ocrEngine: OcrEngine
    private lateinit var rollerEngine: AutoRollerEngine

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var panelBinding: OverlayPanelBinding? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private val statRowBindings = LinkedHashMap<StatType, ItemStatRowBinding>()

    private lateinit var config: OverlayConfig

    // Manual Adjust calibration overlays (1 tap target + 6 stat scan boxes)
    private var manualAdjustVisible = false
    private var targetView: DraggableTargetView? = null
    private var targetParams: WindowManager.LayoutParams? = null
    private val scanBoxViews = LinkedHashMap<StatType, ResizableScanBoxView>()
    private val scanBoxParams = LinkedHashMap<StatType, WindowManager.LayoutParams>()
    private var pointsBoxView: ResizableScanBoxView? = null
    private var pointsBoxParams: WindowManager.LayoutParams? = null

    private var delayMs: Long = 200L
    @Volatile
    private var cachedCriteria = RollCriteria()

    override fun onCreate() {
        super.onCreate()
        isServiceRunning = true
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        calibrationStore = CalibrationStore(this)
        ocrEngine = OcrEngine()
        captureManager = ScreenCaptureManager(this) {
            serviceScope.launch(Dispatchers.Main) {
                Toast.makeText(
                    this@FloatingOverlayService,
                    "Screen capture stopped.",
                    Toast.LENGTH_SHORT
                ).show()
                stopSelf()
            }
        }

        val (w, h, _) = captureManager.readCurrentDisplayMetrics()
        config = calibrationStore.load(w, h)

        rollerEngine = AutoRollerEngine(
            scope = serviceScope,
            captureManager = captureManager,
            ocrEngine = ocrEngine,
            onRollUpdate = { updateLiveStatus(it) },
            onMatchFound = { handleMatchFound(it) },
            onError = { msg ->
                panelBinding?.tvLiveStatus?.text = msg
                updateStartStopButton(false)
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundWithProjectionType()

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultCode == Activity.RESULT_OK && resultData != null) {
            val started = captureManager.start(resultCode, resultData)
            if (!started) {
                Toast.makeText(this, "Failed to start MediaProjection.", Toast.LENGTH_SHORT).show()
                stopSelf()
                return START_NOT_STICKY
            }
        }

        if (panelBinding == null) {
            attachFloatingPanel()
        }

        return START_NOT_STICKY
    }

    private fun startForegroundWithProjectionType() {
        val channelId = "rpg_auto_roller_channel"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            channelId,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        )
        nm.createNotificationChannel(channel)

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachFloatingPanel() {
        val themedContext = ContextThemeWrapper(this, R.style.Theme_RpgAutoRoller)
        val themedInflater = LayoutInflater.from(themedContext)
        val binding = OverlayPanelBinding.inflate(themedInflater)
        panelBinding = binding

        val (screenW, _, _) = captureManager.readCurrentDisplayMetrics()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (screenW - 820).coerceAtLeast(24)
            y = 48
        }
        panelParams = params

        // Populate 6 stat rows (STR, AGI, SPI, MND, RES, SPD)
        statRowBindings.clear()
        for (stat in StatType.ordered) {
            val row = ItemStatRowBinding.inflate(themedInflater, binding.statRowsContainer, true)
            row.tvStatName.text = stat.label
            row.tvStatName.setTextColor(stat.accentColor)
            enableOverlayInputFocus(row.etStatMin)
            statRowBindings[stat] = row
        }
        enableOverlayInputFocus(binding.etPointsMin)

        // Speed slider: 100ms to 2000ms in 25ms steps (max = 76, safe for 30+ FPS)
        binding.seekDelay.max = 76
        binding.seekDelay.progress = ((delayMs - 100L) / 25L).toInt()
        binding.tvDelayValue.text = "$delayMs ms"
        binding.seekDelay.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                delayMs = 100L + progress * 25L
                binding.tvDelayValue.text = "$delayMs ms"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        // Drag panel by header
        setupPanelDrag(binding.headerDragHandle, params, binding.root)

        // Drag & tap collapsed pill
        setupCollapsedPillDrag(binding.collapsedPill, params, binding.root)

        binding.btnCollapse.setOnClickListener {
            setPanelFocusable(false)
            binding.expandedPanel.visibility = View.GONE
            binding.collapsedPill.visibility = View.VISIBLE
        }

        binding.btnClose.setOnClickListener {
            stopSelf()
        }

        binding.btnAutoDetect.setOnClickListener {
            runAutoDetect()
        }

        binding.toggleManualAdjust.setOnCheckedChangeListener { _, isChecked ->
            setPanelFocusable(false)
            toggleManualCalibrationOverlays(isChecked)
        }

        binding.btnStartStop.setOnClickListener {
            setPanelFocusable(false)
            if (rollerEngine.isRunning) {
                rollerEngine.stop()
                updateStartStopButton(false)
                binding.tvLiveStatus.text = "Stopped by user."
            } else {
                if (manualAdjustVisible) {
                    binding.toggleManualAdjust.isChecked = false
                    toggleManualCalibrationOverlays(false)
                }
                startRolling()
            }
        }

        windowManager.addView(binding.root, params)
    }

    /**
     * Allows typing into EditTexts inside a SYSTEM_ALERT_WINDOW without blocking
     * the game's touch/back events when not actively editing.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun enableOverlayInputFocus(editText: EditText) {
        editText.setOnTouchListener { v, event ->
            if (event.action == MotionEvent.ACTION_DOWN) {
                setPanelFocusable(true)
                v.requestFocus()
            }
            false
        }
        editText.doAfterTextChanged {
            cachedCriteria = readCriteriaFromUi()
        }
    }

    private fun setPanelFocusable(focusable: Boolean) {
        val binding = panelBinding ?: return
        val params = panelParams ?: return
        val newFlags = if (focusable) {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        } else {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        if (newFlags != params.flags) {
            params.flags = newFlags
            windowManager.updateViewLayout(binding.root, params)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupPanelDrag(handle: View, params: WindowManager.LayoutParams, root: View) {
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f

        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    setPanelFocusable(false)
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - touchX).toInt()
                    params.y = initialY + (event.rawY - touchY).toInt()
                    windowManager.updateViewLayout(root, params)
                    true
                }
                else -> false
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupCollapsedPillDrag(pill: View, params: WindowManager.LayoutParams, root: View) {
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        pill.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > 8 || abs(dy) > 8) moved = true
                    params.x = initialX + dx
                    params.y = initialY + dy
                    windowManager.updateViewLayout(root, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        panelBinding?.collapsedPill?.visibility = View.GONE
                        panelBinding?.expandedPanel?.visibility = View.VISIBLE
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun runAutoDetect() {
        val binding = panelBinding ?: return
        if (rollerEngine.isRunning) {
            rollerEngine.stop()
            updateStartStopButton(false)
        }
        setPanelFocusable(false)

        serviceScope.launch {
            binding.tvLiveStatus.text = "Scanning screen..."
            val wasManual = manualAdjustVisible
            if (wasManual) toggleManualCalibrationOverlays(false)

            // Ensure VirtualDisplay matches current landscape dimensions BEFORE hiding panel
            captureManager.ensureOrientationMatches()

            // Hiding the panel triggers SurfaceFlinger to emit a fresh frame on the resized display
            binding.root.visibility = View.INVISIBLE
            delay(200L)

            val frame = withContext(Dispatchers.Default) {
                captureManager.captureFrame(waitTimeoutMs = 900L)
            }
            binding.root.visibility = View.VISIBLE

            if (frame == null) {
                val reason = captureManager.lastError ?: "no screen frame"
                binding.tvLiveStatus.text = "Auto-Detect failed: $reason"
                return@launch
            }

            val result = withContext(Dispatchers.Default) {
                try {
                    ocrEngine.autoDetectLayout(frame, config)
                } finally {
                    frame.recycle()
                }
            }

            config = result.config
            calibrationStore.save(config)

            val rndMsg = if (result.detectedRandomize) "RND OK" else "RND fallback"
            val ptsMsg = if (result.detectedPoints) "PTS OK" else "PTS fallback"
            binding.tvLiveStatus.text =
                "Detected ${result.detectedStats.size}/6, $rndMsg, $ptsMsg. Adjust if needed."

            // Automatically show calibration overlays so user can verify placement
            binding.toggleManualAdjust.isChecked = true
            toggleManualCalibrationOverlays(true)
        }
    }

    private fun toggleManualCalibrationOverlays(show: Boolean) {
        if (show == manualAdjustVisible) return
        manualAdjustVisible = show

        if (!show) {
            removeCalibrationOverlays()
            calibrationStore.save(config)
            runSinglePreviewRead()
            return
        }

        val targetSize = 110
        val tParams = WindowManager.LayoutParams(
            targetSize,
            targetSize,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            x = (config.randomizeTarget.x - targetSize / 2).coerceAtLeast(0)
            y = (config.randomizeTarget.y - targetSize / 2).coerceAtLeast(0)
        }

        val tView = DraggableTargetView(
            context = this,
            onMoved = { dx, dy ->
                tParams.x = (tParams.x + dx).coerceAtLeast(0)
                tParams.y = (tParams.y + dy).coerceAtLeast(0)
                windowManager.updateViewLayout(targetView, tParams)
                config = config.copy(
                    randomizeTarget = Point(
                        tParams.x + tParams.width / 2,
                        tParams.y + tParams.height / 2
                    )
                )
            },
            onMoveFinished = { calibrationStore.save(config) }
        )

        targetView = tView
        targetParams = tParams
        windowManager.addView(tView, tParams)

        // Add 6 draggable & resizable stat OCR boxes
        for (stat in StatType.ordered) {
            val rect = config.statBoxes[stat] ?: continue
            val bParams = WindowManager.LayoutParams(
                rect.width().coerceAtLeast(64),
                rect.height().coerceAtLeast(44),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
                x = rect.left
                y = rect.top
            }

            val boxView = ResizableScanBoxView(
                context = this,
                label = stat.label,
                accentColor = stat.accentColor,
                onMoved = { dx, dy ->
                    bParams.x = (bParams.x + dx).coerceAtLeast(0)
                    bParams.y = (bParams.y + dy).coerceAtLeast(0)
                    windowManager.updateViewLayout(scanBoxViews[stat], bParams)
                    config.statBoxes[stat] = Rect(
                        bParams.x,
                        bParams.y,
                        bParams.x + bParams.width,
                        bParams.y + bParams.height
                    )
                },
                onResized = { dw, dh ->
                    bParams.width = (bParams.width + dw).coerceIn(56, 480)
                    bParams.height = (bParams.height + dh).coerceIn(40, 220)
                    windowManager.updateViewLayout(scanBoxViews[stat], bParams)
                    config.statBoxes[stat] = Rect(
                        bParams.x,
                        bParams.y,
                        bParams.x + bParams.width,
                        bParams.y + bParams.height
                    )
                },
                onInteractionFinished = { calibrationStore.save(config) }
            )

            scanBoxViews[stat] = boxView
            scanBoxParams[stat] = bParams
            windowManager.addView(boxView, bParams)
        }

        // Add 7th draggable & resizable Points OCR box
        val pRect = config.pointsBox
        val pParams = WindowManager.LayoutParams(
            pRect.width().coerceAtLeast(64),
            pRect.height().coerceAtLeast(44),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            x = pRect.left
            y = pRect.top
        }

        val ptsView = ResizableScanBoxView(
            context = this,
            label = "PTS",
            accentColor = 0xFFF59E0B.toInt(),
            onMoved = { dx, dy ->
                pParams.x = (pParams.x + dx).coerceAtLeast(0)
                pParams.y = (pParams.y + dy).coerceAtLeast(0)
                windowManager.updateViewLayout(pointsBoxView, pParams)
                config = config.copy(
                    pointsBox = Rect(
                        pParams.x,
                        pParams.y,
                        pParams.x + pParams.width,
                        pParams.y + pParams.height
                    )
                )
            },
            onResized = { dw, dh ->
                pParams.width = (pParams.width + dw).coerceIn(56, 480)
                pParams.height = (pParams.height + dh).coerceIn(40, 220)
                windowManager.updateViewLayout(pointsBoxView, pParams)
                config = config.copy(
                    pointsBox = Rect(
                        pParams.x,
                        pParams.y,
                        pParams.x + pParams.width,
                        pParams.y + pParams.height
                    )
                )
            },
            onInteractionFinished = { calibrationStore.save(config) }
        )
        pointsBoxView = ptsView
        pointsBoxParams = pParams
        windowManager.addView(ptsView, pParams)
    }

    private fun runSinglePreviewRead() {
        val binding = panelBinding ?: return
        if (rollerEngine.isRunning) return
        serviceScope.launch {
            delay(120L)
            val frame = withContext(Dispatchers.Default) { captureManager.captureFrame() }
            if (frame == null) return@launch
            val (stats, pts) = withContext(Dispatchers.Default) {
                try {
                    val s = ocrEngine.readAllStats(frame, config.statBoxes)
                    val p = ocrEngine.readRegion(frame, config.pointsBox)
                    s to p
                } finally {
                    frame.recycle()
                }
            }
            updateLiveStatus(RollResult(0, stats, pts, false))
        }
    }

    private fun removeCalibrationOverlays() {
        targetView?.let { runCatching { windowManager.removeView(it) } }
        targetView = null
        targetParams = null

        scanBoxViews.values.forEach { view ->
            runCatching { windowManager.removeView(view) }
        }
        scanBoxViews.clear()
        scanBoxParams.clear()

        pointsBoxView?.let { runCatching { windowManager.removeView(it) } }
        pointsBoxView = null
        pointsBoxParams = null
    }

    private fun readCriteriaFromUi(): RollCriteria {
        val bounds = LinkedHashMap<StatType, StatBound>()
        for ((stat, row) in statRowBindings) {
            val min = row.etStatMin.text?.toString()?.trim()?.toIntOrNull()
            bounds[stat] = StatBound(min = min)
        }
        val pointsMin = panelBinding?.etPointsMin?.text?.toString()?.trim()?.toIntOrNull()
        return RollCriteria(statBounds = bounds, minTotalPoints = pointsMin)
    }

    private fun startRolling() {
        cachedCriteria = readCriteriaFromUi()
        updateStartStopButton(true)
        panelBinding?.tvLiveStatus?.text = "Starting auto-roll..."
        rollerEngine.start(
            configProvider = { config },
            criteriaProvider = { cachedCriteria },
            delayMsProvider = { delayMs }
        )
    }

    private fun updateLiveStatus(result: RollResult) {
        val binding = panelBinding ?: return
        for (stat in StatType.ordered) {
            val v = result.stats[stat]
            statRowBindings[stat]?.tvStatCurrent?.text = v?.toString() ?: "?"
        }
        binding.tvPointsCurrent.text = result.totalPoints?.toString() ?: "--"

        val summary = StatType.ordered.joinToString(" ") { s ->
            "${s.label}:${result.stats[s]?.toString() ?: "?"}"
        }
        val ptsText = result.totalPoints?.let { " | PTS:$it" } ?: ""
        binding.tvLiveStatus.text = "Roll #${result.rollCount}\n$summary$ptsText"
        binding.tvPillLabel.text = "#${result.rollCount}"
    }

    private fun handleMatchFound(result: RollResult) {
        updateStartStopButton(false)
        panelBinding?.apply {
            expandedPanel.visibility = View.VISIBLE
            collapsedPill.visibility = View.GONE
            tvLiveStatus.setTextColor(getColor(R.color.accent_green))
            val ptsText = result.totalPoints?.let { " (PTS: $it)" } ?: ""
            tvLiveStatus.text = "MATCH FOUND on Roll #${result.rollCount}!$ptsText"
        }
        alertUserOnMatch()
    }

    private fun updateStartStopButton(running: Boolean) {
        val binding = panelBinding ?: return
        if (running) {
            binding.btnStartStop.text = "STOP"
            binding.btnStartStop.setBackgroundResource(R.drawable.bg_btn_danger)
            binding.tvLiveStatus.setTextColor(getColor(R.color.text_secondary))
            binding.pillStatusDot.setBackgroundResource(R.drawable.bg_btn_danger)
        } else {
            binding.btnStartStop.text = "START"
            binding.btnStartStop.setBackgroundResource(R.drawable.bg_btn_primary)
            binding.pillStatusDot.setBackgroundResource(R.drawable.bg_btn_primary)
            binding.tvPillLabel.text = "Roller"
        }
    }

    private fun alertUserOnMatch() {
        // Vibrate pattern: 250ms on, 120ms off, 350ms on
        val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        vibrator?.vibrate(
            VibrationEffect.createWaveform(longArrayOf(0L, 250L, 120L, 350L), -1)
        )

        // Short acoustic beep
        runCatching {
            val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 85)
            tone.startTone(ToneGenerator.TONE_PROP_ACK, 300)
            serviceScope.launch {
                delay(400L)
                tone.release()
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        captureManager.ensureOrientationMatches()
    }

    override fun onDestroy() {
        rollerEngine.stop()
        removeCalibrationOverlays()
        panelBinding?.let { runCatching { windowManager.removeView(it.root) } }
        panelBinding = null
        captureManager.release()
        ocrEngine.close()
        serviceScope.cancel()
        isServiceRunning = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val ACTION_STOP = "com.rpgautoroller.ACTION_STOP"
        private const val NOTIFICATION_ID = 4102

        @Volatile
        var isServiceRunning: Boolean = false
            private set
    }
}
