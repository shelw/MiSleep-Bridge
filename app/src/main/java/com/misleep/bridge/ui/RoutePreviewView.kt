package com.misleep.bridge.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import com.misleep.bridge.data.local.LocalRoutePoint
import kotlin.math.max
import kotlin.math.min

/**
 * Dependency-free route preview used before an AMap key is configured.
 * It draws the real decoded coordinates in a local metric bounding box and
 * never changes the stored route. AMap rendering can later replace this view
 * without touching calibration or raw data.
 */
class RoutePreviewView(context: Context) : View(context) {
    private var points: List<LocalRoutePoint> = emptyList()
    private var progress = 1f
    private var animator: ValueAnimator? = null
    private val pathPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF6750A4.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 5f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x22807B8A
        strokeWidth = 1f
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF79747E.toInt()
        textSize = 11f * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
    }
    private val startPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2E7D32.toInt() }
    private val endPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFB3261E.toInt() }

    fun setPoints(newPoints: List<LocalRoutePoint>, animate: Boolean = true) {
        points = newPoints
        animator?.cancel()
        progress = if (animate && !Motion.reducedMotion(context)) 0f else 1f
        invalidate()
        if (progress == 0f) {
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 900L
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
        if (points.size < 2) {
            canvas.drawText("暂无 GPS 轨迹", width / 2f, height / 2f, labelPaint)
            return
        }
        val margin = 22f * resources.displayMetrics.density
        val left = margin
        val right = width - margin
        val top = margin
        val bottom = height - margin
        val minLat = points.minOf { it.latitude }
        val maxLat = points.maxOf { it.latitude }
        val minLon = points.minOf { it.longitude }
        val maxLon = points.maxOf { it.longitude }
        val latSpan = max(maxLat - minLat, 1e-6)
        val lonSpan = max(maxLon - minLon, 1e-6)
        for (i in 0..2) {
            val y = top + (bottom - top) * i / 2f
            canvas.drawLine(left, y, right, y, gridPaint)
        }
        val path = Path()
        val count = min(points.size, max(2, (points.size * progress).toInt()))
        points.take(count).forEachIndexed { index, point ->
            val x = left + ((point.longitude - minLon) / lonSpan).toFloat() * (right - left)
            val y = bottom - ((point.latitude - minLat) / latSpan).toFloat() * (bottom - top)
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        canvas.drawPath(path, pathPaint)
        val first = points.first()
        val last = points.take(count).last()
        fun screen(p: LocalRoutePoint): Pair<Float, Float> {
            val x = left + ((p.longitude - minLon) / lonSpan).toFloat() * (right - left)
            val y = bottom - ((p.latitude - minLat) / latSpan).toFloat() * (bottom - top)
            return x to y
        }
        val (sx, sy) = screen(first)
        val (ex, ey) = screen(last)
        canvas.drawCircle(sx, sy, 6f, startPaint)
        canvas.drawCircle(ex, ey, 6f, endPaint)
        canvas.drawText("起", sx, sy - 10f, labelPaint)
        canvas.drawText("终", ex, ey - 10f, labelPaint)
    }
}
