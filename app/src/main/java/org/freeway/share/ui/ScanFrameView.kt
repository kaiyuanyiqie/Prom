package org.freeway.share.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/** Dimmed overlay with a clear rounded window in the middle for scanning. */
class ScanFrameView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val dimPaint = Paint().apply { color = 0xB3000000.toInt() }
    private val clearPaint = Paint().apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }
    private val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF2DD4BF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 5f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
    }

    fun frameRect(): RectF {
        val size = minOf(width, height) * 0.68f
        val left = (width - size) / 2f
        val top = (height - size) / 2f - 40f * resources.displayMetrics.density
        return RectF(left, top, left + size, top + size)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val layer = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
        val frame = frameRect()
        val radius = 24f * resources.displayMetrics.density
        canvas.drawRoundRect(frame, radius, radius, clearPaint)
        canvas.restoreToCount(layer)

        // Corner accents
        val len = 26f * resources.displayMetrics.density
        val f = frameRect()
        canvas.drawLine(f.left, f.top + len, f.left, f.top, cornerPaint)
        canvas.drawLine(f.left, f.top, f.left + len, f.top, cornerPaint)
        canvas.drawLine(f.right - len, f.top, f.right, f.top, cornerPaint)
        canvas.drawLine(f.right, f.top, f.right, f.top + len, cornerPaint)
        canvas.drawLine(f.right, f.bottom - len, f.right, f.bottom, cornerPaint)
        canvas.drawLine(f.right, f.bottom, f.right - len, f.bottom, cornerPaint)
        canvas.drawLine(f.left + len, f.bottom, f.left, f.bottom, cornerPaint)
        canvas.drawLine(f.left, f.bottom, f.left, f.bottom - len, cornerPaint)
        canvas.drawColor(Color.TRANSPARENT)
    }
}
