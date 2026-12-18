package com.example.drivershelper

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

class OverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var results: List<DetectionResult> = emptyList()
    private var frameWidth: Int = 1
    private var frameHeight: Int = 1

    private val boxPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 7f
        isAntiAlias = true
    }

    private val bgPaint = Paint().apply {
        style = Paint.Style.FILL
        isAntiAlias = true
    }

    private val textPaint = Paint().apply {
        color = Color.BLACK
        textSize = 38f
        isFakeBoldText = true
        isAntiAlias = true
    }

    private val textBounds = Rect()

    fun setResults(detections: List<DetectionResult>, imageWidth: Int, imageHeight: Int) {
        results = detections
        frameWidth = imageWidth
        frameHeight = imageHeight
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (results.isEmpty() || frameWidth <= 0 || frameHeight <= 0) return

        // Вычисляем реальную область картинки внутри PreviewView (fitCenter)
        val scale = min(width.toFloat() / frameWidth, height.toFloat() / frameHeight)
        val displayedW = frameWidth * scale
        val displayedH = frameHeight * scale
        val offsetX = (width - displayedW) / 2f
        val offsetY = (height - displayedH) / 2f

        for (det in results) {
            val color = when (det.signInfo.priority) {
                SignPriority.CRITICAL -> Color.rgb(255, 61, 0)   // Красный
                SignPriority.WARNING -> Color.rgb(255, 196, 0)   // Жёлтый
                SignPriority.INFO -> Color.rgb(0, 230, 118)      // Зелёный
            }
            boxPaint.color = color
            bgPaint.color = color

            val left = offsetX + det.bbox.left * displayedW
            val top = offsetY + det.bbox.top * displayedH
            val right = offsetX + det.bbox.right * displayedW
            val bottom = offsetY + det.bbox.bottom * displayedH

            canvas.drawRect(left, top, right, bottom, boxPaint)

            val label = "${det.signInfo.title} (${(det.score * 100).toInt()}%)"
            textPaint.getTextBounds(label, 0, label.length, textBounds)
            val pad = 10f
            val bgW = textBounds.width() + pad * 2
            val bgH = textBounds.height() + pad * 2

            val bgBottom = if (top - bgH >= 0f) top else top + bgH
            val bgTop = bgBottom - bgH

            canvas.drawRect(RectF(left, bgTop, left + bgW, bgBottom), bgPaint)
            canvas.drawText(label, left + pad, bgBottom - pad, textPaint)
        }
    }
}
