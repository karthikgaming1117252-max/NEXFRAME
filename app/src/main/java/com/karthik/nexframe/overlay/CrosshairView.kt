package com.karthik.nexframe.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import kotlin.math.cos
import kotlin.math.sin

class CrosshairView(context: Context) : View(context) {

    var styleIndex: Int = 0
        set(value) {
            field = value.coerceIn(0, 21)
            invalidate()
        }

    var crosshairColor: Int = 0xFF06B6D4.toInt()
        set(value) {
            field = value
            paint.color = value
            invalidate()
        }

    var strokeWidthPx: Float = 4f
        set(value) {
            field = value
            paint.strokeWidth = value
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = crosshairColor
        strokeWidth = 4f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = crosshairColor
        style = Paint.Style.FILL
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val r = (minOf(width, height) * 0.38f).coerceAtLeast(8f)
        paint.color = crosshairColor
        fillPaint.color = crosshairColor

        when (styleIndex) {
            0 -> { // Classic Plus
                canvas.drawLine(cx - r, cy, cx + r, cy, paint)
                canvas.drawLine(cx, cy - r, cx, cy + r, paint)
            }
            1 -> { // Pro Split Cross + Gap
                val g = r * 0.32f
                canvas.drawLine(cx - r, cy, cx - g, cy, paint)
                canvas.drawLine(cx + g, cy, cx + r, cy, paint)
                canvas.drawLine(cx, cy - r, cx, cy - g, paint)
                canvas.drawLine(cx, cy + g, cx, cy + r, paint)
            }
            2 -> { // Split Cross + Center Dot
                val g = r * 0.32f
                canvas.drawLine(cx - r, cy, cx - g, cy, paint)
                canvas.drawLine(cx + g, cy, cx + r, cy, paint)
                canvas.drawLine(cx, cy - r, cx, cy - g, paint)
                canvas.drawLine(cx, cy + g, cx, cy + r, paint)
                canvas.drawCircle(cx, cy, strokeWidthPx * 0.85f, fillPaint)
            }
            3 -> { // Precision Dot
                canvas.drawCircle(cx, cy, strokeWidthPx * 1.15f, fillPaint)
            }
            4 -> { // Ring + Dot
                canvas.drawCircle(cx, cy, r * 0.65f, paint)
                canvas.drawCircle(cx, cy, strokeWidthPx * 0.8f, fillPaint)
            }
            5 -> { // Double Ring
                canvas.drawCircle(cx, cy, r * 0.85f, paint)
                canvas.drawCircle(cx, cy, r * 0.4f, paint)
            }
            6 -> { // Tactical X
                val d = r * 0.72f
                canvas.drawLine(cx - d, cy - d, cx + d, cy + d, paint)
                canvas.drawLine(cx + d, cy - d, cx - d, cy + d, paint)
            }
            7 -> { // Split X + Dot
                val d = r * 0.75f
                val g = r * 0.25f
                canvas.drawLine(cx - d, cy - d, cx - g, cy - g, paint)
                canvas.drawLine(cx + g, cy + g, cx + d, cy + d, paint)
                canvas.drawLine(cx + d, cy - d, cx + g, cy - g, paint)
                canvas.drawLine(cx - g, cy + g, cx - d, cy + d, paint)
                canvas.drawCircle(cx, cy, strokeWidthPx * 0.75f, fillPaint)
            }
            8 -> { // Chevron Up
                canvas.drawLine(cx - r * 0.7f, cy + r * 0.4f, cx, cy - r * 0.4f, paint)
                canvas.drawLine(cx, cy - r * 0.4f, cx + r * 0.7f, cy + r * 0.4f, paint)
            }
            9 -> { // T-Cross (CS/Valorant style)
                val g = r * 0.3f
                canvas.drawLine(cx - r, cy, cx - g, cy, paint)
                canvas.drawLine(cx + g, cy, cx + r, cy, paint)
                canvas.drawLine(cx, cy + g, cx, cy + r, paint)
            }
            10 -> { // Box Brackets
                val b = r * 0.7f
                val l = r * 0.35f
                canvas.drawLine(cx - b, cy - b, cx - b + l, cy - b, paint)
                canvas.drawLine(cx - b, cy - b, cx - b, cy - b + l, paint)
                canvas.drawLine(cx + b, cy - b, cx + b - l, cy - b, paint)
                canvas.drawLine(cx + b, cy - b, cx + b, cy - b + l, paint)
                canvas.drawLine(cx - b, cy + b, cx - b + l, cy + b, paint)
                canvas.drawLine(cx - b, cy + b, cx - b, cy + b - l, paint)
                canvas.drawLine(cx + b, cy + b, cx + b - l, cy + b, paint)
                canvas.drawLine(cx + b, cy + b, cx + b, cy + b - l, paint)
            }
            11 -> { // Brackets + Dot
                val b = r * 0.75f
                val l = r * 0.32f
                canvas.drawLine(cx - b, cy - b, cx - b + l, cy - b, paint)
                canvas.drawLine(cx - b, cy - b, cx - b, cy - b + l, paint)
                canvas.drawLine(cx + b, cy - b, cx + b - l, cy - b, paint)
                canvas.drawLine(cx + b, cy - b, cx + b, cy - b + l, paint)
                canvas.drawLine(cx - b, cy + b, cx - b + l, cy + b, paint)
                canvas.drawLine(cx - b, cy + b, cx - b, cy + b - l, paint)
                canvas.drawLine(cx + b, cy + b, cx + b - l, cy + b, paint)
                canvas.drawLine(cx + b, cy + b, cx + b, cy + b - l, paint)
                canvas.drawCircle(cx, cy, strokeWidthPx * 0.8f, fillPaint)
            }
            12 -> { // Sniper Mil-Dot
                canvas.drawLine(cx - r, cy, cx + r, cy, paint)
                canvas.drawLine(cx, cy - r, cx, cy + r, paint)
                for (m in listOf(-0.6f, -0.3f, 0.3f, 0.6f)) {
                    canvas.drawCircle(cx + r * m, cy, strokeWidthPx * 0.6f, fillPaint)
                    canvas.drawCircle(cx, cy + r * m, strokeWidthPx * 0.6f, fillPaint)
                }
            }
            13 -> { // Diamond
                canvas.drawLine(cx, cy - r * 0.75f, cx + r * 0.75f, cy, paint)
                canvas.drawLine(cx + r * 0.75f, cy, cx, cy + r * 0.75f, paint)
                canvas.drawLine(cx, cy + r * 0.75f, cx - r * 0.75f, cy, paint)
                canvas.drawLine(cx - r * 0.75f, cy, cx, cy - r * 0.75f, paint)
            }
            14 -> { // Diamond + Dot
                canvas.drawLine(cx, cy - r * 0.75f, cx + r * 0.75f, cy, paint)
                canvas.drawLine(cx + r * 0.75f, cy, cx, cy + r * 0.75f, paint)
                canvas.drawLine(cx, cy + r * 0.75f, cx - r * 0.75f, cy, paint)
                canvas.drawLine(cx - r * 0.75f, cy, cx, cy - r * 0.75f, paint)
                canvas.drawCircle(cx, cy, strokeWidthPx * 0.75f, fillPaint)
            }
            15 -> { // Tri-Star (3-way 120 deg)
                for (deg in listOf(-90.0, 30.0, 150.0)) {
                    val rad = Math.toRadians(deg)
                    val x1 = cx + (r * 0.25f * cos(rad)).toFloat()
                    val y1 = cy + (r * 0.25f * sin(rad)).toFloat()
                    val x2 = cx + (r * 0.9f * cos(rad)).toFloat()
                    val y2 = cy + (r * 0.9f * sin(rad)).toFloat()
                    canvas.drawLine(x1, y1, x2, y2, paint)
                }
            }
            16 -> { // Shotgun Spread Circle + 4 Ticks
                canvas.drawCircle(cx, cy, r * 0.7f, paint)
                canvas.drawLine(cx - r, cy, cx - r * 0.55f, cy, paint)
                canvas.drawLine(cx + r * 0.55f, cy, cx + r, cy, paint)
                canvas.drawLine(cx, cy - r, cx, cy - r * 0.55f, paint)
                canvas.drawLine(cx, cy + r * 0.55f, cx, cy + r, paint)
            }
            17 -> { // Side Arcs
                canvas.drawArc(cx - r * 0.75f, cy - r * 0.75f, cx + r * 0.75f, cy + r * 0.75f, -45f, 90f, false, paint)
                canvas.drawArc(cx - r * 0.75f, cy - r * 0.75f, cx + r * 0.75f, cy + r * 0.75f, 135f, 90f, false, paint)
                canvas.drawCircle(cx, cy, strokeWidthPx * 0.8f, fillPaint)
            }
            18 -> { // Predator Triangle
                val h = r * 0.75f
                canvas.drawCircle(cx, cy - h * 0.55f, strokeWidthPx * 0.9f, fillPaint)
                canvas.drawCircle(cx - h * 0.55f, cy + h * 0.45f, strokeWidthPx * 0.9f, fillPaint)
                canvas.drawCircle(cx + h * 0.55f, cy + h * 0.45f, strokeWidthPx * 0.9f, fillPaint)
            }
            19 -> { // Rangefinder Cross
                val g = r * 0.25f
                canvas.drawLine(cx - r, cy, cx - g, cy, paint)
                canvas.drawLine(cx + g, cy, cx + r, cy, paint)
                canvas.drawLine(cx, cy - r, cx, cy - g, paint)
                canvas.drawLine(cx, cy + g, cx, cy + r, paint)
                canvas.drawLine(cx - r * 0.45f, cy + r * 0.55f, cx + r * 0.45f, cy + r * 0.55f, paint)
            }
            20 -> { // Hollow Square + Cross
                val s = r * 0.45f
                canvas.drawRect(cx - s, cy - s, cx + s, cy + s, paint)
                canvas.drawLine(cx - r, cy, cx - s, cy, paint)
                canvas.drawLine(cx + s, cy, cx + r, cy, paint)
                canvas.drawLine(cx, cy - r, cx, cy - s, paint)
                canvas.drawLine(cx, cy + s, cx, cy + r, paint)
            }
            else -> { // 21: Octagon Pro
                for (i in 0 until 8) {
                    val rad = Math.toRadians(i * 45.0)
                    val x1 = cx + (r * 0.38f * cos(rad)).toFloat()
                    val y1 = cy + (r * 0.38f * sin(rad)).toFloat()
                    val x2 = cx + (r * 0.85f * cos(rad)).toFloat()
                    val y2 = cy + (r * 0.85f * sin(rad)).toFloat()
                    canvas.drawLine(x1, y1, x2, y2, paint)
                }
                canvas.drawCircle(cx, cy, strokeWidthPx * 0.7f, fillPaint)
            }
        }
    }
}
