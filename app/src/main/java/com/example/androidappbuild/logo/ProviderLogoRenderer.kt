package com.example.androidappbuild.logo

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import kotlin.math.min

/**
 * Dynamically renders a translucent vector-style mobile provider logo onto a transparent ARGB bitmap.
 */
object ProviderLogoRenderer {
    fun render(
        spec: ProviderBrandSpec,
        widthPx: Int = 360,
        heightPx: Int = 360,
        alpha: Int = 72,
    ): Bitmap {
        val safeW = widthPx.coerceAtLeast(64)
        val safeH = heightPx.coerceAtLeast(64)
        val bitmap = createBitmap(safeW, safeH)
        val canvas = Canvas(bitmap)

        // Wrap all drawing in a single translucent layer so overlapping shapes share uniform alpha
        // while keeping the surrounding canvas completely transparent.
        val layer = canvas.saveLayerAlpha(
            0f,
            0f,
            safeW.toFloat(),
            safeH.toFloat(),
            alpha.coerceIn(0, 255),
        )

        val cx = safeW / 2f
        val cy = safeH / 2f
        val unit = min(safeW, safeH).toFloat()

        if (spec.style != EmblemStyle.NO_SERVICE && spec.style != EmblemStyle.AIRPLANE_MODE) {
            drawSoftHalo(canvas, cx, cy, unit * 0.49f, spec.primaryColor)
        }

        when (spec.style) {
            EmblemStyle.TMOBILE_MARK -> drawTMobileMark(canvas, cx, cy, unit, spec)
            EmblemStyle.VERIZON_CHECK -> drawVerizonCheck(canvas, cx, cy, unit, spec)
            EmblemStyle.ATT_GLOBE -> drawAttGlobe(canvas, cx, cy, unit, spec)
            EmblemStyle.GOOGLE_FI -> drawGoogleFiMark(canvas, cx, cy, unit, spec)
            EmblemStyle.SIGNAL_WAVES -> drawSignalWaves(canvas, cx, cy, unit, spec)
            EmblemStyle.SHIELD_MONOGRAM -> drawShieldMonogram(canvas, cx, cy, unit, spec)
            EmblemStyle.RING_MARK -> drawRingMark(canvas, cx, cy, unit, spec)
            EmblemStyle.SQUARE_MARK -> drawSquareMark(canvas, cx, cy, unit, spec)
            EmblemStyle.NO_SERVICE -> drawNoServiceMark(canvas, cx, cy, unit, spec)
            EmblemStyle.AIRPLANE_MODE -> drawAirplaneModeMark(canvas, cx, cy, unit, spec)
        }

        canvas.restoreToCount(layer)
        return bitmap
    }

    /**
     * Computes the tight bounding box of non-background pixels in [source], always trimming
     * transparent/nearly-transparent borders (`alpha <= 12`) and additionally trimming opaque
     * near-white outer margins when all four corners are opaque near-white.
     */
    internal fun trimWhitespaceBounds(source: Bitmap): Rect {
        val w = source.width
        val h = source.height
        if (source.isRecycled || w <= 0 || h <= 0) {
            return Rect(0, 0, w.coerceAtLeast(0), h.coerceAtLeast(0))
        }

        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)

        val trimNearWhite = isOpaqueNearWhite(pixels[0]) &&
            isOpaqueNearWhite(pixels[w - 1]) &&
            isOpaqueNearWhite(pixels[(h - 1) * w]) &&
            isOpaqueNearWhite(pixels[h * w - 1])

        var minX = w
        var minY = h
        var maxX = -1
        var maxY = -1

        for (y in 0 until h) {
            val rowOffset = y * w
            for (x in 0 until w) {
                val px = pixels[rowOffset + x]
                val isTrimmable = Color.alpha(px) <= TRIM_ALPHA_THRESHOLD ||
                    (trimNearWhite && isOpaqueNearWhite(px))
                if (!isTrimmable) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }

        if (maxX < minX || maxY < minY) {
            return Rect(0, 0, w, h)
        }

        val trimmedW = maxX - minX + 1
        val trimmedH = maxY - minY + 1
        if (trimmedW * 10 < w || trimmedH * 10 < h) {
            return Rect(0, 0, w, h)
        }
        return Rect(minX, minY, maxX + 1, maxY + 1)
    }

    /**
     * Scales a fetched remote logo onto a transparent ARGB_8888 canvas with uniform translucency,
     * trimming outer transparent/white padding to fill 100% of the widget bounds while preserving
     * aspect ratio, and applying a squircle clip mask to full-bleed opaque icons.
     */
    fun renderRemoteBitmap(
        source: Bitmap,
        widthPx: Int = 360,
        heightPx: Int = 360,
        alpha: Int = 72,
    ): Bitmap {
        val safeW = widthPx.coerceAtLeast(64)
        val safeH = heightPx.coerceAtLeast(64)
        val output = createBitmap(safeW, safeH)
        if (source.isRecycled || source.width <= 0 || source.height <= 0) {
            return output
        }

        val srcRect = trimWhitespaceBounds(source)
        val scale = min(
            safeW.toFloat() / srcRect.width().toFloat(),
            safeH.toFloat() / srcRect.height().toFloat(),
        )
        val dstW = srcRect.width() * scale
        val dstH = srcRect.height() * scale
        val left = (safeW - dstW) / 2f
        val top = (safeH - dstH) / 2f
        val dstRect = RectF(left, top, left + dstW, top + dstH)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            this.alpha = alpha.coerceIn(0, 255)
        }
        val canvas = Canvas(output)
        if (hasOpaqueCorners(source, srcRect)) {
            val cornerRadius = min(dstRect.width(), dstRect.height()) * SQUIRCLE_CORNER_RATIO
            val clipPath = Path().apply {
                addRoundRect(dstRect, cornerRadius, cornerRadius, Path.Direction.CW)
            }
            val saveCount = canvas.save()
            canvas.clipPath(clipPath)
            canvas.drawBitmap(source, srcRect, dstRect, paint)
            canvas.restoreToCount(saveCount)
        } else {
            canvas.drawBitmap(source, srcRect, dstRect, paint)
        }
        return output
    }

    /**
     * Converts [source] into a lighter, high-contrast greyscale ARGB_8888 copy while preserving
     * its exact alpha channel. Maps desaturated luminance `[0..255]` into `[135..237]` so dark
     * brand colors remain clearly legible on dark wallpapers without flattening internal contrast.
     */
    fun toGrayscale(source: Bitmap): Bitmap {
        if (source.isRecycled || source.width <= 0 || source.height <= 0) {
            return source
        }
        val output = createBitmap(source.width, source.height)
        val lift = ColorMatrix(
            floatArrayOf(
                0.40f, 0f, 0f, 0f, 135f,
                0f, 0.40f, 0f, 0f, 135f,
                0f, 0f, 0.40f, 0f, 135f,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
        val matrix = ColorMatrix().apply {
            setSaturation(0f)
            postConcat(lift)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(matrix)
        }
        Canvas(output).drawBitmap(source, 0f, 0f, paint)
        return output
    }

    private fun isOpaqueNearWhite(pixel: Int): Boolean =
        Color.alpha(pixel) >= OPAQUE_CORNER_ALPHA_THRESHOLD &&
            Color.red(pixel) >= NEAR_WHITE_CHANNEL_THRESHOLD &&
            Color.green(pixel) >= NEAR_WHITE_CHANNEL_THRESHOLD &&
            Color.blue(pixel) >= NEAR_WHITE_CHANNEL_THRESHOLD

    private fun hasOpaqueCorners(source: Bitmap, bounds: Rect): Boolean {
        if (bounds.width() <= 0 || bounds.height() <= 0) return false
        val left = bounds.left.coerceIn(0, source.width - 1)
        val top = bounds.top.coerceIn(0, source.height - 1)
        val right = (bounds.right - 1).coerceIn(0, source.width - 1)
        val bottom = (bounds.bottom - 1).coerceIn(0, source.height - 1)
        return Color.alpha(source.getPixel(left, top)) >= OPAQUE_CORNER_ALPHA_THRESHOLD &&
            Color.alpha(source.getPixel(right, top)) >= OPAQUE_CORNER_ALPHA_THRESHOLD &&
            Color.alpha(source.getPixel(left, bottom)) >= OPAQUE_CORNER_ALPHA_THRESHOLD &&
            Color.alpha(source.getPixel(right, bottom)) >= OPAQUE_CORNER_ALPHA_THRESHOLD
    }

    private fun drawSoftHalo(canvas: Canvas, cx: Float, cy: Float, radius: Float, color: Int) {
        val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx,
                cy,
                radius,
                intArrayOf(withAlpha(color, 130), withAlpha(color, 0)),
                floatArrayOf(0.25f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(cx, cy, radius, haloPaint)
    }

    private fun drawTMobileMark(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        unit: Float,
        spec: ProviderBrandSpec,
    ) {
        val u = unit * 1.30f
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = spec.primaryColor
            style = Paint.Style.FILL
        }

        val topY = cy - u * 0.34f
        val barH = u * 0.12f
        val barW = u * 0.62f
        val stemW = u * 0.14f
        val bottomY = cy + u * 0.34f

        // Top horizontal bar & central stem of the stylized T
        canvas.drawRoundRect(
            RectF(cx - barW / 2f, topY, cx + barW / 2f, topY + barH),
            u * 0.02f,
            u * 0.02f,
            fillPaint,
        )
        canvas.drawRoundRect(
            RectF(cx - stemW / 2f, topY, cx + stemW / 2f, bottomY),
            u * 0.02f,
            u * 0.02f,
            fillPaint,
        )
        // Base serif
        canvas.drawRoundRect(
            RectF(cx - u * 0.18f, bottomY - u * 0.08f, cx + u * 0.18f, bottomY),
            u * 0.02f,
            u * 0.02f,
            fillPaint,
        )

        // Signature flanking squares (■ T ■)
        val sqSize = u * 0.11f
        val sqTop = cy - u * 0.03f
        val leftX = cx - barW * 0.48f
        val rightX = cx + barW * 0.48f - sqSize
        canvas.drawRect(leftX, sqTop, leftX + sqSize, sqTop + sqSize, fillPaint)
        canvas.drawRect(rightX, sqTop, rightX + sqSize, sqTop + sqSize, fillPaint)
    }

    private fun drawVerizonCheck(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        unit: Float,
        spec: ProviderBrandSpec,
    ) {
        val u = unit * 1.18f
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = spec.primaryColor
            style = Paint.Style.STROKE
            strokeWidth = u * 0.11f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val path = Path().apply {
            moveTo(cx - u * 0.34f, cy - u * 0.04f)
            lineTo(cx - u * 0.10f, cy + u * 0.28f)
            lineTo(cx + u * 0.36f, cy - u * 0.30f)
        }
        canvas.drawPath(path, strokePaint)
    }

    private fun drawAttGlobe(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        unit: Float,
        spec: ProviderBrandSpec,
    ) {
        val r = unit * 0.45f
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = spec.primaryColor
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, r, fillPaint)

        val stripePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = spec.secondaryColor
            style = Paint.Style.STROKE
            strokeWidth = unit * 0.068f
            strokeCap = Paint.Cap.ROUND
        }
        for (offset in floatArrayOf(-0.55f, -0.2f, 0.15f, 0.5f)) {
            val y = cy + r * offset
            val halfSpan = kotlin.math.sqrt((r * r - (y - cy) * (y - cy)).coerceAtLeast(0f)) * 0.92f
            canvas.drawLine(cx - halfSpan, y, cx + halfSpan, y, stripePaint)
        }
    }

    private fun drawGoogleFiMark(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        unit: Float,
        spec: ProviderBrandSpec,
    ) {
        val u = unit * 1.12f
        val palette = intArrayOf(
            0xFF4285F4.toInt(),
            0xFFEA4335.toInt(),
            0xFFFBBC05.toInt(),
            0xFF34A853.toInt(),
        )
        val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = u * 0.07f
            strokeCap = Paint.Cap.ROUND
        }
        val radii = floatArrayOf(u * 0.42f, u * 0.32f, u * 0.22f)
        radii.forEachIndexed { idx, radius ->
            arcPaint.color = palette[idx % palette.size]
            val box = RectF(cx - radius, cy - radius + u * 0.10f, cx + radius, cy + radius + u * 0.10f)
            canvas.drawArc(box, 210f, 120f, false, arcPaint)
        }
        drawCenteredMonogram(canvas, cx, cy + u * 0.16f, u * 0.24f, spec.monogram, palette[3])
    }

    private fun drawSignalWaves(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        unit: Float,
        spec: ProviderBrandSpec,
    ) {
        val u = unit * 1.12f
        val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = spec.primaryColor
            style = Paint.Style.STROKE
            strokeWidth = u * 0.065f
            strokeCap = Paint.Cap.ROUND
        }
        val baseY = cy + u * 0.24f
        for (i in 1..3) {
            val r = u * (0.15f * i)
            val box = RectF(cx - r, baseY - r, cx + r, baseY + r)
            arcPaint.color = if (i % 2 == 1) spec.primaryColor else spec.secondaryColor
            canvas.drawArc(box, 215f, 110f, false, arcPaint)
        }
        drawCenteredMonogram(canvas, cx, cy + u * 0.22f, u * 0.22f, spec.monogram, spec.primaryColor)
    }

    private fun drawShieldMonogram(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        unit: Float,
        spec: ProviderBrandSpec,
    ) {
        val u = unit * 1.16f
        val shield = Path().apply {
            moveTo(cx, cy - u * 0.38f)
            lineTo(cx + u * 0.32f, cy - u * 0.24f)
            lineTo(cx + u * 0.28f, cy + u * 0.10f)
            quadTo(cx + u * 0.20f, cy + u * 0.30f, cx, cy + u * 0.40f)
            quadTo(cx - u * 0.20f, cy + u * 0.30f, cx - u * 0.28f, cy + u * 0.10f)
            lineTo(cx - u * 0.32f, cy - u * 0.24f)
            close()
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = spec.primaryColor
            style = Paint.Style.FILL
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = spec.secondaryColor
            style = Paint.Style.STROKE
            strokeWidth = u * 0.04f
        }
        canvas.drawPath(shield, fillPaint)
        canvas.drawPath(shield, borderPaint)
        drawCenteredMonogram(canvas, cx, cy + u * 0.02f, u * 0.26f, spec.monogram, 0xFFFFFFFF.toInt())
    }

    private fun drawRingMark(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        unit: Float,
        spec: ProviderBrandSpec,
    ) {
        val u = unit * 1.24f
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = spec.primaryColor
            style = Paint.Style.STROKE
            strokeWidth = u * 0.09f
        }
        canvas.drawCircle(cx, cy, u * 0.32f, ringPaint)

        val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = spec.secondaryColor
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, u * 0.21f, innerPaint)
        drawCenteredMonogram(canvas, cx, cy, u * 0.22f, spec.monogram, 0xFFFFFFFF.toInt())
    }

    private fun drawSquareMark(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        unit: Float,
        spec: ProviderBrandSpec,
    ) {
        val half = unit * 0.44f
        val rect = RectF(cx - half, cy - half, cx + half, cy + half)
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = spec.primaryColor
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(rect, unit * 0.15f, unit * 0.15f, fillPaint)
        drawCenteredMonogram(canvas, cx, cy, unit * 0.36f, spec.monogram, 0xFFFFFFFF.toInt())
    }

    private fun drawNoServiceMark(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        unit: Float,
        spec: ProviderBrandSpec,
    ) {
        val radius = unit * 0.43f
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = spec.secondaryColor
            style = Paint.Style.STROKE
            strokeWidth = unit * 0.10f
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawCircle(cx, cy, radius, strokePaint)
        val diagOffset = radius * 0.7071f
        canvas.drawLine(
            cx - diagOffset,
            cy - diagOffset,
            cx + diagOffset,
            cy + diagOffset,
            strokePaint,
        )
    }

    private fun drawAirplaneModeMark(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        unit: Float,
        spec: ProviderBrandSpec,
    ) {
        val u = unit * 1.18f
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = spec.secondaryColor
            style = Paint.Style.FILL
        }
        val airplane = Path().apply {
            // Nose
            moveTo(cx, cy - u * 0.38f)
            quadTo(cx + u * 0.055f, cy - u * 0.38f, cx + u * 0.055f, cy - u * 0.30f)
            // Upper fuselage to right main wing
            lineTo(cx + u * 0.055f, cy - u * 0.13f)
            lineTo(cx + u * 0.38f, cy + u * 0.06f)
            lineTo(cx + u * 0.38f, cy + u * 0.14f)
            lineTo(cx + u * 0.055f, cy + u * 0.04f)
            // Lower fuselage to right tail stabilizer
            lineTo(cx + u * 0.055f, cy + u * 0.23f)
            lineTo(cx + u * 0.16f, cy + u * 0.31f)
            lineTo(cx + u * 0.16f, cy + u * 0.37f)
            // Tail center notch
            lineTo(cx, cy + u * 0.32f)
            // Left tail stabilizer
            lineTo(cx - u * 0.16f, cy + u * 0.37f)
            lineTo(cx - u * 0.16f, cy + u * 0.31f)
            lineTo(cx - u * 0.055f, cy + u * 0.23f)
            // Lower fuselage to left main wing
            lineTo(cx - u * 0.055f, cy + u * 0.04f)
            lineTo(cx - u * 0.38f, cy + u * 0.14f)
            lineTo(cx - u * 0.38f, cy + u * 0.06f)
            lineTo(cx - u * 0.055f, cy - u * 0.13f)
            // Upper fuselage back to nose
            lineTo(cx - u * 0.055f, cy - u * 0.30f)
            quadTo(cx - u * 0.055f, cy - u * 0.38f, cx, cy - u * 0.38f)
            close()
        }
        canvas.drawPath(airplane, fillPaint)
    }

    private fun drawCenteredMonogram(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        textSizePx: Float,
        text: String,
        color: Int,
    ) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = textSizePx
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val metrics = paint.fontMetrics
        val baselineY = cy - (metrics.ascent + metrics.descent) / 2f
        canvas.drawText(text, cx, baselineY, paint)
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or ((alpha.coerceIn(0, 255)) shl 24)

    private const val TRIM_ALPHA_THRESHOLD = 12
    private const val NEAR_WHITE_CHANNEL_THRESHOLD = 242
    private const val OPAQUE_CORNER_ALPHA_THRESHOLD = 245
    private const val SQUIRCLE_CORNER_RATIO = 0.22f
}
