package com.streamchecker.vpn.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator

/**
 * Custom dark-theme Earth map view for Google TV / Tablet that plots every VPN test location
 * in distinct colors by state:
 *  - QUEUED:  Sky-slate blue (#60A5FA)
 *  - TESTING: Pulsing amber-gold (#FBBF24) with animated radar ring and live callout pill
 *  - WORKING: Vibrant emerald green (#22C55E) with soft glow
 *  - FAILED:  Coral red (#F85149)
 */
class WorldMapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var pins: List<WorldMapPin> = emptyList()
    private var highlightedPinId: String? = null
    private var pulseFraction: Float = 0f
    private var pulseAnimator: ValueAnimator? = null

    private val density = resources.displayMetrics.density
    private val mapRect = RectF()
    private val cornerRadius = 12f * density

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0A131D")
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#243546")
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#132231")
        style = Paint.Style.STROKE
        strokeWidth = 0.8f * density
    }
    private val equatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1D3347")
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        pathEffect = DashPathEffect(floatArrayOf(5f * density, 5f * density), 0f)
    }
    private val landFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1B2E40")
        style = Paint.Style.FILL
    }
    private val landStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#32506B")
        style = Paint.Style.STROKE
        strokeWidth = 0.9f * density
        strokeJoin = Paint.Join.ROUND
    }

    private val queuedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#60A5FA")
        alpha = 195
        style = Paint.Style.FILL
    }
    private val failedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F85149")
        alpha = 215
        style = Paint.Style.FILL
    }
    private val workingGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#22C55E")
        alpha = 80
        style = Paint.Style.FILL
    }
    private val workingCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#22C55E")
        style = Paint.Style.FILL
    }
    private val workingCenterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#DCFCE7")
        style = Paint.Style.FILL
    }
    private val testingHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FBBF24")
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * density
    }
    private val testingFillHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FBBF24")
        style = Paint.Style.FILL
    }
    private val testingCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FBBF24")
        style = Paint.Style.FILL
    }
    private val testingCenterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    private val focusRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#7CF4F4")
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * density
    }
    private val focusFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#407CF4F4")
        style = Paint.Style.FILL
    }
    private val focusCalloutBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#EB0F1F2E")
        style = Paint.Style.FILL
    }
    private val focusCalloutBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#7CF4F4")
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
    }
    private val focusCalloutTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F0F6FC")
        textSize = 10.5f * density
        isFakeBoldText = true
    }

    private val calloutBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E6101B27")
        style = Paint.Style.FILL
    }
    private val calloutBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FBBF24")
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
    }
    private val calloutTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FEF3C7")
        textSize = 11f * density
        isFakeBoldText = true
    }

    private val workingLabelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CC0E2218")
        style = Paint.Style.FILL
    }
    private val workingLabelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#86EFAC")
        textSize = 9.5f * density
        isFakeBoldText = true
    }

    private val landPaths = mutableListOf<Path>()
    private val clipPath = Path()
    private val calloutRect = RectF()

    fun setPins(newPins: List<WorldMapPin>) {
        pins = newPins
        updatePulseAnimation()
        invalidate()
    }

    fun setHighlightedPinId(pinId: String?) {
        if (highlightedPinId == pinId) return
        highlightedPinId = pinId
        invalidate()
    }

    private fun updatePulseAnimation() {
        val hasTesting = pins.any { it.status == MapPinStatus.TESTING }
        if (hasTesting && isAttachedToWindow) {
            if (pulseAnimator == null) {
                pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 1350L
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener { anim ->
                        pulseFraction = anim.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            }
        } else {
            pulseAnimator?.cancel()
            pulseAnimator = null
            pulseFraction = 0f
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updatePulseAnimation()
    }

    override fun onDetachedFromWindow() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val pad = 2f * density
        mapRect.set(pad, pad, w - pad, h - pad)
        clipPath.reset()
        clipPath.addRoundRect(mapRect, cornerRadius, cornerRadius, Path.Direction.CW)
        rebuildLandPaths()
    }

    private fun lonToX(lon: Double): Float {
        val clamped = lon.coerceIn(MIN_LON, MAX_LON)
        val frac = ((clamped - MIN_LON) / (MAX_LON - MIN_LON)).toFloat()
        return mapRect.left + frac * mapRect.width()
    }

    private fun latToY(lat: Double): Float {
        val clamped = lat.coerceIn(MIN_LAT, MAX_LAT)
        val frac = ((MAX_LAT - clamped) / (MAX_LAT - MIN_LAT)).toFloat()
        return mapRect.top + frac * mapRect.height()
    }

    private fun rebuildLandPaths() {
        landPaths.clear()
        if (mapRect.width() <= 0f || mapRect.height() <= 0f) return
        for (poly in CONTINENT_POLYGONS) {
            val path = Path()
            var first = true
            var i = 0
            while (i + 1 < poly.size) {
                val x = lonToX(poly[i])
                val y = latToY(poly[i + 1])
                if (first) {
                    path.moveTo(x, y)
                    first = false
                } else {
                    path.lineTo(x, y)
                }
                i += 2
            }
            path.close()
            landPaths.add(path)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (mapRect.width() <= 0f || mapRect.height() <= 0f) return

        canvas.save()
        canvas.clipPath(clipPath)

        // 1. Deep ocean background
        canvas.drawRect(mapRect, bgPaint)

        // 2. Subtle graticule lines
        var lon = -150.0
        while (lon <= 150.0) {
            val x = lonToX(lon)
            canvas.drawLine(x, mapRect.top, x, mapRect.bottom, gridPaint)
            lon += 30.0
        }
        var lat = -30.0
        while (lat <= 60.0) {
            val y = latToY(lat)
            canvas.drawLine(mapRect.left, y, mapRect.right, y, if (lat == 0.0) equatorPaint else gridPaint)
            lat += 30.0
        }

        // 3. Stylized continents
        for (path in landPaths) {
            canvas.drawPath(path, landFillPaint)
            canvas.drawPath(path, landStrokePaint)
        }

        // 4. Pins layered by importance: Queued -> Failed -> Working -> Currently Testing
        val queuedPins = pins.filter { it.status == MapPinStatus.QUEUED }
        val failedPins = pins.filter { it.status == MapPinStatus.FAILED }
        val workingPins = pins.filter { it.status == MapPinStatus.WORKING }
        val testingPins = pins.filter { it.status == MapPinStatus.TESTING }

        val queuedRadius = 3.2f * density
        for (pin in queuedPins) {
            canvas.drawCircle(lonToX(pin.longitude), latToY(pin.latitude), queuedRadius, queuedPaint)
        }

        val failedRadius = 3.5f * density
        for (pin in failedPins) {
            canvas.drawCircle(lonToX(pin.longitude), latToY(pin.latitude), failedRadius, failedPaint)
        }

        val workingGlowRadius = 9.5f * density
        val workingCoreRadius = 5.0f * density
        val workingCenterRadius = 2.0f * density
        for (pin in workingPins) {
            val x = lonToX(pin.longitude)
            val y = latToY(pin.latitude)
            canvas.drawCircle(x, y, workingGlowRadius, workingGlowPaint)
            canvas.drawCircle(x, y, workingCoreRadius, workingCorePaint)
            canvas.drawCircle(x, y, workingCenterRadius, workingCenterPaint)
        }

        // Label up to 3 working pins directly if no testing pin is covering them (helps TV glanceability)
        if (workingPins.size in 1..4) {
            for (pin in workingPins) {
                drawMiniWorkingLabel(canvas, lonToX(pin.longitude), latToY(pin.latitude), pin.shortLabel)
            }
        }

        // 5. Currently testing pin(s) with animated radar pulse + crisp callout
        val testingCoreRadius = 5.8f * density
        for (pin in testingPins) {
            val x = lonToX(pin.longitude)
            val y = latToY(pin.latitude)

            val outerRadius = (6f + 16f * pulseFraction) * density
            val alpha = ((1f - pulseFraction) * 230f).toInt().coerceIn(0, 230)
            testingHaloPaint.alpha = alpha
            testingFillHaloPaint.alpha = (alpha / 3).coerceIn(0, 90)
            canvas.drawCircle(x, y, outerRadius, testingFillHaloPaint)
            canvas.drawCircle(x, y, outerRadius, testingHaloPaint)

            canvas.drawCircle(x, y, testingCoreRadius, testingCorePaint)
            canvas.drawCircle(x, y, 2.4f * density, testingCenterPaint)

            drawTestingCallout(canvas, x, y, "Testing: ${pin.shortLabel}")
        }

        // 6. Focused location highlight (when navigating locations on TV via D-pad)
        val focusId = highlightedPinId
        if (!focusId.isNullOrBlank()) {
            val focusedPin = pins.firstOrNull { it.id == focusId }
            if (focusedPin != null) {
                val fx = lonToX(focusedPin.longitude)
                val fy = latToY(focusedPin.latitude)
                canvas.drawCircle(fx, fy, 11f * density, focusFillPaint)
                canvas.drawCircle(fx, fy, 11f * density, focusRingPaint)
                canvas.drawCircle(fx, fy, 4.5f * density, testingCenterPaint)
                if (focusedPin.status != MapPinStatus.TESTING) {
                    drawFocusedCallout(canvas, fx, fy, focusedPin.shortLabel)
                }
            }
        }

        canvas.restore()

        // Outer crisp rounded border
        canvas.drawRoundRect(mapRect, cornerRadius, cornerRadius, borderPaint)
    }

    private fun drawFocusedCallout(canvas: Canvas, x: Float, y: Float, text: String) {
        val padH = 7f * density
        val padV = 3.5f * density
        val textW = focusCalloutTextPaint.measureText(text)
        val textH = focusCalloutTextPaint.textSize
        val boxW = textW + padH * 2
        val boxH = textH + padV * 2

        var left = x - boxW / 2f
        var top = y - boxH - 13f * density

        if (left < mapRect.left + 6f * density) left = mapRect.left + 6f * density
        if (left + boxW > mapRect.right - 6f * density) left = mapRect.right - 6f * density - boxW
        if (top < mapRect.top + 6f * density) top = y + 14f * density

        calloutRect.set(left, top, left + boxW, top + boxH)
        canvas.drawRoundRect(calloutRect, 6f * density, 6f * density, focusCalloutBgPaint)
        canvas.drawRoundRect(calloutRect, 6f * density, 6f * density, focusCalloutBorderPaint)
        canvas.drawText(text, left + padH, top + padV + textH - 1.5f * density, focusCalloutTextPaint)
    }

    private fun drawMiniWorkingLabel(canvas: Canvas, x: Float, y: Float, text: String) {
        val padH = 4f * density
        val padV = 2f * density
        val textW = workingLabelTextPaint.measureText(text)
        val textH = workingLabelTextPaint.textSize
        var left = x - textW / 2f - padH
        var top = y + 7f * density
        if (left < mapRect.left + 4f * density) left = mapRect.left + 4f * density
        if (left + textW + padH * 2 > mapRect.right - 4f * density) {
            left = mapRect.right - 4f * density - (textW + padH * 2)
        }
        if (top + textH + padV * 2 > mapRect.bottom - 4f * density) {
            top = y - 7f * density - (textH + padV * 2)
        }
        calloutRect.set(left, top, left + textW + padH * 2, top + textH + padV * 2)
        canvas.drawRoundRect(calloutRect, 4f * density, 4f * density, workingLabelBgPaint)
        canvas.drawText(text, left + padH, top + textH, workingLabelTextPaint)
    }

    private fun drawTestingCallout(canvas: Canvas, x: Float, y: Float, text: String) {
        val padH = 8f * density
        val padV = 4f * density
        val textW = calloutTextPaint.measureText(text)
        val textH = calloutTextPaint.textSize
        val boxW = textW + padH * 2
        val boxH = textH + padV * 2

        var left = x - boxW / 2f
        var top = y - boxH - 12f * density

        if (left < mapRect.left + 6f * density) left = mapRect.left + 6f * density
        if (left + boxW > mapRect.right - 6f * density) left = mapRect.right - 6f * density - boxW
        if (top < mapRect.top + 6f * density) top = y + 14f * density

        calloutRect.set(left, top, left + boxW, top + boxH)
        canvas.drawRoundRect(calloutRect, 6f * density, 6f * density, calloutBgPaint)
        canvas.drawRoundRect(calloutRect, 6f * density, 6f * density, calloutBorderPaint)
        canvas.drawText(text, left + padH, top + padV + textH - 1.5f * density, calloutTextPaint)
    }

    companion object {
        private const val MIN_LON = -170.0
        private const val MAX_LON = 180.0
        private const val MIN_LAT = -56.0
        private const val MAX_LAT = 76.0

        // Lightweight simplified continent polygons (lon, lat pairs) for crisp dark-mode world rendering
        private val CONTINENT_POLYGONS: List<DoubleArray> = listOf(
            // North & Central America
            doubleArrayOf(
                -166.0, 60.0, -162.0, 68.0, -140.0, 70.0, -120.0, 69.0, -95.0, 69.0,
                -82.0, 63.0, -78.0, 53.0, -64.0, 60.0, -55.0, 52.0, -60.0, 46.0,
                -67.0, 44.0, -70.0, 41.0, -75.0, 35.0, -80.0, 25.0, -82.0, 25.0,
                -83.0, 29.0, -90.0, 29.0, -97.0, 26.0, -96.0, 19.0, -88.0, 21.0,
                -83.0, 10.0, -78.0, 8.0, -80.0, 7.0, -86.0, 11.0, -93.0, 15.0,
                -105.0, 20.0, -110.0, 24.0, -117.0, 32.0, -124.0, 40.0, -125.0, 49.0,
                -136.0, 58.0, -152.0, 60.0
            ),
            // Greenland
            doubleArrayOf(
                -52.0, 60.0, -42.0, 60.0, -24.0, 70.0, -20.0, 76.0, -45.0, 76.0, -56.0, 70.0
            ),
            // Cuba
            doubleArrayOf(-84.5, 22.0, -79.5, 22.8, -74.5, 20.2, -77.5, 19.8, -82.5, 21.3),
            // South America
            doubleArrayOf(
                -78.0, 9.0, -71.0, 11.0, -61.0, 10.0, -50.0, 1.0, -35.0, -6.0,
                -38.0, -13.0, -41.0, -22.0, -48.0, -26.0, -54.0, -34.0, -62.0, -40.0,
                -67.0, -54.0, -72.0, -54.0, -75.0, -45.0, -72.0, -33.0, -71.0, -18.0,
                -81.0, -5.0, -80.0, 1.0
            ),
            // Iceland
            doubleArrayOf(-24.0, 64.5, -18.0, 66.2, -13.5, 65.0, -15.0, 63.6, -22.5, 63.8),
            // UK & Ireland
            doubleArrayOf(-6.0, 50.2, 1.7, 51.2, 1.5, 53.0, -1.8, 55.8, -3.0, 58.6, -6.0, 57.5, -5.0, 53.5),
            doubleArrayOf(-10.2, 51.8, -6.2, 52.2, -6.0, 55.0, -8.8, 55.2, -10.0, 53.5),
            // Scandinavia
            doubleArrayOf(
                5.0, 59.0, 10.5, 59.5, 12.5, 55.6, 17.0, 56.2, 19.0, 60.0,
                21.0, 64.0, 26.0, 65.5, 29.0, 60.5, 31.0, 65.0, 30.0, 70.0,
                20.0, 70.0, 12.0, 66.0, 5.5, 62.0
            ),
            // Europe + Asia (Eurasia)
            doubleArrayOf(
                -9.2, 37.0, -9.0, 43.0, -1.5, 43.5, -4.5, 48.2, 2.0, 51.0,
                8.5, 54.0, 10.0, 57.5, 11.5, 54.5, 19.0, 54.5, 24.0, 57.0,
                28.0, 60.0, 40.0, 66.0, 68.0, 72.0, 105.0, 75.0, 140.0, 72.0,
                172.0, 66.0, 165.0, 60.0, 160.0, 53.0, 142.0, 54.0, 136.0, 44.0,
                129.0, 35.0, 126.0, 38.0, 122.0, 40.0, 118.0, 38.0, 122.0, 31.0,
                120.0, 23.0, 113.0, 22.0, 108.0, 16.0, 109.0, 11.0, 104.0, 10.0,
                100.5, 13.5, 103.8, 1.3, 100.0, 6.0, 96.0, 16.0, 89.0, 22.0,
                80.0, 13.0, 77.5, 8.0, 72.5, 19.0, 67.0, 25.0, 56.5, 26.0,
                59.5, 22.5, 53.0, 16.0, 44.0, 12.8, 39.0, 21.0, 34.5, 29.5,
                35.5, 36.5, 27.0, 36.8, 26.5, 40.5, 23.5, 37.5, 20.0, 40.0,
                14.0, 45.5, 18.0, 40.0, 15.5, 38.0, 12.0, 42.0, 8.5, 44.3,
                3.0, 42.5, 0.0, 38.5, -5.5, 36.0
            ),
            // Africa
            doubleArrayOf(
                -17.0, 15.0, -13.0, 27.5, -6.0, 35.8, 10.5, 37.0, 12.0, 33.0,
                25.0, 31.5, 32.5, 31.2, 37.0, 21.0, 43.0, 11.5, 51.0, 11.8,
                47.0, 4.0, 41.0, -2.0, 40.5, -15.0, 35.0, -24.0, 28.0, -33.0,
                18.5, -34.5, 15.0, -26.0, 12.0, -16.0, 9.0, -1.0, 9.5, 4.0,
                2.0, 6.3, -8.0, 4.5, -15.5, 11.0
            ),
            // Madagascar
            doubleArrayOf(49.5, -12.2, 50.2, -16.0, 47.0, -25.0, 44.0, -24.5, 44.5, -17.0),
            // Japan
            doubleArrayOf(130.5, 31.5, 134.0, 33.5, 140.5, 35.5, 141.5, 41.0, 144.5, 44.0, 140.0, 43.0, 136.5, 37.0, 131.0, 34.0),
            // Taiwan
            doubleArrayOf(120.2, 22.0, 121.8, 25.1, 121.9, 23.0, 120.6, 21.9),
            // Philippines
            doubleArrayOf(120.0, 18.2, 122.5, 18.0, 126.0, 7.0, 122.0, 6.8, 120.0, 14.5),
            // Indonesia (Sumatra, Java, Borneo)
            doubleArrayOf(95.5, 5.5, 105.5, -5.8, 103.5, -6.2, 95.0, 3.0),
            doubleArrayOf(105.5, -6.2, 114.5, -8.3, 114.0, -7.2, 106.0, -5.9),
            doubleArrayOf(109.0, 1.5, 117.5, 6.5, 118.5, 1.0, 116.0, -3.8, 110.5, -3.0),
            // Australia
            doubleArrayOf(
                114.0, -22.0, 122.0, -18.0, 131.0, -12.0, 136.5, -12.5, 137.0, -16.0,
                142.5, -11.0, 146.0, -18.0, 153.5, -28.0, 150.0, -37.5, 141.0, -38.5,
                136.0, -35.0, 129.0, -32.0, 115.0, -34.5, 113.5, -26.0
            ),
            // New Zealand
            doubleArrayOf(173.0, -35.0, 178.0, -37.8, 175.0, -41.5, 167.5, -46.2, 166.5, -45.0, 172.5, -40.5)
        )
    }
}
