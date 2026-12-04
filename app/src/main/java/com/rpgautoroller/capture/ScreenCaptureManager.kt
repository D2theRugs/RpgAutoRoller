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
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import kotlinx.coroutines.delay

/**
 * Manages MediaProjection, VirtualDisplay, and ImageReader with a continuous
 * latest-frame cache. Uses DisplayManager's DEFAULT_DISPLAY so orientation and
 * pixel dimensions are always accurate from a background Service context.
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
    private var reusableTightBuffer: java.nio.ByteBuffer? = null
    private var reusableRowBuf: ByteArray? = null

    private val frameLock = Any()
    private var latestBitmap: Bitmap? = null
    @Volatile
    private var frameSequence: Long = 0L
    @Volatile
    var lastError: String? = null
        private set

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
        lastError = null
        val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = manager.getMediaProjection(resultCode, data) ?: run {
            lastError = "getMediaProjection returned null"
            return false
        }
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
                } catch (e: Exception) {
                    lastError = "acquireLatestImage: ${e.message}"
                    null
                } ?: return@setOnImageAvailableListener

                try {
                    val plane = image.planes[0]
                    val buffer = plane.buffer.apply { rewind() }
                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    val width = image.width
                    val height = image.height
                    val rowBytes = width * pixelStride

                    val clean = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    if (rowStride == rowBytes) {
                        clean.copyPixelsFromBuffer(buffer)
                    } else {
                        val needed = rowBytes * height
                        val tight = reusableTightBuffer?.takeIf { it.capacity() == needed }
                            ?: java.nio.ByteBuffer.allocate(needed).also { reusableTightBuffer = it }
                        val rowBuf = reusableRowBuf?.takeIf { it.size == rowBytes }
                            ?: ByteArray(rowBytes).also { reusableRowBuf = it }
                        tight.clear()
                        for (row in 0 until height) {
                            buffer.position(row * rowStride)
                            buffer.get(rowBuf, 0, rowBytes)
                            tight.put(rowBuf)
                        }
                        tight.rewind()
                        clean.copyPixelsFromBuffer(tight)
                    }

                    synchronized(frameLock) {
                        latestBitmap?.recycle()
                        latestBitmap = clean
                        frameSequence++
                        lastError = null
                    }
                } catch (e: Exception) {
                    lastError = "frame copy: ${e.message}"
                } finally {
                    image.close()
                }
            }, captureHandler)
        }
    }

    /**
     * Resizes the existing VirtualDisplay in-place when the device rotates
     * (e.g. portrait setup -> landscape RPG). Returns true if a resize occurred.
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
     */
    suspend fun captureFrame(minSequence: Long = 0L, waitTimeoutMs: Long = 600L): Bitmap? {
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

        synchronized(frameLock) {
            val bmp = latestBitmap
            if (bmp != null && !bmp.isRecycled) {
                return bmp.copy(Bitmap.Config.ARGB_8888, false)
            }
        }
        return null
    }

    fun readCurrentDisplayMetrics(): Triple<Int, Int, Int> {
        val dmService = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val display = dmService.getDisplay(Display.DEFAULT_DISPLAY)
        val densityDpi = context.resources.configuration.densityDpi

        if (display != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val displayCtx = context.createDisplayContext(display)
                val wm = displayCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                val bounds = wm.currentWindowMetrics.bounds
                return Triple(bounds.width(), bounds.height(), densityDpi)
            } else {
                @Suppress("DEPRECATION")
                val metrics = DisplayMetrics().also { display.getRealMetrics(it) }
                return Triple(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
            }
        }

        val resDm = context.resources.displayMetrics
        return Triple(resDm.widthPixels, resDm.heightPixels, resDm.densityDpi)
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
