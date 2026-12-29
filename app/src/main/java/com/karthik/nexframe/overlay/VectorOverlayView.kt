package com.karthik.nexframe.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import com.karthik.nexframe.engine.FramePresentationBus

/**
 * Ghosting Test Mode overlay: draws real-time optical flow motion vector arrows
 * over the screen when enabled, so users can visually inspect motion tracking.
 */
class VectorOverlayView(context: Context) : View(context) {

    private val vecScratch = ShortArray(4096 * 3)
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCC06B6D4.toInt()
        strokeWidth = 3f
        strokeCap = Paint.Cap.ROUND
    }
    private val occludePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCCF59E0B.toInt()
        style = Paint.Style.FILL
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val (count, cols, rows) = FramePresentationBus.readVectors(vecScratch)
        if (count <= 0 || cols <= 0 || rows <= 0) return

        val cellW = width.toFloat() / cols.toFloat()
        val cellH = height.toFloat() / rows.toFloat()

        // Step by 3 blocks so arrows stay clean and readable
        for (by in 1 until rows step 3) {
            for (bx in 1 until cols step 3) {
                val idx = by * cols + bx
                if (idx >= count) continue
                val dx = vecScratch[idx * 3 + 0].toFloat()
                val dy = vecScratch[idx * 3 + 1].toFloat()
                val conf = vecScratch[idx * 3 + 2].toInt()

                val cx = (bx + 0.5f) * cellW
                val cy = (by + 0.5f) * cellH

                if (conf == 0) {
                    canvas.drawCircle(cx, cy, 4f, occludePaint)
                } else if (kotlin.math.abs(dx) + kotlin.math.abs(dy) >= 2f) {
                    val scale = 2.0f
                    canvas.drawLine(cx, cy, cx + dx * scale, cy + dy * scale, arrowPaint)
                    canvas.drawCircle(cx + dx * scale, cy + dy * scale, 2.5f, arrowPaint)
                }
            }
        }
    }
}
