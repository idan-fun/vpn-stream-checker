package com.streamchecker.vpn.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import java.util.Locale
import kotlin.math.max

/**
 * Custom dark-theme graphical chart plotting Latency (ms), Download Speed (Mbps / kbps),
 * and Server Load (%) side-by-side for working VPN locations. Designed for effortless legibility
 * on Google TV, tablets, and phones.
 */
class WorkingMetricsGraphView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var rows: List<WorkingComparisonRow> = emptyList()
    private var maxVisibleRows: Int = 6

    private val density = resources.displayMetrics.density
    private val bgRect = RectF()
    private val barRect = RectF()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0D1620")
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#243546")
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#182635")
        style = Paint.Style.STROKE
        strokeWidth = 0.8f * density
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#182431")
        style = Paint.Style.FILL
    }
    private val speedBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#22D3EE")
        style = Paint.Style.FILL
    }
    private val latencyFastPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#34D399")
        style = Paint.Style.FILL
    }
    private val latencyMedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FBBF24")
        style = Paint.Style.FILL
    }
    private val latencySlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FB7185")
        style = Paint.Style.FILL
    }
    private val loadLowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#A78BFA")
        style = Paint.Style.FILL
    }
    private val loadMedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F59E0B")
        style = Paint.Style.FILL
    }
    private val loadHighPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F85149")
        style = Paint.Style.FILL
    }

    private val legendDotLatencyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#34D399")
        style = Paint.Style.FILL
    }
    private val legendDotSpeedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#22D3EE")
        style = Paint.Style.FILL
    }
    private val legendDotLoadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#A78BFA")
        style = Paint.Style.FILL
    }
    private val legendTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#9FB0C2")
        textSize = 9.5f * density
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F0F6FC")
        textSize = 11f * density
        isFakeBoldText = true
    }
    private val valueLatencyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#A7F3D0")
        textSize = 9f * density
        isFakeBoldText = true
    }
    private val valueSpeedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#A5F3FC")
        textSize = 9f * density
        isFakeBoldText = true
    }
    private val valueLoadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#DDD6FE")
        textSize = 9f * density
        isFakeBoldText = true
    }
    private val emptyTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#8B949E")
        textSize = 11.5f * density
        textAlign = Paint.Align.CENTER
    }

    fun setData(newRows: List<WorkingComparisonRow>, maxRows: Int = 6) {
        rows = newRows.take(maxRows)
        maxVisibleRows = maxRows
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val desiredHeight = if (rows.isEmpty()) {
            (92f * density).toInt()
        } else {
            val headerH = 26f * density
            val rowH = 44f * density
            val padV = 16f * density
            (headerH + rows.size * rowH + padV).toInt()
        }
        val height = resolveSize(desiredHeight, heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val pad = 1f * density
        val radius = 10f * density
        bgRect.set(pad, pad, w - pad, h - pad)
        canvas.drawRoundRect(bgRect, radius, radius, bgPaint)
        canvas.drawRoundRect(bgRect, radius, radius, borderPaint)

        val padH = 10f * density
        val padTop = 8f * density

        // Compact 3-metric legend row (adapts to narrow 360dp phones without clipping)
        val legendY = padTop + 11f * density
        val dotR = 3.4f * density
        val legendItems = listOf(
            Triple(legendDotLatencyPaint, "Latency (ms)", "Latency"),
            Triple(legendDotSpeedPaint, "Speed (Mbps)", "Speed"),
            Triple(legendDotLoadPaint, "Load (%)", "Load")
        )
        val useLongLabels = legendItems.sumOf {
            (dotR * 2 + 4f * density + legendTextPaint.measureText(it.second) + 12f * density).toDouble()
        } <= (w - padH * 2)
        var lx = padH
        for ((dotPaint, longText, shortText) in legendItems) {
            val txt = if (useLongLabels) longText else shortText
            val itemW = dotR * 2 + 4f * density + legendTextPaint.measureText(txt)
            if (lx + itemW <= w - padH + 2f * density) {
                canvas.drawCircle(lx + dotR, legendY - 3f * density, dotR, dotPaint)
                canvas.drawText(txt, lx + dotR * 2 + 4f * density, legendY, legendTextPaint)
                lx += itemW + 10f * density
            }
        }

        if (rows.isEmpty()) {
            canvas.drawText(
                "Working locations will plot latency, speed & load bars here",
                w / 2f,
                h / 2f + 10f * density,
                emptyTextPaint
            )
            return
        }

        val chartTop = padTop + 22f * density
        val labelWidth = (w * 0.36f).coerceIn(92f * density, 152f * density)
        val valueColWidth = 50f * density
        val barLeft = padH + labelWidth + 6f * density
        val barRight = (w - padH - valueColWidth - 4f * density).coerceAtLeast(barLeft + 40f * density)
        val barMaxW = (barRight - barLeft).coerceAtLeast(30f * density)

        // Vertical gridlines in bar zone
        val chartBottom = h - 8f * density
        for (step in 1..4) {
            val gx = barLeft + barMaxW * (step / 4f)
            canvas.drawLine(gx, chartTop, gx, chartBottom, gridPaint)
        }

        val maxLatency = max(1L, rows.maxOf { it.latencyMs }).toFloat()
        val maxSpeed = max(1, rows.maxOf { it.speedKbps }).toFloat()
        val rowHeight = ((chartBottom - chartTop) / rows.size).coerceAtLeast(38f * density)
        val barHeight = (rowHeight * 0.19f).coerceIn(5.5f * density, 8f * density)
        val barGap = 3f * density
        val barCorner = barHeight / 2f

        for ((index, row) in rows.withIndex()) {
            val rowTop = chartTop + index * rowHeight
            val centerY = rowTop + rowHeight / 2f

            // Flag + City location label
            val rawLabel = GeoLocationLookup.formatFlagAndCity(row.server, row.location)
            val fittedLabel = ellipsizeText(rawLabel, labelPaint, labelWidth)
            canvas.drawText(fittedLabel, padH, centerY + labelPaint.textSize * 0.35f, labelPaint)

            val totalBarsH = barHeight * 3f + barGap * 2f
            val firstBarTop = centerY - totalBarsH / 2f

            // 1. Latency bar (lower = better)
            val latTop = firstBarTop
            barRect.set(barLeft, latTop, barRight, latTop + barHeight)
            canvas.drawRoundRect(barRect, barCorner, barCorner, trackPaint)

            val latFrac = (row.latencyMs.toFloat() / maxLatency).coerceIn(0.08f, 1f)
            val latPaint = when {
                row.latencyScorePercent >= 75 -> latencyFastPaint
                row.latencyScorePercent >= 45 -> latencyMedPaint
                else -> latencySlowPaint
            }
            barRect.set(barLeft, latTop, barLeft + barMaxW * latFrac, latTop + barHeight)
            canvas.drawRoundRect(barRect, barCorner, barCorner, latPaint)
            canvas.drawText("${row.latencyMs}ms", barRight + 5f * density, latTop + barHeight + 0.5f * density, valueLatencyPaint)

            // 2. Speed bar (higher = better)
            val spdTop = latTop + barHeight + barGap
            barRect.set(barLeft, spdTop, barRight, spdTop + barHeight)
            canvas.drawRoundRect(barRect, barCorner, barCorner, trackPaint)

            val spdFrac = if (row.speedKbps <= 0) 0.04f else (row.speedKbps.toFloat() / maxSpeed).coerceIn(0.08f, 1f)
            barRect.set(barLeft, spdTop, barLeft + barMaxW * spdFrac, spdTop + barHeight)
            canvas.drawRoundRect(barRect, barCorner, barCorner, speedBarPaint)
            canvas.drawText(formatCompactSpeed(row.speedKbps), barRight + 5f * density, spdTop + barHeight + 0.5f * density, valueSpeedPaint)

            // 3. Server Load bar (0-100%, lower = better)
            val loadTop = spdTop + barHeight + barGap
            barRect.set(barLeft, loadTop, barRight, loadTop + barHeight)
            canvas.drawRoundRect(barRect, barCorner, barCorner, trackPaint)

            val loadPct = row.serverLoadPercent
            if (loadPct != null) {
                val loadFrac = (loadPct / 100f).coerceIn(0.06f, 1f)
                val loadPaint = when {
                    loadPct <= 40 -> loadLowPaint
                    loadPct <= 75 -> loadMedPaint
                    else -> loadHighPaint
                }
                barRect.set(barLeft, loadTop, barLeft + barMaxW * loadFrac, loadTop + barHeight)
                canvas.drawRoundRect(barRect, barCorner, barCorner, loadPaint)
                canvas.drawText("$loadPct%", barRight + 5f * density, loadTop + barHeight + 0.5f * density, valueLoadPaint)
            } else {
                canvas.drawText("--", barRight + 5f * density, loadTop + barHeight + 0.5f * density, valueLoadPaint)
            }
        }
    }

    private fun formatCompactSpeed(kbps: Int): String {
        return if (kbps >= 1000) {
            String.format(Locale.US, "%.1fM", kbps / 1000.0)
        } else {
            "${kbps}k"
        }
    }

    private fun ellipsizeText(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 1 && paint.measureText(text.substring(0, end) + "…") > maxWidth) {
            end--
        }
        return text.substring(0, end) + "…"
    }
}
