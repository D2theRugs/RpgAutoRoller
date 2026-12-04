package com.rpgautoroller.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import com.rpgautoroller.model.StatType

/**
 * Draggable and resizable translucent OCR scan box overlay labeled with its stat
 * (STR, AGI, SPI, MND, RES, or SPD). Drag the body to move; drag the bottom-right
 * corner handle to resize.
 */
class ResizableScanBoxView(
    context: Context,
    val stat: StatType,
    private val onMoved: (dx: Int, dy: Int) -> Unit,
    private val onResized: (dw: Int, dh: Int) -> Unit,
    private val onInteractionFinished: () -> Unit
) : View(context) {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = (stat.accentColor and 0x00FFFFFF) or 0x2E000000
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = stat.accentColor
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = stat.accentColor
        style = Paint.Style.FILL
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 22f
        isFakeBoldText = true
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    private var lastRawX = 0f
    private var lastRawY = 0f
    private var isResizing = false

    private val handleTouchSize = 36f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()

        canvas.drawRect(2f, 2f, w - 2f, h - 2f, fillPaint)
        canvas.drawRect(2f, 2f, w - 2f, h - 2f, borderPaint)

        // Top-left stat badge
        val badgeW = badgeTextPaint.measureText(stat.label) + 12f
        canvas.drawRect(2f, 2f, badgeW, 28f, badgeBgPaint)
        canvas.drawText(stat.label, 8f, 22f, badgeTextPaint)

        // Bottom-right resize handle indicator
        val handleVisual = 16f
        canvas.drawRect(w - handleVisual, h - handleVisual, w - 2f, h - 2f, handlePaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastRawX = event.rawX
                lastRawY = event.rawY
                isResizing = event.x >= (width - handleTouchSize) &&
                    event.y >= (height - handleTouchSize)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (event.rawX - lastRawX).toInt()
                val dy = (event.rawY - lastRawY).toInt()
                if (dx != 0 || dy != 0) {
                    lastRawX = event.rawX
                    lastRawY = event.rawY
                    if (isResizing) {
                        onResized(dx, dy)
                    } else {
                        onMoved(dx, dy)
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isResizing = false
                onInteractionFinished()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
