package com.misleep.bridge.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.TypedValue
import android.view.View
import android.view.animation.DecelerateInterpolator

data class HealthChartPoint(
    val label: String,
    val value: Double?,
    val display: String = ""
)

private fun Context.spToPx(sp: Float): Float =
    TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP,
        sp,
        resources.displayMetrics
    )

private fun View.dpi(value: Float): Float = value * resources.displayMetrics.density

private fun View.dpi(value: Int): Float = dpi(value.toFloat())

/**
 * Dependency-free seven-point / hourly bar chart. Values with null are drawn
 * as an empty slot, never converted to zero.
 */
class HealthBarChartView(
    context: Context,
    private val points: List<HealthChartPoint>,
    private val barColor: Int,
    private val trackColor: Int,
    private val labelColor: Int,
    private val showValueLabels: Boolean = true,
    private val labelEvery: Int = 1
) : View(context) {

    private var progress = 1f
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = barColor
        style = Paint.Style.FILL
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = trackColor
        style = Paint.Style.FILL
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = labelColor
        textAlign = Paint.Align.CENTER
        textSize = context.spToPx(10f)
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = labelColor
        textAlign = Paint.Align.CENTER
        textSize = context.spToPx(10f)
    }

    init {
        contentDescription = buildDescription(points, "柱状图")
        if (!Motion.reducedMotion(context)) {
            progress = 0f
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 520L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    progress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (points.isEmpty()) {
            canvas.drawText("暂无数据", width / 2f, height / 2f, labelPaint)
            return
        }
        val left = dpi(8).toFloat()
        val right = width - dpi(8).toFloat()
        val top = dpi(20).toFloat()
        val bottom = height - dpi(20).toFloat()
        val chartHeight = (bottom - top).coerceAtLeast(1f)
        val slot = (right - left) / points.size
        val barWidth = (slot * 0.56f).coerceAtLeast(dpi(4).toFloat())
        val maxValue = points.mapNotNull { it.value }.maxOrNull()?.takeIf { it > 0.0 } ?: 1.0
        val baseline = bottom

        for (i in 0..2) {
            val y = bottom - chartHeight * (i / 2f)
            canvas.drawRect(left, y, right, y + 1f, trackPaint)
        }

        points.forEachIndexed { index, point ->
            val centerX = left + slot * (index + 0.5f)
            val barLeft = centerX - barWidth / 2f
            val barRight = centerX + barWidth / 2f
            val value = point.value
            if (value != null) {
                val barHeight = (value.coerceAtLeast(0.0) / maxValue * chartHeight).toFloat() * progress
                val barTop = baseline - barHeight
                canvas.drawRoundRect(
                    RectF(barLeft, barTop, barRight, baseline),
                    dpi(5).toFloat(),
                    dpi(5).toFloat(),
                    barPaint
                )
                if (showValueLabels && points.size <= 12) {
                    val label = point.display.ifBlank {
                        if (value == Math.rint(value)) value.toLong().toString()
                        else String.format(java.util.Locale.US, "%.1f", value)
                    }
                    canvas.drawText(label, centerX, barTop - dpi(5), valuePaint)
                }
            }
            if (index % labelEvery == 0) {
                canvas.drawText(point.label, centerX, height - dpi(5), labelPaint)
            }
        }
    }
}

/**
 * Dependency-free line chart. Null values break the line instead of filling a
 * zero, so missing measurements remain visibly missing.
 */
class HealthLineChartView(
    context: Context,
    private val points: List<HealthChartPoint>,
    private val lineColor: Int,
    private val gridColor: Int,
    private val labelColor: Int,
    private val valueUnit: String = "",
    private val labelEvery: Int = 1
) : View(context) {

    private var progress = 1f
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = lineColor
        style = Paint.Style.STROKE
        strokeWidth = dpi(2.5f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = withAlpha(lineColor, 0x22)
        style = Paint.Style.FILL
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = lineColor
        style = Paint.Style.FILL
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = withAlpha(gridColor, 0x66)
        strokeWidth = dpi(1).toFloat()
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = labelColor
        textAlign = Paint.Align.CENTER
        textSize = context.spToPx(10f)
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = labelColor
        textAlign = Paint.Align.CENTER
        textSize = context.spToPx(9.5f)
    }

    init {
        contentDescription = buildDescription(points, "趋势图")
        if (!Motion.reducedMotion(context)) {
            progress = 0f
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 680L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    progress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val values = points.mapNotNull { it.value }
        if (values.isEmpty()) {
            canvas.drawText("暂无数据", width / 2f, height / 2f, labelPaint)
            return
        }
        val left = dpi(10).toFloat()
        val right = width - dpi(10).toFloat()
        val top = dpi(24).toFloat()
        val bottom = height - dpi(22).toFloat()
        val chartWidth = (right - left).coerceAtLeast(1f)
        val chartHeight = (bottom - top).coerceAtLeast(1f)
        val min = values.min()
        val max = values.max()
        val span = (max - min).takeIf { it > 0.0001 } ?: 1.0
        val low = min - span * 0.12
        val high = max + span * 0.12
        val step = if (points.size <= 1) chartWidth else chartWidth / (points.size - 1)

        for (i in 0..2) {
            val y = bottom - chartHeight * (i / 2f)
            canvas.drawLine(left, y, right, y, gridPaint)
        }

        canvas.save()
        canvas.clipRect(left, 0f, left + chartWidth * progress, height.toFloat())
        val path = Path()
        val fill = Path()
        var started = false
        var firstIndex = -1
        var lastIndex = -1
        points.forEachIndexed { index, point ->
            val v = point.value
            if (v == null) {
                started = false
                return@forEachIndexed
            }
            val x = left + step * index
            val ratio = ((v - low) / (high - low)).toFloat().coerceIn(0f, 1f)
            val y = bottom - chartHeight * ratio
            if (!started) {
                path.moveTo(x, y)
                fill.moveTo(x, bottom)
                fill.lineTo(x, y)
                started = true
                firstIndex = index
            } else {
                path.lineTo(x, y)
                fill.lineTo(x, y)
            }
            lastIndex = index
        }
        if (lastIndex >= firstIndex && firstIndex >= 0) {
            val firstX = left + step * firstIndex
            val lastX = left + step * lastIndex
            fill.lineTo(lastX, bottom)
            fill.lineTo(firstX, bottom)
            fill.close()
            canvas.drawPath(fill, fillPaint)
        }
        canvas.drawPath(path, linePaint)

        points.forEachIndexed { index, point ->
            val v = point.value ?: return@forEachIndexed
            val x = left + step * index
            val ratio = ((v - low) / (high - low)).toFloat().coerceIn(0f, 1f)
            val y = bottom - chartHeight * ratio
            canvas.drawCircle(x, y, dpi(3).toFloat(), dotPaint)
            if (points.size <= 8) {
                val text = point.display.ifBlank { formatValue(v) + valueUnit }
                canvas.drawText(text, x, (y - dpi(8)).coerceAtLeast(dpi(10).toFloat()), valuePaint)
            }
            if (index % labelEvery == 0) {
                canvas.drawText(point.label, x, height - dpi(5), labelPaint)
            }
        }
        canvas.restore()
    }

    private fun formatValue(value: Double): String =
        if (value == Math.rint(value)) value.toLong().toString()
        else String.format(java.util.Locale.US, "%.1f", value)
}

private fun buildDescription(points: List<HealthChartPoint>, kind: String): String {
    if (points.isEmpty()) return "$kind，暂无数据"
    return kind + "：" + points.joinToString("，") { point ->
        if (point.value == null) "${point.label}无数据"
        else "${point.label} ${point.display.ifBlank { point.value.toString() }}"
    }
}
