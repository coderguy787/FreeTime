package com.freetime.app.ui.composables

import android.content.Context
import android.graphics.*
import android.text.TextPaint
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import kotlin.math.*

/**
 * Interactive sticker canvas with Matrix-based multi-layer system.
 * Supports ImageLayer and TextLayer. Active layer shows 4 white corner handles.
 * Drag inside = translate, drag corner handle = resize+rotate around center.
 * Double-tap TextLayer = edit callback.
 */
class StickerCanvasView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyle: Int = 0
) : View(context, attrs, defStyle) {

    enum class TextStyleMode { OUTLINE, SOLID_PILL, TRANSLUCENT_PILL }

    sealed class Layer {
        var matrix: Matrix = Matrix()
        var width: Float = 0f
        var height: Float = 0f
        var id: String = java.util.UUID.randomUUID().toString()
        var locked: Boolean = false
        /** Center in canvas coords */
        fun centerPoint(out: FloatArray = FloatArray(2)): FloatArray {
            val pts = floatArrayOf(width / 2f, height / 2f)
            matrix.mapPoints(pts)
            out[0] = pts[0]; out[1] = pts[1]
            return out
        }
        /** Mapped corners: TL, TR, BR, BL in canvas coords */
        fun mappedCorners(): FloatArray {
            val pts = floatArrayOf(
                0f, 0f, width, 0f, width, height, 0f, height
            )
            matrix.mapPoints(pts)
            return pts
        }
        fun contains(x: Float, y: Float): Boolean {
            val inv = Matrix()
            if (!matrix.invert(inv)) return false
            val pts = floatArrayOf(x, y)
            inv.mapPoints(pts)
            return pts[0] >= -20f && pts[0] <= width + 20f && pts[1] >= -20f && pts[1] <= height + 20f
        }
    }

    class ImageLayer(val bitmap: Bitmap) : Layer() {
        init { width = bitmap.width.toFloat(); height = bitmap.height.toFloat() }
    }

    class TextLayer(
        var text: String,
        var textColor: Int = Color.WHITE,
        var styleMode: TextStyleMode = TextStyleMode.OUTLINE,
        var baseTextSize: Float = 96f
    ) : Layer() {
        init { width = 400f; height = 140f }
    }

    interface Listener {
        fun onActiveLayerChanged(layer: Layer?) {}
        fun onTextLayerDoubleTap(layer: TextLayer) {}
        fun onLayerTransformed() {}
    }

    var listener: Listener? = null

    private val layers = mutableListOf<Layer>()
    private var activeLayer: Layer? = null
    private var showHandles = true

    // touch state
    private val handleSize = 28f * resources.displayMetrics.density / 2f // half-size for hit
    private val handleDrawSize = 14f * resources.displayMetrics.density
    private var touchMode = TouchMode.NONE
    private var activeHandleIndex = -1 // 0=TL,1=TR,2=BR,3=BL
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var dragStartDist = 1f
    private var dragStartAngle = 0f
    private var dragStartMatrix = Matrix()
    private var dragCenterX = 0f
    private var dragCenterY = 0f

    // Crop overlay: image stays fixed, crop section (white) moves/resizes.
    var cropEnabled: Boolean = true
        set(value) { field = value; invalidate() }
    private val cropRect = RectF()
    private var cropInitialized = false
    private var cropDragStartRect = RectF()

    private enum class TouchMode { NONE, DRAG, HANDLE, CROP_DRAG, CROP_HANDLE }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.WHITE; strokeWidth = 2f * resources.displayMetrics.density
    }
    private val handleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = Color.WHITE
    }
    private val handleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.argb(120, 0, 0, 0); strokeWidth = 1.5f * resources.displayMetrics.density
    }
    private val cropDimPaint = Paint().apply { color = Color.argb(120, 0, 0, 0) }
    private val cropBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.WHITE; strokeWidth = 2.5f * resources.displayMetrics.density
    }
    private val checkerPaint = Paint()

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            val layer = findTopLayerAt(e.x, e.y)
            if (layer is TextLayer) {
                setActiveLayer(layer)
                listener?.onTextLayerDoubleTap(layer)
                return true
            }
            return false
        }
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            val layer = findTopLayerAt(e.x, e.y)
            if (layer != null && !layer.locked) {
                setActiveLayer(layer)
            } else {
                setActiveLayer(null)
            }
            return true
        }
    })

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    fun getLayers(): List<Layer> = layers.toList()
    fun getActiveLayer(): Layer? = activeLayer

    fun addImageLayer(bitmap: Bitmap, locked: Boolean = false): ImageLayer {
        val layer = ImageLayer(bitmap)
        layer.locked = locked
        fitLayerToCanvas(layer, 0.85f)
        layers.add(layer)
        if (!locked) setActiveLayer(layer) else invalidate()
        if (locked) {
            cropInitialized = false
            ensureCropRect()
        }
        invalidate()
        return layer
    }

    fun addTextLayer(text: String, color: Int, mode: TextStyleMode): TextLayer {
        val layer = TextLayer(text, color, mode)
        measureTextLayer(layer)
        // center in canvas
        val cx = width / 2f - layer.width / 2f
        val cy = height / 2f - layer.height / 2f
        layer.matrix.reset()
        layer.matrix.postTranslate(cx, cy)
        layers.add(layer)
        setActiveLayer(layer)
        invalidate()
        return layer
    }

    fun updateTextLayer(layer: TextLayer, text: String, color: Int, mode: TextStyleMode) {
        layer.text = text
        layer.textColor = color
        layer.styleMode = mode
        // preserve center
        val center = layer.centerPoint()
        measureTextLayer(layer)
        // rebuild matrix keeping center/scale/rotation roughly; simplest: keep translation but recenter
        val pts = floatArrayOf(layer.width / 2f, layer.height / 2f)
        layer.matrix.mapPoints(pts)
        val dx = center[0] - pts[0]
        val dy = center[1] - pts[1]
        layer.matrix.postTranslate(dx, dy)
        invalidate()
        listener?.onLayerTransformed()
    }

    fun setActiveLayer(layer: Layer?) {
        if (layer != null && layers.contains(layer)) {
            layers.remove(layer)
            layers.add(layer) // bring to front
        }
        if (activeLayer !== layer) {
            activeLayer = layer
            listener?.onActiveLayerChanged(layer)
        }
        invalidate()
    }

    fun deleteActiveLayer() {
        val l = activeLayer ?: return
        layers.remove(l)
        activeLayer = layers.lastOrNull()
        listener?.onActiveLayerChanged(activeLayer)
        invalidate()
    }

    fun clearLayers() {
        layers.clear()
        activeLayer = null
        invalidate()
    }

    fun exportStickerBitmap(size: Int = 512): Bitmap {
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val prevShow = showHandles
        showHandles = false
        ensureCropRect()
        val vw = width.coerceAtLeast(1).toFloat()
        val vh = height.coerceAtLeast(1).toFloat()
        canvas.save()
        if (cropEnabled && cropRect.width() > 1f && cropRect.height() > 1f) {
            val sx = size / cropRect.width()
            val sy = size / cropRect.height()
            canvas.scale(sx, sy)
            canvas.translate(-cropRect.left, -cropRect.top)
        } else {
            val scale = min(size / vw, size / vh)
            val ox = (size - vw * scale) / 2f
            val oy = (size - vh * scale) / 2f
            canvas.translate(ox, oy)
            canvas.scale(scale, scale)
        }
        for (layer in layers) {
            drawLayer(canvas, layer)
        }
        canvas.restore()
        showHandles = prevShow
        return out
    }

    fun saveStickerWebp(path: String, size: Int = 512): Boolean {
        return try {
            val bmp = exportStickerBitmap(size)
            java.io.FileOutputStream(path).use { fos ->
                @Suppress("DEPRECATION")
                bmp.compress(Bitmap.CompressFormat.WEBP, 95, fos)
            }
            bmp.recycle()
            true
        } catch (_: Exception) { false }
    }

    private fun fitLayerToCanvas(layer: Layer, fraction: Float) {
        val vw = width.coerceAtLeast(1).toFloat()
        val vh = height.coerceAtLeast(1).toFloat()
        if (vw <= 1f || vh <= 1f) {
            // defer until laid out
            post { fitLayerToCanvas(layer, fraction); invalidate() }
            return
        }
        val scale = min(vw * fraction / layer.width, vh * fraction / layer.height)
        val tx = (vw - layer.width * scale) / 2f
        val ty = (vh - layer.height * scale) / 2f
        layer.matrix.reset()
        layer.matrix.postScale(scale, scale)
        layer.matrix.postTranslate(tx, ty)
    }

    private fun measureTextLayer(layer: TextLayer) {
        val paint = makeTextPaint(layer)
        val lines = layer.text.ifEmpty { "Text" }.split("\n")
        var maxW = 0f
        val fm = paint.fontMetrics
        val lineH = (fm.descent - fm.ascent) * 1.15f
        for (line in lines) {
            maxW = max(maxW, paint.measureText(line))
        }
        val padX = layer.baseTextSize * 0.45f
        val padY = layer.baseTextSize * 0.35f
        layer.width = maxW + padX * 2f
        layer.height = lineH * lines.size + padY * 2f
    }

    private fun makeTextPaint(layer: TextLayer): TextPaint {
        return TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = layer.baseTextSize
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            color = when (layer.styleMode) {
                TextStyleMode.OUTLINE -> layer.textColor
                TextStyleMode.SOLID_PILL -> contrastingColor(layer.textColor)
                TextStyleMode.TRANSLUCENT_PILL -> contrastingColor(layer.textColor)
            }
            textAlign = Paint.Align.CENTER
            if (layer.styleMode == TextStyleMode.OUTLINE) {
                setShadowLayer(layer.baseTextSize * 0.03f, 0f, 0f, Color.argb(100, 0, 0, 0))
            }
        }
    }

    private fun contrastingColor(bg: Int): Int {
        val r = Color.red(bg); val g = Color.green(bg); val b = Color.blue(bg)
        val lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
        return if (lum > 0.55) Color.BLACK else Color.WHITE
    }

    private fun findTopLayerAt(x: Float, y: Float): Layer? {
        for (i in layers.indices.reversed()) {
            if (layers[i].contains(x, y)) return layers[i]
        }
        return null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        drawCheckerboard(canvas)
        for (layer in layers) {
            drawLayer(canvas, layer)
        }
        if (showHandles) {
            activeLayer?.let { if (!it.locked) drawHandles(canvas, it) }
        }
        if (cropEnabled) {
            ensureCropRect()
            drawCropOverlay(canvas)
        }
    }

    private fun ensureCropRect() {
        if (cropInitialized || width <= 0 || height <= 0) return
        val base = layers.firstOrNull { it is ImageLayer } as? ImageLayer
        if (base != null) {
            val corners = base.mappedCorners()
            val l = min(min(corners[0], corners[2]), min(corners[4], corners[6]))
            val t = min(min(corners[1], corners[3]), min(corners[5], corners[7]))
            val r = max(max(corners[0], corners[2]), max(corners[4], corners[6]))
            val b = max(max(corners[1], corners[3]), max(corners[5], corners[7]))
            cropRect.set(l, t, r, b)
            clampCropRect()
        } else {
            val pad = min(width, height) * 0.08f
            cropRect.set(pad, pad, width - pad, height - pad)
        }
        cropInitialized = true
    }

    private fun clampCropRect(minSize: Float = 80f * resources.displayMetrics.density / 2f) {
        val vw = width.coerceAtLeast(1).toFloat()
        val vh = height.coerceAtLeast(1).toFloat()
        val w = cropRect.width().coerceAtLeast(minSize).coerceAtMost(vw)
        val h = cropRect.height().coerceAtLeast(minSize).coerceAtMost(vh)
        val l = cropRect.left.coerceIn(0f, vw - w)
        val t = cropRect.top.coerceIn(0f, vh - h)
        cropRect.set(l, t, l + w, t + h)
    }

    private fun drawCropOverlay(canvas: Canvas) {
        val vw = width.toFloat(); val vh = height.toFloat()
        // dim outside crop
        canvas.drawRect(0f, 0f, vw, cropRect.top, cropDimPaint)
        canvas.drawRect(0f, cropRect.bottom, vw, vh, cropDimPaint)
        canvas.drawRect(0f, cropRect.top, cropRect.left, cropRect.bottom, cropDimPaint)
        canvas.drawRect(cropRect.right, cropRect.top, vw, cropRect.bottom, cropDimPaint)
        // border
        canvas.drawRect(cropRect, cropBorderPaint)
        // handles
        val pts = floatArrayOf(
            cropRect.left, cropRect.top,
            cropRect.right, cropRect.top,
            cropRect.right, cropRect.bottom,
            cropRect.left, cropRect.bottom
        )
        val hs = handleDrawSize / 2f
        for (i in 0 until 4) {
            val cx = pts[i * 2]; val cy = pts[i * 2 + 1]
            val r = RectF(cx - hs, cy - hs, cx + hs, cy + hs)
            canvas.drawRect(r, handleFillPaint)
            canvas.drawRect(r, handleStrokePaint)
        }
    }

    private fun cropHandleAt(x: Float, y: Float): Int {
        val pts = floatArrayOf(
            cropRect.left, cropRect.top,
            cropRect.right, cropRect.top,
            cropRect.right, cropRect.bottom,
            cropRect.left, cropRect.bottom
        )
        val hitR = handleSize * 1.8f
        for (i in 0 until 4) {
            if (abs(x - pts[i * 2]) <= hitR && abs(y - pts[i * 2 + 1]) <= hitR) return i
        }
        return -1
    }

    private fun cropContains(x: Float, y: Float): Boolean {
        val pad = handleSize * 1.5f
        return x >= cropRect.left - pad && x <= cropRect.right + pad && y >= cropRect.top - pad && y <= cropRect.bottom + pad
    }

    private fun drawCheckerboard(canvas: Canvas) {
        val size = 24f * resources.displayMetrics.density
        val light = Color.rgb(40, 40, 40)
        val dark = Color.rgb(28, 28, 28)
        val cols = ceil(width / size).toInt()
        val rows = ceil(height / size).toInt()
        val p = Paint()
        for (r in 0..rows) for (c in 0..cols) {
            p.color = if ((r + c) % 2 == 0) light else dark
            canvas.drawRect(c * size, r * size, (c + 1) * size, (r + 1) * size, p)
        }
    }

    private fun drawLayer(canvas: Canvas, layer: Layer) {
        canvas.save()
        canvas.concat(layer.matrix)
        when (layer) {
            is ImageLayer -> {
                canvas.drawBitmap(layer.bitmap, 0f, 0f, null)
            }
            is TextLayer -> {
                drawTextLayer(canvas, layer)
            }
        }
        canvas.restore()
    }

    private fun drawTextLayer(canvas: Canvas, layer: TextLayer) {
        val text = layer.text.ifEmpty { "Text" }
        val lines = text.split("\n")
        val paint = makeTextPaint(layer)
        val fm = paint.fontMetrics
        val lineH = (fm.descent - fm.ascent) * 1.15f
        val totalH = lineH * lines.size
        val padX = layer.baseTextSize * 0.45f
        val padY = layer.baseTextSize * 0.35f

        if (layer.styleMode == TextStyleMode.SOLID_PILL || layer.styleMode == TextStyleMode.TRANSLUCENT_PILL) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = layer.textColor
                alpha = if (layer.styleMode == TextStyleMode.TRANSLUCENT_PILL) 160 else 255
            }
            val rect = RectF(0f, 0f, layer.width, layer.height)
            canvas.drawRoundRect(rect, 28f * resources.displayMetrics.density / 2f + layer.baseTextSize * 0.2f, 28f * resources.displayMetrics.density / 2f + layer.baseTextSize * 0.2f, bgPaint)
        }

        val cx = layer.width / 2f
        var y = padY - fm.ascent
        for (line in lines) {
            if (layer.styleMode == TextStyleMode.OUTLINE) {
                // stroke
                val strokePaint = TextPaint(paint).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = layer.baseTextSize * 0.12f
                    strokeJoin = Paint.Join.ROUND
                    color = contrastingColor(layer.textColor)
                    setShadowLayer(0f, 0f, 0f, 0)
                }
                canvas.drawText(line, cx, y, strokePaint)
                canvas.drawText(line, cx, y, paint)
            } else {
                canvas.drawText(line, cx, y, paint)
            }
            y += lineH
        }
    }

    private fun drawHandles(canvas: Canvas, layer: Layer) {
        val corners = layer.mappedCorners()
        // border
        val path = Path().apply {
            moveTo(corners[0], corners[1])
            lineTo(corners[2], corners[3])
            lineTo(corners[4], corners[5])
            lineTo(corners[6], corners[7])
            close()
        }
        canvas.drawPath(path, borderPaint)
        // 4 corner handles
        for (i in 0 until 4) {
            val cx = corners[i * 2]
            val cy = corners[i * 2 + 1]
            val hs = handleDrawSize / 2f
            val rect = RectF(cx - hs, cy - hs, cx + hs, cy + hs)
            canvas.drawRect(rect, handleFillPaint)
            canvas.drawRect(rect, handleStrokePaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (gestureDetector.onTouchEvent(event)) return true
        val x = event.x; val y = event.y
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (cropEnabled) ensureCropRect()
                // Crop handles take priority
                if (cropEnabled) {
                    val ch = cropHandleAt(x, y)
                    if (ch >= 0) {
                        touchMode = TouchMode.CROP_HANDLE
                        activeHandleIndex = ch
                        cropDragStartRect.set(cropRect)
                        lastTouchX = x; lastTouchY = y
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                }

                // Text/non-locked layer handles
                val layer = activeLayer
                if (layer != null && !layer.locked) {
                    val handle = findHandle(layer, x, y)
                    if (handle >= 0) {
                        touchMode = TouchMode.HANDLE
                        activeHandleIndex = handle
                        dragStartMatrix.set(layer.matrix)
                        val center = layer.centerPoint()
                        dragCenterX = center[0]; dragCenterY = center[1]
                        dragStartDist = hypot(x - dragCenterX, y - dragCenterY).coerceAtLeast(1f)
                        dragStartAngle = atan2(y - dragCenterY, x - dragCenterX)
                        lastTouchX = x; lastTouchY = y
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                }

                val hit = findTopLayerAt(x, y)
                if (hit != null && !hit.locked) {
                    setActiveLayer(hit)
                    touchMode = TouchMode.DRAG
                    lastTouchX = x; lastTouchY = y
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }

                // If crop enabled and inside crop, drag crop; image stays fixed.
                if (cropEnabled && cropContains(x, y)) {
                    setActiveLayer(null)
                    touchMode = TouchMode.CROP_DRAG
                    cropDragStartRect.set(cropRect)
                    lastTouchX = x; lastTouchY = y
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }

                setActiveLayer(null)
                touchMode = TouchMode.NONE
            }
            MotionEvent.ACTION_MOVE -> {
                when (touchMode) {
                    TouchMode.CROP_DRAG -> {
                        val dx = x - lastTouchX
                        val dy = y - lastTouchY
                        cropRect.set(cropDragStartRect)
                        cropRect.offset(dx, dy)
                        clampCropRect()
                        invalidate()
                        return true
                    }
                    TouchMode.CROP_HANDLE -> {
                        val dx = x - lastTouchX
                        val dy = y - lastTouchY
                        val r = RectF(cropDragStartRect)
                        when (activeHandleIndex) {
                            0 -> { r.left += dx; r.top += dy }
                            1 -> { r.right += dx; r.top += dy }
                            2 -> { r.right += dx; r.bottom += dy }
                            3 -> { r.left += dx; r.bottom += dy }
                        }
                        // normalize
                        val left = min(r.left, r.right - 40f)
                        val top = min(r.top, r.bottom - 40f)
                        val right = max(r.right, r.left + 40f)
                        val bottom = max(r.bottom, r.top + 40f)
                        cropRect.set(left, top, right, bottom)
                        clampCropRect()
                        invalidate()
                        return true
                    }
                    TouchMode.DRAG -> {
                        val layer = activeLayer ?: return false
                        if (layer.locked) return false
                        val dx = x - lastTouchX
                        val dy = y - lastTouchY
                        layer.matrix.postTranslate(dx, dy)
                        lastTouchX = x; lastTouchY = y
                        invalidate()
                        listener?.onLayerTransformed()
                        return true
                    }
                    TouchMode.HANDLE -> {
                        val layer = activeLayer ?: return false
                        if (layer.locked) return false
                        val dist = hypot(x - dragCenterX, y - dragCenterY).coerceAtLeast(1f)
                        val angle = atan2(y - dragCenterY, x - dragCenterX)
                        val scale = dist / dragStartDist
                        val rotDeg = Math.toDegrees((angle - dragStartAngle).toDouble()).toFloat()
                        layer.matrix.set(dragStartMatrix)
                        val m = Matrix()
                        m.postTranslate(-dragCenterX, -dragCenterY)
                        m.postScale(scale, scale)
                        m.postRotate(rotDeg)
                        m.postTranslate(dragCenterX, dragCenterY)
                        layer.matrix.postConcat(m)
                        invalidate()
                        listener?.onLayerTransformed()
                        return true
                    }
                    else -> {}
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touchMode = TouchMode.NONE
                activeHandleIndex = -1
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return super.onTouchEvent(event)
    }

    private fun findHandle(layer: Layer, x: Float, y: Float): Int {
        val corners = layer.mappedCorners()
        val hitR = handleSize * 1.8f
        for (i in 0 until 4) {
            val cx = corners[i * 2]; val cy = corners[i * 2 + 1]
            if (abs(x - cx) <= hitR && abs(y - cy) <= hitR) return i
        }
        return -1
    }
}
