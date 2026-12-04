package com.rpgautoroller.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View

/**
 * Circular draggable crosshair target used to position the RANDOMIZE tap point.
 */
class DraggableTargetView(
    context: Context,
    private val onMoved: (dx: Int, dy: Int) -> Unit,
    private val onMoveFinished: () -> Unit
) : View(context) {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x55EF4444
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFEF4444.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val crosshairPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 24f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private var lastRawX = 0f
    private var lastRawY = 0f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val radius = (minOf(width, height) / 2f) - 4f

        canvas.drawCircle(cx, cy, radius, fillPaint)
        canvas.drawCircle(cx, cy, radius, strokePaint)

        // Center crosshair
        canvas.drawLine(cx - 14f, cy, cx + 14f, cy, crosshairPaint)
        canvas.drawLine(cx, cy - 14f, cx, cy + 14f, crosshairPaint)
        canvas.drawText("RND", cx, cy - radius + 24f, labelPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastRawX = event.rawX
                lastRawY = event.rawY
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (event.rawX - lastRawX).toInt()
                val dy = (event.rawY - lastRawY).toInt()
                if (dx != 0 || dy != 0) {
                    lastRawX = event.rawX
                    lastRawY = event.rawY
                    onMoved(dx, dy)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                onMoveFinished()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
