package com.netpulse.pro

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

class SparklineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var values: List<Long> = emptyList()
    private val linePath = Path()
    private val fillPath = Path()

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x1AFFFFFF
        strokeWidth = 1.2f
        style = Paint.Style.STROKE
    }

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        strokeWidth = 3.2f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.FILL
    }

    private val dropPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66FFFFFF
        strokeWidth = 2f
        style = Paint.Style.STROKE
    }

    fun setData(data: List<Long>) {
        values = data
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val padY = 12f
        val innerH = (h - padY * 2f).coerceAtLeast(10f)

        // Subtle horizontal glass reference lines
        canvas.drawLine(0f, padY, w, padY, gridPaint)
        canvas.drawLine(0f, padY + innerH / 2f, w, padY + innerH / 2f, gridPaint)
        canvas.drawLine(0f, h - padY, w, h - padY, gridPaint)

        if (values.isEmpty()) return

        val valid = values.filter { it >= 0L }
        val maxVal = ((valid.maxOrNull() ?: 100L).toFloat() * 1.2f).coerceAtLeast(60f)
        val minVal = ((valid.minOrNull() ?: 0L).toFloat() * 0.7f).coerceAtLeast(0f)
        val range = (maxVal - minVal).coerceAtLeast(25f)

        val stepX = if (values.size > 1) w / (values.size - 1).toFloat() else w
        linePath.reset()
        fillPath.reset()

        var started = false
        var lastX = 0f
        var lastY = h - padY
        var firstX = 0f

        for (i in values.indices) {
            val v = values[i]
            val x = i * stepX
            if (v < 0L) {
                canvas.drawLine(x, h - padY - 12f, x, h - padY, dropPaint)
                continue
            }
            val norm = ((v.toFloat() - minVal) / range).coerceIn(0f, 1f)
            val y = (h - padY) - norm * innerH
            if (!started) {
                linePath.moveTo(x, y)
                fillPath.moveTo(x, h - padY)
                fillPath.lineTo(x, y)
                firstX = x
                started = true
            } else {
                val midX = (lastX + x) * 0.5f
                linePath.cubicTo(midX, lastY, midX, y, x, y)
                fillPath.cubicTo(midX, lastY, midX, y, x, y)
            }
            lastX = x
            lastY = y
        }

        if (!started) return
        fillPath.lineTo(lastX, h - padY)
        fillPath.lineTo(firstX, h - padY)
        fillPath.close()

        fillPaint.shader = LinearGradient(
            0f, padY, 0f, h - padY,
            0x44FFFFFF, 0x00FFFFFF,
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(fillPath, fillPaint)
        canvas.drawPath(linePath, linePaint)
        canvas.drawCircle(lastX, lastY, 6f, dotPaint)
    }
}

class DataRingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var txRatio = 0.45f
    private val rect = RectF()

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x22FFFFFF
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val rxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x99FFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val txPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    fun setRatio(txBytes: Long, rxBytes: Long) {
        val total = (txBytes + rxBytes).coerceAtLeast(1L)
        txRatio = (txBytes.toFloat() / total.toFloat()).coerceIn(0.05f, 0.95f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val stroke = width * 0.065f
        trackPaint.strokeWidth = stroke
        rxPaint.strokeWidth = stroke
        txPaint.strokeWidth = stroke

        val pad = stroke + 6f
        rect.set(pad, pad, width - pad, height - pad)

        canvas.drawArc(rect, 0f, 360f, false, trackPaint)
        val txSweep = 360f * txRatio
        val rxSweep = 360f - txSweep - 8f
        canvas.drawArc(rect, -90f, (txSweep - 4f).coerceAtLeast(10f), false, txPaint)
        canvas.drawArc(rect, -90f + txSweep + 4f, rxSweep.coerceAtLeast(10f), false, rxPaint)
    }
}
