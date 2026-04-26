package com.example.polarh10streamer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

class RunTrendChartView(context: Context) : View(context) {
    private var minutes: List<MinuteMetrics> = emptyList()

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E5E7EB")
        strokeWidth = 1f
    }
    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#9CA3AF")
        strokeWidth = 1.5f
    }
    private val cadencePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#DC2626")
        strokeWidth = 4f
        style = Paint.Style.STROKE
    }
    private val intensityPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2563EB")
        strokeWidth = 4f
        style = Paint.Style.STROKE
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#374151")
        textSize = 28f
    }
    private val mutedTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#6B7280")
        textSize = 24f
    }

    fun setMinutes(minutes: List<MinuteMetrics>) {
        this.minutes = minutes
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.WHITE)

        val width = width.toFloat()
        val height = height.toFloat()
        if (width <= 0f || height <= 0f) return

        val paddingLeft = 22f
        val paddingRight = 18f
        val panelGap = 26f
        val titleHeight = 34f
        val panelHeight = (height - panelGap - titleHeight * 2f - 24f) / 2f
        val cadenceTop = titleHeight + 8f
        val cadenceBottom = cadenceTop + panelHeight
        val intensityTop = cadenceBottom + panelGap + titleHeight
        val intensityBottom = intensityTop + panelHeight
        val chartLeft = paddingLeft
        val chartRight = width - paddingRight

        canvas.drawText("Cadence", chartLeft, 28f, textPaint)
        canvas.drawText("RMS intensity", chartLeft, cadenceBottom + panelGap + 28f, textPaint)

        drawPanel(canvas, chartLeft, chartRight, cadenceTop, cadenceBottom)
        drawPanel(canvas, chartLeft, chartRight, intensityTop, intensityBottom)

        if (minutes.isEmpty()) {
            canvas.drawText("No run data yet", chartLeft + 8f, cadenceTop + 58f, mutedTextPaint)
            return
        }

        val cadenceValues = minutes.mapNotNull { it.cadenceSpm }
        val intensityValues = minutes.map { it.dynamicRmsG }

        if (cadenceValues.isNotEmpty()) {
            val cadenceRange = rangeFor(cadenceValues, minPadding = 10.0)
            drawLine(
                canvas = canvas,
                values = minutes.map { it.cadenceSpm },
                minValue = cadenceRange.first,
                maxValue = cadenceRange.second,
                top = cadenceTop,
                bottom = cadenceBottom,
                left = chartLeft,
                right = chartRight,
                paint = cadencePaint
            )
            canvas.drawText(
                "${cadenceRange.first.toInt()}-${cadenceRange.second.toInt()} spm",
                chartLeft + 6f,
                cadenceBottom - 8f,
                mutedTextPaint
            )
        }

        if (intensityValues.isNotEmpty()) {
            val intensityRange = rangeFor(intensityValues, minPadding = 0.05)
            drawLine(
                canvas = canvas,
                values = intensityValues.map { it },
                minValue = intensityRange.first,
                maxValue = intensityRange.second,
                top = intensityTop,
                bottom = intensityBottom,
                left = chartLeft,
                right = chartRight,
                paint = intensityPaint
            )
            canvas.drawText(
                String.format("%.2f-%.2f g", intensityRange.first, intensityRange.second),
                chartLeft + 6f,
                intensityBottom - 8f,
                mutedTextPaint
            )
        }

        canvas.drawText("min 1", chartLeft, height - 6f, mutedTextPaint)
        canvas.drawText("min ${minutes.size}", chartRight - 92f, height - 6f, mutedTextPaint)
    }

    private fun drawPanel(canvas: Canvas, left: Float, right: Float, top: Float, bottom: Float) {
        canvas.drawLine(left, bottom, right, bottom, axisPaint)
        canvas.drawLine(left, top, left, bottom, axisPaint)
        val rowHeight = (bottom - top) / 3f
        for (row in 1..2) {
            val y = top + row * rowHeight
            canvas.drawLine(left, y, right, y, gridPaint)
        }
    }

    private fun drawLine(
        canvas: Canvas,
        values: List<Double?>,
        minValue: Double,
        maxValue: Double,
        top: Float,
        bottom: Float,
        left: Float,
        right: Float,
        paint: Paint
    ) {
        if (values.isEmpty() || maxValue <= minValue) return
        val stepX = if (values.size > 1) (right - left) / (values.size - 1) else 0f
        var previousX: Float? = null
        var previousY: Float? = null

        values.forEachIndexed { index, value ->
            if (value == null) {
                previousX = null
                previousY = null
                return@forEachIndexed
            }
            val x = left + index * stepX
            val normalized = ((value - minValue) / (maxValue - minValue)).coerceIn(0.0, 1.0)
            val y = bottom - normalized.toFloat() * (bottom - top)
            val px = previousX
            val py = previousY
            if (px != null && py != null) {
                canvas.drawLine(px, py, x, y, paint)
            }
            val previousStyle = paint.style
            paint.style = Paint.Style.FILL
            canvas.drawCircle(x, y, 5.5f, paint)
            paint.style = previousStyle
            previousX = x
            previousY = y
        }
    }

    private fun rangeFor(values: List<Double>, minPadding: Double): Pair<Double, Double> {
        val rawMin = values.minOrNull() ?: 0.0
        val rawMax = values.maxOrNull() ?: 1.0
        val span = max(rawMax - rawMin, minPadding * 2.0)
        val padding = max(span * 0.15, minPadding)
        val minValue = floor((rawMin - padding) * 10.0) / 10.0
        val maxValue = ceil((rawMax + padding) * 10.0) / 10.0
        return min(minValue, rawMin) to max(maxValue, rawMax + minPadding)
    }
}
