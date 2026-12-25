package com.streamchecker.vpn.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.CornerPathEffect
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max

/**
 * Geographic viewport window in degrees (lon, lat) displayed by [WorldMapView].
 */
data class MapViewport(
    val minLon: Double,
    val maxLon: Double,
    val minLat: Double,
    val maxLat: Double
) {
    val lonSpan: Double get() = (maxLon - minLon).coerceAtLeast(1.0)
    val latSpan: Double get() = (maxLat - minLat).coerceAtLeast(1.0)

    val zoomFactor: Double
        get() = (WORLD.lonSpan / lonSpan).coerceAtLeast(1.0)

    companion object {
        val WORLD = MapViewport(minLon = -170.0, maxLon = 180.0, minLat = -56.0, maxLat = 76.0)
    }
}

/**
 * Pure geographic camera calculator that smoothly frames all currently filtered pins
 * with scenic coastal padding and aspect-ratio preservation (never squashing landmasses).
 */
object WorldMapViewportCalculator {

    private const val MIN_LON_SPAN = 42.0
    private const val MIN_LAT_SPAN = 26.0

    fun computeTargetViewport(
        pins: List<WorldMapPin>,
        viewAspectRatio: Float
    ): MapViewport {
        val world = MapViewport.WORLD
        if (pins.isEmpty()) return world

        var rawMinLon = Double.POSITIVE_INFINITY
        var rawMaxLon = Double.NEGATIVE_INFINITY
        var rawMinLat = Double.POSITIVE_INFINITY
        var rawMaxLat = Double.NEGATIVE_INFINITY

        for (pin in pins) {
            val lon = pin.longitude.coerceIn(world.minLon, world.maxLon)
            val lat = pin.latitude.coerceIn(world.minLat, world.maxLat)
            if (lon < rawMinLon) rawMinLon = lon
            if (lon > rawMaxLon) rawMaxLon = lon
            if (lat < rawMinLat) rawMinLat = lat
            if (lat > rawMaxLat) rawMaxLat = lat
        }

        val rawLonSpan = (rawMaxLon - rawMinLon).coerceAtLeast(0.0)
        val rawLatSpan = (rawMaxLat - rawMinLat).coerceAtLeast(0.0)

        // If pins already span most of the globe (e.g., "All" or "1 / Country"), frame the full world cleanly
        if (rawLonSpan >= 225.0 || (rawLonSpan >= 170.0 && rawLatSpan >= 80.0)) {
            return world
        }

        val padLon = max(rawLonSpan * 0.22, 12.0)
        val padLat = max(rawLatSpan * 0.26, 9.0)

        var targetLonSpan = (rawLonSpan + padLon * 2.0).coerceIn(MIN_LON_SPAN, world.lonSpan)
        var targetLatSpan = (rawLatSpan + padLat * 2.0).coerceIn(MIN_LAT_SPAN, world.latSpan)

        val midLat = ((rawMinLat + rawMaxLat) / 2.0).coerceIn(world.minLat, world.maxLat)
        val midLon = ((rawMinLon + rawMaxLon) / 2.0).coerceIn(world.minLon, world.maxLon)

        // Adjust span to match the view's aspect ratio (with equirectangular cosine foreshortening)
        val safeAspect = viewAspectRatio.toDouble().coerceIn(0.85, 3.2)
        val cosLat = cos(Math.toRadians(midLat)).coerceIn(0.48, 1.0)
        val desiredLonPerLat = safeAspect / cosLat
        val currentRatio = targetLonSpan / targetLatSpan

        if (currentRatio < desiredLonPerLat) {
            targetLonSpan = (targetLatSpan * desiredLonPerLat).coerceAtMost(world.lonSpan)
        } else {
            targetLatSpan = (targetLonSpan / desiredLonPerLat).coerceAtMost(world.latSpan)
        }

        // If the padded/aspect-fitted box is almost the entire world, snap cleanly to WORLD
        if (targetLonSpan >= world.lonSpan * 0.88 && targetLatSpan >= world.latSpan * 0.88) {
            return world
        }

        var minLon = midLon - targetLonSpan / 2.0
        var maxLon = midLon + targetLonSpan / 2.0
        if (minLon < world.minLon) {
            maxLon = (maxLon + (world.minLon - minLon)).coerceAtMost(world.maxLon)
            minLon = world.minLon
        }
        if (maxLon > world.maxLon) {
            minLon = (minLon - (maxLon - world.maxLon)).coerceAtLeast(world.minLon)
            maxLon = world.maxLon
        }

        var minLat = midLat - targetLatSpan / 2.0
        var maxLat = midLat + targetLatSpan / 2.0
        if (minLat < world.minLat) {
            maxLat = (maxLat + (world.minLat - minLat)).coerceAtMost(world.maxLat)
            minLat = world.minLat
        }
        if (maxLat > world.maxLat) {
            minLat = (minLat - (maxLat - world.maxLat)).coerceAtLeast(world.minLat)
            maxLat = world.maxLat
        }

        return MapViewport(minLon, maxLon, minLat, maxLat)
    }
}

/**
 * High-craft dark-theme Earth map view for Google TV & Phone with:
 *  - Deep ocean gradient, atmospheric radial sheen, adaptive graticule & multi-layered coastlines
 *  - Smooth animated auto-zoom framing the currently filtered VPN locations
 *  - Color-coded luminous pins: Queued (sky blue), Testing (pulsing gold radar), Working (emerald glow), Failed (coral)
 *  - Non-overlapping city callouts and TV D-pad focus reticle
 */
class WorldMapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var pins: List<WorldMapPin> = emptyList()
    private var viewportLabel: String? = null
    private var highlightedPinId: String? = null
    private var pulseFraction: Float = 0f
    private var pulseAnimator: ValueAnimator? = null
    private var zoomAnimator: ValueAnimator? = null

    var currentViewport: MapViewport = MapViewport.WORLD
        private set
    private var targetViewport: MapViewport = MapViewport.WORLD

    private val density = resources.displayMetrics.density
    private val mapRect = RectF()
    private val cornerRadius = 12f * density

    private val oceanPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#081421")
        style = Paint.Style.FILL
    }
    private val oceanGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2A4359")
        style = Paint.Style.STROKE
        strokeWidth = 1.25f * density
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#142638")
        style = Paint.Style.STROKE
        strokeWidth = 0.75f * density
    }
    private val equatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#213D56")
        style = Paint.Style.STROKE
        strokeWidth = 1.0f * density
        pathEffect = DashPathEffect(floatArrayOf(5f * density, 5f * density), 0f)
    }
    private val tropicPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#162B3E")
        style = Paint.Style.STROKE
        strokeWidth = 0.7f * density
        pathEffect = DashPathEffect(floatArrayOf(3f * density, 6f * density), 0f)
    }

    // 3-layer cartographic landmass styling
    private val landShelfGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#112E45")
        alpha = 155
        style = Paint.Style.STROKE
        strokeWidth = 3.8f * density
        strokeJoin = Paint.Join.ROUND
        pathEffect = CornerPathEffect(2.5f * density)
    }
    private val landFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1A3348")
        style = Paint.Style.FILL
        pathEffect = CornerPathEffect(2.0f * density)
    }
    private val landStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#3E6A8C")
        style = Paint.Style.STROKE
        strokeWidth = 1.05f * density
        strokeJoin = Paint.Join.ROUND
        pathEffect = CornerPathEffect(2.0f * density)
    }

    private val queuedHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#60A5FA")
        alpha = 58
        style = Paint.Style.FILL
    }
    private val queuedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#60A5FA")
        alpha = 225
        style = Paint.Style.FILL
    }
    private val queuedCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#DBEAFE")
        alpha = 210
        style = Paint.Style.FILL
    }
    private val failedRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0A131D")
        alpha = 180
        style = Paint.Style.STROKE
        strokeWidth = 1.0f * density
    }
    private val failedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F85149")
        alpha = 225
        style = Paint.Style.FILL
    }
    private val workingOuterGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#22C55E")
        alpha = 42
        style = Paint.Style.FILL
    }
    private val workingGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#22C55E")
        alpha = 95
        style = Paint.Style.FILL
    }
    private val workingCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#22C55E")
        style = Paint.Style.FILL
    }
    private val workingCenterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#ECFDF5")
        style = Paint.Style.FILL
    }
    private val testingHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FBBF24")
        style = Paint.Style.STROKE
        strokeWidth = 2.0f * density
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
        color = Color.parseColor("#EB0E1E2E")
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
        color = Color.parseColor("#EB0F1B28")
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
        color = Color.parseColor("#D80C2218")
        style = Paint.Style.FILL
    }
    private val workingLabelBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2EA043")
        alpha = 180
        style = Paint.Style.STROKE
        strokeWidth = 0.8f * density
    }
    private val workingLabelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#86EFAC")
        textSize = 9.5f * density
        isFakeBoldText = true
    }

    private val queuedLabelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CC0D1B2A")
        style = Paint.Style.FILL
    }
    private val queuedLabelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#BFDBFE")
        textSize = 8.8f * density
        isFakeBoldText = true
    }

    private val zoomBadgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#D90C1C2B")
        style = Paint.Style.FILL
    }
    private val zoomBadgeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2EE6D6")
        alpha = 150
        style = Paint.Style.STROKE
        strokeWidth = 0.9f * density
    }
    private val zoomBadgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#A5F3FC")
        textSize = 9.5f * density
        isFakeBoldText = true
    }

    private val landPaths = mutableListOf<Path>()
    private val clipPath = Path()
    private val calloutRect = RectF()
    private val drawnLabelRects = mutableListOf<RectF>()

    fun setPins(newPins: List<WorldMapPin>, regionLabel: String? = null) {
        pins = newPins
        viewportLabel = regionLabel
        updateTargetViewport(animate = isAttachedToWindow && mapRect.width() > 0f)
        updatePulseAnimation()
        invalidate()
    }

    fun setHighlightedPinId(pinId: String?) {
        if (highlightedPinId == pinId) return
        highlightedPinId = pinId
        invalidate()
    }

    private fun updateTargetViewport(animate: Boolean) {
        val aspect = if (mapRect.width() > 0f && mapRect.height() > 0f) {
            mapRect.width() / mapRect.height()
        } else {
            1.75f
        }
        val desired = WorldMapViewportCalculator.computeTargetViewport(pins, aspect)
        if (viewportsClose(desired, targetViewport)) {
            if (!animate && !viewportsClose(desired, currentViewport)) {
                currentViewport = desired
                rebuildLandPaths()
            }
            return
        }
        targetViewport = desired
        zoomAnimator?.cancel()
        zoomAnimator = null

        if (!animate) {
            currentViewport = desired
            rebuildLandPaths()
            invalidate()
            return
        }

        val start = currentViewport
        zoomAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420L
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                currentViewport = MapViewport(
                    minLon = start.minLon + (desired.minLon - start.minLon) * f,
                    maxLon = start.maxLon + (desired.maxLon - start.maxLon) * f,
                    minLat = start.minLat + (desired.minLat - start.minLat) * f,
                    maxLat = start.maxLat + (desired.maxLat - start.maxLat) * f
                )
                rebuildLandPaths()
                invalidate()
            }
            start()
        }
    }

    private fun viewportsClose(a: MapViewport, b: MapViewport): Boolean {
        return abs(a.minLon - b.minLon) < 0.25 &&
            abs(a.maxLon - b.maxLon) < 0.25 &&
            abs(a.minLat - b.minLat) < 0.25 &&
            abs(a.maxLat - b.maxLat) < 0.25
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
        zoomAnimator?.cancel()
        zoomAnimator = null
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val pad = 2f * density
        mapRect.set(pad, pad, w - pad, h - pad)
        clipPath.reset()
        clipPath.addRoundRect(mapRect, cornerRadius, cornerRadius, Path.Direction.CW)

        if (mapRect.width() > 0f && mapRect.height() > 0f) {
            oceanPaint.shader = LinearGradient(
                mapRect.left, mapRect.top,
                mapRect.left, mapRect.bottom,
                intArrayOf(
                    Color.parseColor("#071320"),
                    Color.parseColor("#0D2136"),
                    Color.parseColor("#081524")
                ),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
            oceanGlowPaint.shader = RadialGradient(
                mapRect.centerX(), mapRect.centerY() * 0.92f,
                max(mapRect.width(), mapRect.height()) * 0.62f,
                Color.parseColor("#2E204E6B"),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP
            )
            landFillPaint.shader = LinearGradient(
                mapRect.left, mapRect.top,
                mapRect.left, mapRect.bottom,
                intArrayOf(
                    Color.parseColor("#23435E"),
                    Color.parseColor("#1A3349"),
                    Color.parseColor("#14283A")
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            // Snap viewport cleanly to match actual aspect ratio on layout
            updateTargetViewport(animate = false)
        }
        rebuildLandPaths()
    }

    private fun lonToX(lon: Double): Float {
        val frac = ((lon - currentViewport.minLon) / currentViewport.lonSpan).toFloat()
        return mapRect.left + frac * mapRect.width()
    }

    private fun latToY(lat: Double): Float {
        val frac = ((currentViewport.maxLat - lat) / currentViewport.latSpan).toFloat()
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

        drawnLabelRects.clear()
        canvas.save()
        canvas.clipPath(clipPath)

        // 1. Deep ocean gradient + subtle atmospheric twilight sheen
        canvas.drawRect(mapRect, oceanPaint)
        canvas.drawRect(mapRect, oceanGlowPaint)

        // 2. Adaptive lat/lon graticule (tighter spacing as camera zooms in)
        val zoom = currentViewport.zoomFactor
        val gridStep = when {
            zoom >= 3.2 -> 10.0
            zoom >= 1.7 -> 15.0
            else -> 30.0
        }
        var lon = ceil(currentViewport.minLon / gridStep) * gridStep
        while (lon <= currentViewport.maxLon) {
            val x = lonToX(lon)
            canvas.drawLine(x, mapRect.top, x, mapRect.bottom, gridPaint)
            lon += gridStep
        }
        var lat = ceil(currentViewport.minLat / gridStep) * gridStep
        while (lat <= currentViewport.maxLat) {
            val y = latToY(lat)
            canvas.drawLine(mapRect.left, y, mapRect.right, y, if (abs(lat) < 0.01) equatorPaint else gridPaint)
            lat += gridStep
        }
        // Subtle Tropics of Cancer & Capricorn when visible
        if (23.5 in currentViewport.minLat..currentViewport.maxLat) {
            val ty = latToY(23.5)
            canvas.drawLine(mapRect.left, ty, mapRect.right, ty, tropicPaint)
        }
        if (-23.5 in currentViewport.minLat..currentViewport.maxLat) {
            val ty = latToY(-23.5)
            canvas.drawLine(mapRect.left, ty, mapRect.right, ty, tropicPaint)
        }

        // 3. Multi-layered stylized landmasses (coastal shelf glow -> gradient land -> crisp shore)
        for (path in landPaths) {
            canvas.drawPath(path, landShelfGlowPaint)
        }
        for (path in landPaths) {
            canvas.drawPath(path, landFillPaint)
            canvas.drawPath(path, landStrokePaint)
        }

        // 4. Pins layered by importance: Queued -> Failed -> Working -> Currently Testing
        val queuedPins = pins.filter { it.status == MapPinStatus.QUEUED }
        val failedPins = pins.filter { it.status == MapPinStatus.FAILED }
        val workingPins = pins.filter { it.status == MapPinStatus.WORKING }
        val testingPins = pins.filter { it.status == MapPinStatus.TESTING }

        val pinScale = (1.0f + ((zoom - 1.0) * 0.14).toFloat()).coerceIn(1.0f, 1.38f)

        val queuedHaloR = 5.4f * density * pinScale
        val queuedR = 3.2f * density * pinScale
        val queuedCoreR = 1.2f * density * pinScale
        for (pin in queuedPins) {
            val x = lonToX(pin.longitude)
            val y = latToY(pin.latitude)
            canvas.drawCircle(x, y, queuedHaloR, queuedHaloPaint)
            canvas.drawCircle(x, y, queuedR, queuedPaint)
            canvas.drawCircle(x, y, queuedCoreR, queuedCorePaint)
        }

        val failedR = 3.5f * density * pinScale
        for (pin in failedPins) {
            val x = lonToX(pin.longitude)
            val y = latToY(pin.latitude)
            canvas.drawCircle(x, y, failedR, failedPaint)
            canvas.drawCircle(x, y, failedR, failedRingPaint)
        }

        val workingOuterR = 13.0f * density * pinScale
        val workingGlowR = 8.8f * density * pinScale
        val workingCoreR = 4.8f * density * pinScale
        val workingCenterR = 1.9f * density * pinScale
        for (pin in workingPins) {
            val x = lonToX(pin.longitude)
            val y = latToY(pin.latitude)
            canvas.drawCircle(x, y, workingOuterR, workingOuterGlowPaint)
            canvas.drawCircle(x, y, workingGlowR, workingGlowPaint)
            canvas.drawCircle(x, y, workingCoreR, workingCorePaint)
            canvas.drawCircle(x, y, workingCenterR, workingCenterPaint)
        }

        // Non-overlapping city labels for working pins (or small zoomed-in filtered subsets)
        if (workingPins.size in 1..6) {
            for (pin in workingPins) {
                drawNonOverlappingMiniLabel(
                    canvas = canvas,
                    x = lonToX(pin.longitude),
                    y = latToY(pin.latitude),
                    text = pin.shortLabel,
                    isWorking = true
                )
            }
        } else if (zoom >= 1.75 && pins.size in 1..10 && testingPins.isEmpty()) {
            for (pin in queuedPins) {
                drawNonOverlappingMiniLabel(
                    canvas = canvas,
                    x = lonToX(pin.longitude),
                    y = latToY(pin.latitude),
                    text = pin.shortLabel,
                    isWorking = false
                )
            }
        }

        // 5. Currently testing pin(s) with dual animated radar rings + crisp callout
        val testingCoreR = 5.6f * density * pinScale
        for (pin in testingPins) {
            val x = lonToX(pin.longitude)
            val y = latToY(pin.latitude)

            val outerR1 = (6f + 18f * pulseFraction) * density
            val alpha1 = ((1f - pulseFraction) * 235f).toInt().coerceIn(0, 235)
            testingHaloPaint.alpha = alpha1
            testingFillHaloPaint.alpha = (alpha1 / 3).coerceIn(0, 85)
            canvas.drawCircle(x, y, outerR1, testingFillHaloPaint)
            canvas.drawCircle(x, y, outerR1, testingHaloPaint)

            val phase2 = (pulseFraction + 0.5f) % 1.0f
            val outerR2 = (6f + 18f * phase2) * density
            val alpha2 = ((1f - phase2) * 180f).toInt().coerceIn(0, 180)
            testingHaloPaint.alpha = alpha2
            canvas.drawCircle(x, y, outerR2, testingHaloPaint)

            canvas.drawCircle(x, y, testingCoreR, testingCorePaint)
            canvas.drawCircle(x, y, 2.3f * density * pinScale, testingCenterPaint)

            drawTestingCallout(canvas, x, y, "Testing: ${pin.shortLabel}")
        }

        // 6. Focused location highlight (when navigating locations on TV via D-pad)
        val focusId = highlightedPinId
        if (!focusId.isNullOrBlank()) {
            val focusedPin = pins.firstOrNull { it.id == focusId }
            if (focusedPin != null) {
                val fx = lonToX(focusedPin.longitude)
                val fy = latToY(focusedPin.latitude)
                canvas.drawCircle(fx, fy, 11.5f * density, focusFillPaint)
                canvas.drawCircle(fx, fy, 11.5f * density, focusRingPaint)
                canvas.drawCircle(fx, fy, 4.4f * density, testingCenterPaint)
                if (focusedPin.status != MapPinStatus.TESTING) {
                    drawFocusedCallout(canvas, fx, fy, focusedPin.shortLabel)
                }
            }
        }

        // 7. Sleek zoom region pill when zoomed in to a filtered area
        if (zoom >= 1.25) {
            val zoomText = buildString {
                viewportLabel?.takeIf { it.isNotBlank() }?.let {
                    append(it)
                    append(" • ")
                }
                append(String.format(java.util.Locale.US, "%.1f\u00D7", zoom))
            }
            drawZoomBadge(canvas, zoomText)
        }

        canvas.restore()

        // Outer crisp rounded border
        canvas.drawRoundRect(mapRect, cornerRadius, cornerRadius, borderPaint)
    }

    private fun drawZoomBadge(canvas: Canvas, text: String) {
        val padH = 7f * density
        val padV = 3f * density
        val textW = zoomBadgeTextPaint.measureText(text)
        val textH = zoomBadgeTextPaint.textSize
        val boxW = textW + padH * 2
        val boxH = textH + padV * 2
        val left = mapRect.right - boxW - 8f * density
        val top = mapRect.top + 7f * density
        calloutRect.set(left, top, left + boxW, top + boxH)
        canvas.drawRoundRect(calloutRect, 6f * density, 6f * density, zoomBadgeBgPaint)
        canvas.drawRoundRect(calloutRect, 6f * density, 6f * density, zoomBadgeBorderPaint)
        canvas.drawText(text, left + padH, top + padV + textH - 1.5f * density, zoomBadgeTextPaint)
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

    private fun drawNonOverlappingMiniLabel(
        canvas: Canvas,
        x: Float,
        y: Float,
        text: String,
        isWorking: Boolean
    ) {
        val textPaint = if (isWorking) workingLabelTextPaint else queuedLabelTextPaint
        val bgPaint = if (isWorking) workingLabelBgPaint else queuedLabelBgPaint
        val padH = 4.5f * density
        val padV = 2.2f * density
        val textW = textPaint.measureText(text)
        val textH = textPaint.textSize
        val boxW = textW + padH * 2
        val boxH = textH + padV * 2

        var left = x - boxW / 2f
        var top = y + 7.5f * density
        if (left < mapRect.left + 4f * density) left = mapRect.left + 4f * density
        if (left + boxW > mapRect.right - 4f * density) left = mapRect.right - 4f * density - boxW
        if (top + boxH > mapRect.bottom - 4f * density) top = y - 7.5f * density - boxH

        val candidate = RectF(left, top, left + boxW, top + boxH)
        if (drawnLabelRects.any { RectF.intersects(it, candidate) }) {
            // Try placing above pin if below collided
            val altTop = y - 7.5f * density - boxH
            if (altTop >= mapRect.top + 4f * density) {
                candidate.set(left, altTop, left + boxW, altTop + boxH)
                if (drawnLabelRects.any { RectF.intersects(it, candidate) }) return
            } else {
                return
            }
        }
        drawnLabelRects.add(candidate)
        canvas.drawRoundRect(candidate, 4f * density, 4f * density, bgPaint)
        if (isWorking) {
            canvas.drawRoundRect(candidate, 4f * density, 4f * density, workingLabelBorderPaint)
        }
        canvas.drawText(text, candidate.left + padH, candidate.top + padV + textH - 1.2f * density, textPaint)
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
        // Richer regional & global coastline polygons (lon, lat pairs) for crisp zoomed & world cartography
        private val CONTINENT_POLYGONS: List<DoubleArray> = listOf(
            // North & Central America (detailed Alaska, Hudson Bay, Florida, Baja, Yucatan, Panama)
            doubleArrayOf(
                -167.0, 60.5, -165.0, 66.0, -156.5, 71.2, -141.0, 69.8, -128.0, 70.0,
                -110.0, 68.5, -94.5, 68.5, -83.0, 63.5, -78.5, 62.0, -79.5, 53.0,
                -77.0, 58.0, -64.5, 60.2, -55.5, 52.0, -61.0, 46.5, -65.5, 44.0,
                -70.0, 41.8, -74.0, 40.5, -75.8, 35.2, -80.5, 31.8, -80.2, 25.4,
                -82.4, 25.8, -83.2, 29.8, -89.5, 29.5, -97.2, 26.0, -96.5, 19.2,
                -90.5, 20.8, -87.0, 21.4, -88.4, 15.8, -83.5, 15.0, -83.0, 10.0,
                -78.0, 8.2, -80.2, 7.2, -85.8, 10.8, -92.5, 14.8, -104.5, 19.2,
                -109.5, 23.0, -114.2, 31.4, -110.0, 24.5, -117.2, 32.5, -122.4, 37.8,
                -124.5, 42.5, -124.5, 48.5, -130.0, 54.5, -138.0, 59.5, -152.0, 59.0,
                -162.0, 55.2
            ),
            // Baffin Island
            doubleArrayOf(-82.0, 70.5, -74.0, 73.0, -62.5, 66.5, -66.0, 62.5, -77.0, 64.5, -85.0, 69.5),
            // Greenland
            doubleArrayOf(
                -51.5, 60.2, -43.5, 60.0, -34.0, 66.5, -22.0, 70.5, -18.5, 76.0,
                -38.0, 76.0, -56.0, 74.0, -58.0, 68.0, -53.5, 63.5
            ),
            // Cuba, Hispaniola, Jamaica
            doubleArrayOf(-84.9, 21.9, -81.0, 23.1, -76.5, 21.3, -74.2, 20.2, -77.6, 19.8, -82.0, 21.6),
            doubleArrayOf(-74.4, 18.4, -71.5, 19.9, -68.4, 18.6, -70.0, 18.1, -73.0, 18.0),
            // South America
            doubleArrayOf(
                -77.8, 8.8, -75.2, 10.6, -71.5, 11.8, -62.0, 10.5, -52.0, 4.5,
                -49.0, 0.2, -41.0, -2.8, -35.0, -5.8, -35.2, -9.8, -38.8, -13.5,
                -40.8, -22.8, -48.5, -26.5, -53.5, -34.2, -58.0, -38.5, -65.0, -43.0,
                -67.2, -54.5, -71.5, -54.8, -75.0, -47.0, -73.2, -37.0, -71.2, -29.5,
                -70.5, -18.5, -76.5, -13.5, -81.3, -4.8, -79.8, 1.8, -77.5, 5.5
            ),
            // Iceland
            doubleArrayOf(-24.4, 65.5, -20.5, 66.4, -14.2, 66.0, -13.6, 64.5, -17.5, 63.5, -22.8, 63.9),
            // Great Britain
            doubleArrayOf(
                -5.6, 50.1, -2.5, 50.6, 1.4, 51.2, 1.7, 52.8, 0.2, 53.6,
                -1.5, 55.5, -2.0, 57.6, -3.2, 58.6, -5.2, 58.4, -6.0, 56.8,
                -4.8, 54.8, -3.2, 53.4, -5.2, 51.8, -3.5, 51.2
            ),
            // Ireland
            doubleArrayOf(-10.3, 51.8, -7.2, 52.1, -6.1, 53.5, -5.7, 55.2, -8.5, 55.3, -10.1, 53.8),
            // Corsica, Sardinia, Sicily, Crete, Cyprus
            doubleArrayOf(8.6, 41.4, 9.5, 42.9, 9.2, 41.9, 8.6, 41.9),
            doubleArrayOf(8.3, 39.0, 9.7, 39.2, 9.8, 41.1, 8.4, 40.9),
            doubleArrayOf(12.4, 37.8, 15.6, 38.2, 15.1, 36.7, 13.5, 37.2),
            doubleArrayOf(23.5, 35.3, 26.3, 35.3, 26.0, 35.0, 23.6, 35.1),
            doubleArrayOf(32.3, 34.9, 34.5, 35.6, 33.9, 34.9, 32.6, 34.6),
            // Scandinavia (Norway, Sweden, Finland)
            doubleArrayOf(
                5.0, 59.0, 7.5, 58.0, 10.6, 59.4, 12.8, 55.4, 16.5, 56.2,
                19.0, 59.8, 17.5, 62.5, 21.5, 65.5, 25.0, 65.5, 21.5, 60.5,
                27.5, 60.5, 30.5, 64.5, 31.2, 69.8, 25.5, 71.0, 18.0, 69.5,
                12.5, 66.0, 5.2, 62.0
            ),
            // Denmark Jutland
            doubleArrayOf(8.2, 54.8, 10.6, 57.6, 10.9, 55.5, 9.5, 54.8),
            // Eurasia (with sharper Iberia, France, Italy boot, Greece, Turkey, Levant, Arabia, India, SE Asia, Korea, Kamchatka)
            doubleArrayOf(
                -9.4, 37.0, -9.2, 43.2, -1.8, 43.4, -4.6, 48.3, 1.8, 51.0,
                5.5, 53.3, 8.5, 54.2, 10.0, 54.5, 14.5, 54.2, 19.2, 54.6,
                21.2, 56.8, 24.2, 57.5, 24.8, 59.4, 29.8, 60.1, 38.0, 64.8,
                44.0, 67.2, 62.0, 70.0, 72.0, 72.8, 104.0, 75.5, 138.0, 72.5,
                172.0, 66.2, 165.0, 60.0, 159.0, 52.0, 156.5, 57.0, 142.0, 55.0,
                136.5, 45.0, 131.0, 42.5, 129.2, 35.1, 126.2, 34.8, 125.8, 39.5,
                121.8, 40.8, 118.2, 38.6, 122.2, 37.2, 121.8, 31.2, 120.5, 24.5,
                114.2, 22.3, 109.2, 20.8, 108.0, 16.5, 109.3, 12.0, 105.0, 9.0,
                100.5, 13.5, 103.9, 1.3, 100.2, 5.5, 98.5, 12.0, 96.0, 16.2,
                91.8, 22.2, 86.5, 20.5, 80.3, 13.0, 77.6, 8.1, 74.8, 14.5,
                72.8, 19.2, 68.5, 23.5, 66.8, 25.2, 56.5, 26.8, 59.8, 22.5,
                53.5, 16.2, 43.5, 12.6, 39.2, 21.4, 34.8, 29.5, 34.3, 31.5,
                35.9, 36.2, 32.0, 36.5, 26.8, 36.8, 26.3, 40.3, 28.8, 41.2,
                27.8, 43.0, 30.8, 46.2, 36.8, 45.2, 41.2, 41.6, 36.5, 41.7,
                29.0, 41.2, 26.2, 40.8, 23.8, 37.8, 22.5, 36.5, 19.8, 39.8,
                16.2, 43.5, 13.5, 45.6, 12.4, 44.8, 15.8, 41.8, 18.4, 40.2,
                16.5, 39.0, 15.6, 38.0, 13.8, 41.2, 10.2, 43.8, 8.6, 44.4,
                5.4, 43.3, 3.2, 42.4, 0.2, 38.6, -5.5, 36.0, -7.4, 37.1
            ),
            // Sri Lanka
            doubleArrayOf(79.8, 9.6, 81.8, 7.6, 80.6, 5.9, 79.7, 7.2),
            // Africa
            doubleArrayOf(
                -17.4, 14.7, -16.0, 21.0, -13.0, 27.8, -9.8, 30.5, -5.8, 35.8,
                3.2, 36.8, 10.8, 37.2, 11.2, 33.2, 20.0, 32.5, 25.2, 31.5,
                32.5, 31.3, 34.8, 25.0, 37.2, 21.2, 43.3, 11.6, 51.3, 11.8,
                47.5, 4.5, 41.2, -1.8, 40.5, -15.0, 35.2, -23.8, 31.0, -29.8,
                25.5, -33.9, 18.4, -34.4, 15.0, -26.5, 11.8, -16.5, 9.2, -1.2,
                9.6, 4.2, 2.5, 6.4, -4.0, 5.2, -7.8, 4.4, -13.5, 9.0
            ),
            // Madagascar
            doubleArrayOf(49.4, -12.0, 50.4, -15.8, 47.0, -25.1, 44.0, -24.8, 44.3, -17.0, 47.8, -13.8),
            // Japan (Kyushu, Honshu, Hokkaido)
            doubleArrayOf(130.0, 31.2, 131.8, 33.4, 130.8, 33.8, 129.8, 32.4),
            doubleArrayOf(131.0, 34.0, 135.5, 34.4, 140.4, 35.3, 141.6, 38.5, 141.3, 41.4, 139.8, 40.2, 137.0, 37.0, 133.0, 35.5),
            doubleArrayOf(140.2, 41.6, 143.5, 42.2, 145.6, 43.4, 144.2, 44.3, 141.7, 45.4, 140.5, 43.2),
            // Taiwan
            doubleArrayOf(120.2, 22.0, 121.8, 25.2, 121.9, 23.0, 120.6, 21.9),
            // Philippines (Luzon + Mindanao)
            doubleArrayOf(120.0, 18.4, 122.4, 18.3, 124.0, 13.0, 121.0, 13.5, 119.8, 15.5),
            doubleArrayOf(122.0, 7.0, 126.4, 9.6, 126.2, 6.4, 124.2, 6.0, 122.0, 7.6),
            // Indonesia (Sumatra, Java, Borneo, Sulawesi, New Guinea)
            doubleArrayOf(95.3, 5.5, 105.6, -5.8, 103.5, -6.2, 95.0, 2.8),
            doubleArrayOf(105.5, -6.2, 114.5, -8.4, 114.0, -7.2, 106.0, -5.9),
            doubleArrayOf(109.0, 1.5, 117.6, 6.8, 118.8, 1.0, 116.0, -3.9, 110.5, -3.0),
            doubleArrayOf(119.0, -5.4, 121.5, -4.5, 125.0, 1.5, 120.5, 0.8, 118.8, -2.5),
            doubleArrayOf(131.0, -1.2, 141.0, -2.6, 150.5, -10.2, 143.0, -8.8, 135.5, -4.8),
            // Australia + Tasmania
            doubleArrayOf(
                114.0, -22.0, 122.2, -17.8, 130.8, -12.0, 136.6, -12.4, 137.0, -16.0,
                142.5, -10.8, 146.2, -18.2, 153.6, -28.0, 150.2, -37.5, 141.0, -38.4,
                136.0, -34.8, 129.0, -31.8, 115.0, -34.4, 113.4, -25.8
            ),
            doubleArrayOf(144.8, -40.8, 148.2, -41.0, 147.2, -43.4, 145.2, -42.6),
            // New Zealand (North + South Island)
            doubleArrayOf(173.0, -34.8, 178.4, -37.7, 175.4, -41.4, 173.8, -39.2, 174.5, -36.8),
            doubleArrayOf(172.8, -40.8, 174.0, -41.8, 169.5, -46.4, 166.5, -45.6, 170.5, -42.5)
        )
    }
}
