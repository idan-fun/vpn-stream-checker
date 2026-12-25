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
 * Custom dark-theme graphical chart plotting Latency (ms) and Download Speed (Mbps / kbps)
 * side-by-side for working VPN locations. Designed for effortless legibility on Google TV,
 * tablets, and phones.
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

    private val legendDotLatencyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#34D399")
        style = Paint.Style.FILL
    }
    private val legendDotSpeedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#22D3EE")
        style = Paint.Style.FILL
    }
    private val legendTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#9FB0C2")
        textSize = 10f * density
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F0F6FC")
        textSize = 11f * density
        isFakeBoldText = true
    }
    private val valueLatencyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#A7F3D0")
        textSize = 9.5f * density
        isFakeBoldText = true
    }
    private val valueSpeedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#A5F3FC")
        textSize = 9.5f * density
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
            val rowH = 34f * density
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

        // Legend row
        val legendY = padTop + 11f * density
        val dotR = 3.6f * density
        canvas.drawCircle(padH + dotR, legendY - 3.2f * density, dotR, legendDotLatencyPaint)
        val latLegend = "Latency (ms, lower=better)"
        canvas.drawText(latLegend, padH + dotR * 2 + 4f * density, legendY, legendTextPaint)

        val secondStart = padH + dotR * 2 + 4f * density + legendTextPaint.measureText(latLegend) + 12f * density
        val speedLegend = "Speed (higher=better)"
        if (secondStart + dotR * 2 + legendTextPaint.measureText(speedLegend) < w - padH) {
            canvas.drawCircle(secondStart + dotR, legendY - 3.2f * density, dotR, legendDotSpeedPaint)
            canvas.drawText(speedLegend, secondStart + dotR * 2 + 4f * density, legendY, legendTextPaint)
        }

        if (rows.isEmpty()) {
            canvas.drawText(
                "Working locations will plot latency & speed bars here",
                w / 2f,
                h / 2f + 10f * density,
                emptyTextPaint
            )
            return
        }

        val chartTop = padTop + 22f * density
        val labelWidth = (w * 0.34f).coerceIn(88f * density, 150f * density)
        val valueColWidth = 58f * density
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
        val rowHeight = ((chartBottom - chartTop) / rows.size).coerceAtLeast(28f * density)
        val barHeight = (rowHeight * 0.28f).coerceIn(6f * density, 10f * density)
        val barGap = 3.5f * density
        val barCorner = barHeight / 2f

        for ((index, row) in rows.withIndex()) {
            val rowTop = chartTop + index * rowHeight
            val centerY = rowTop + rowHeight / 2f

            // Location label (trimmed to fit column)
            val prefix = when {
                row.isLowestLatency && row.isHighestSpeed -> "\u26A1 "
                row.isLowestLatency -> "\u26A1 "
                row.isHighestSpeed -> "\uD83D\uDE80 "
                else -> "#${row.rank} "
            }
            val rawLabel = prefix + compactLocationName(row)
            val fittedLabel = ellipsizeText(rawLabel, labelPaint, labelWidth)
            canvas.drawText(fittedLabel, padH, centerY + labelPaint.textSize * 0.35f, labelPaint)

            // Upper bar: Latency (shorter bar = lower latency, colored by score)
            val latTop = centerY - barHeight - barGap / 2f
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

            val latText = "${row.latencyMs}ms"
            canvas.drawText(latText, barRight + 5f * density, latTop + barHeight - 0.5f * density, valueLatencyPaint)

            // Lower bar: Speed (longer bar = faster speed)
            val spdTop = centerY + barGap / 2f
            barRect.set(barLeft, spdTop, barRight, spdTop + barHeight)
            canvas.drawRoundRect(barRect, barCorner, barCorner, trackPaint)

            val spdFrac = if (row.speedKbps <= 0) 0.04f else (row.speedKbps.toFloat() / maxSpeed).coerceIn(0.08f, 1f)
            barRect.set(barLeft, spdTop, barLeft + barMaxW * spdFrac, spdTop + barHeight)
            canvas.drawRoundRect(barRect, barCorner, barCorner, speedBarPaint)

            val spdText = formatCompactSpeed(row.speedKbps)
            canvas.drawText(spdText, barRight + 5f * density, spdTop + barHeight - 0.5f * density, valueSpeedPaint)
        }
    }

    private fun compactLocationName(row: WorkingComparisonRow): String {
        val srv = row.server ?: return row.location
        val cc = srv.countryCode.trim().uppercase()
        return when {
            srv.city.isNotBlank() && cc.isNotBlank() -> "$cc ${srv.city}"
            srv.city.isNotBlank() -> srv.city
            else -> srv.country.ifBlank { row.location }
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
