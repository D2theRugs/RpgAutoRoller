package com.rpgautoroller.capture

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.WindowManager
import kotlinx.coroutines.delay

/**
 * Manages MediaProjection, VirtualDisplay, and ImageReader with a continuous
 * latest-frame cache so static screens (e.g. Auto-Detect) always return a valid
 * Bitmap and orientation changes (portrait -> landscape) resize cleanly on Android 14+.
 */
class ScreenCaptureManager(
    private val context: Context,
    private val onProjectionStopped: () -> Unit
) {
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private val frameLock = Any()
    private var latestBitmap: Bitmap? = null
    @Volatile
    private var frameSequence: Long = 0L

    var screenWidth: Int = 1920
        private set
    var screenHeight: Int = 1080
        private set

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            release()
            onProjectionStopped()
        }
    }

    fun start(resultCode: Int, data: Intent): Boolean {
        release()
        val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = manager.getMediaProjection(resultCode, data) ?: return false
        mediaProjection = projection

        captureThread = HandlerThread("ScreenCaptureThread").apply { start() }
        captureHandler = Handler(captureThread!!.looper)

        // Required on Android 14+ (API 34+) before calling createVirtualDisplay()
        projection.registerCallback(projectionCallback, captureHandler)

        val (w, h, densityDpi) = readCurrentDisplayMetrics()
        screenWidth = w
        screenHeight = h

        val reader = createImageReader(w, h)
        imageReader = reader

        virtualDisplay = projection.createVirtualDisplay(
            "RpgAutoRollerCapture",
            w,
            h,
            densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            captureHandler
        )
        return true
    }

    private fun createImageReader(w: Int, h: Int): ImageReader {
        return ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2).apply {
            setOnImageAvailableListener({ reader ->
                val image = try {
                    reader.acquireLatestImage()
                } catch (_: Exception) {
                    null
                } ?: return@setOnImageAvailableListener

                try {
                    val plane = image.planes[0]
                    val buffer = plane.buffer
                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    val rowPadding = rowStride - pixelStride * image.width

                    val fullWidth = image.width + rowPadding / pixelStride
                    val raw = Bitmap.createBitmap(fullWidth, image.height, Bitmap.Config.ARGB_8888)
                    raw.copyPixelsFromBuffer(buffer)

                    val clean = if (rowPadding == 0) {
                        raw
                    } else {
                        val cropped = Bitmap.createBitmap(raw, 0, 0, image.width, image.height)
                        raw.recycle()
                        cropped
                    }

                    synchronized(frameLock) {
                        latestBitmap?.recycle()
                        latestBitmap = clean
                        frameSequence++
                    }
                } catch (_: Exception) {
                    // Ignore transient surface resize frames
                } finally {
                    image.close()
                }
            }, captureHandler)
        }
    }

    /**
     * Resizes the existing VirtualDisplay in-place when the user rotates from
     * portrait setup into the landscape RPG (safe on Android 14/15 without
     * calling createVirtualDisplay() twice).
     */
    fun ensureOrientationMatches(): Boolean {
        val vd = virtualDisplay ?: return false
        val (w, h, densityDpi) = readCurrentDisplayMetrics()
        if (w == screenWidth && h == screenHeight) return false

        screenWidth = w
        screenHeight = h

        val oldReader = imageReader
        val newReader = createImageReader(w, h)
        imageReader = newReader

        vd.resize(w, h, densityDpi)
        vd.setSurface(newReader.surface)
        oldReader?.close()

        synchronized(frameLock) {
            latestBitmap?.recycle()
            latestBitmap = null
        }
        return true
    }

    fun currentFrameSequence(): Long = frameSequence

    /**
     * Returns a fresh copy of the latest captured frame (caller must recycle it).
     * If [minSequence] > 0, waits briefly for a newer frame (e.g. after tapping RANDOMIZE),
     * then falls back to the latest cached frame if the screen is static.
     */
    suspend fun captureFrame(minSequence: Long = 0L, waitTimeoutMs: Long = 450L): Bitmap? {
        val resized = ensureOrientationMatches()
        val targetSeq = if (resized) frameSequence + 1L else minSequence

        var waited = 0L
        while (waited < waitTimeoutMs) {
            synchronized(frameLock) {
                val bmp = latestBitmap
                if (bmp != null && !bmp.isRecycled && frameSequence >= targetSeq) {
                    return bmp.copy(Bitmap.Config.ARGB_8888, false)
                }
            }
            delay(30L)
            waited += 30L
        }

        // Fallback: return whatever latest cached frame we have (crucial for static screens)
        synchronized(frameLock) {
            val bmp = latestBitmap
            if (bmp != null && !bmp.isRecycled) {
                return bmp.copy(Bitmap.Config.ARGB_8888, false)
            }
        }
        return null
    }

    fun readCurrentDisplayMetrics(): Triple<Int, Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val densityDpi = context.resources.configuration.densityDpi
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            Triple(bounds.width(), bounds.height(), densityDpi)
        } else {
            @Suppress("DEPRECATION")
            val dm = android.util.DisplayMetrics().also { wm.defaultDisplay.getRealMetrics(it) }
            Triple(dm.widthPixels, dm.heightPixels, dm.densityDpi)
        }
    }

    fun release() {
        virtualDisplay?.release()
        virtualDisplay = null

        imageReader?.close()
        imageReader = null

        mediaProjection?.unregisterCallback(projectionCallback)
        mediaProjection?.stop()
        mediaProjection = null

        synchronized(frameLock) {
            latestBitmap?.recycle()
            latestBitmap = null
        }

        captureThread?.quitSafely()
        captureThread = null
        captureHandler = null
    }
}
