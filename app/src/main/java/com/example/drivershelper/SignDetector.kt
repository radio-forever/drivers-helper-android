package com.example.drivershelper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.max
import kotlin.math.min

data class DetectionResult(
    val bbox: RectF,          // Координаты в диапазоне [0..1] относительно исходного кадра
    val classId: Int,
    val score: Float,
    val signInfo: RoadSignInfo
)

class SignDetector(
    context: Context,
    modelAssetName: String = "best_w8a32.tflite",
    private val confThreshold: Float = 0.45f,
    private val iouThreshold: Float = 0.45f
) {
    private val interpreter: Interpreter
    private val inputSize = 640
    private val numClasses = 22
    private val numAnchors = 8400

    // Буфер под входной тензор Float32 NCHW: 1 * 3 * 640 * 640 * 4 байта
    private val inputBuffer: ByteBuffer = ByteBuffer
        .allocateDirect(1 * 3 * inputSize * inputSize * 4)
        .order(ByteOrder.nativeOrder())

    private val intValues = IntArray(inputSize * inputSize)
    private val letterboxBitmap = Bitmap.createBitmap(inputSize, inputSize, Bitmap.Config.ARGB_8888)
    private val letterboxCanvas = Canvas(letterboxBitmap)
    private val letterboxPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    // Выходной буфер: [1][4 + 22][8400]
    private val outputArray = Array(1) { Array(4 + numClasses) { FloatArray(numAnchors) } }

    init {
        val options = Interpreter.Options().apply {
            setNumThreads(4) // Оптимально для производительных ядер Google Tensor в Pixel 6a
            setUseXNNPACK(true)
        }
        interpreter = Interpreter(loadModelFile(context, modelAssetName), options)
    }

    private fun loadModelFile(context: Context, assetName: String): MappedByteBuffer {
        val fileDescriptor = context.assets.openFd(assetName)
        FileInputStream(fileDescriptor.fileDescriptor).use { inputStream ->
            val fileChannel = inputStream.channel
            return fileChannel.map(
                FileChannel.MapMode.READ_ONLY,
                fileDescriptor.startOffset,
                fileDescriptor.declaredLength
            )
        }
    }

    fun detect(bitmap: Bitmap): Pair<List<DetectionResult>, Long> {
        val startTime = System.currentTimeMillis()

        // 1. Letterbox-ресайз до 640x640 с сохранением пропорций (серые поля 114,114,114)
        val srcW = bitmap.width
        val srcH = bitmap.height
        val scale = min(inputSize.toFloat() / srcW, inputSize.toFloat() / srcH)
        val newW = (srcW * scale).toInt()
        val newH = (srcH * scale).toInt()
        val padX = (inputSize - newW) / 2f
        val padY = (inputSize - newH) / 2f

        letterboxCanvas.drawColor(Color.rgb(114, 114, 114))
        val destRect = RectF(padX, padY, padX + newW, padY + newH)
        letterboxCanvas.drawBitmap(bitmap, null, destRect, letterboxPaint)

        // 2. Упаковка в NCHW (сначала весь канал R, затем G, затем B) и нормализация [0..1]
        letterboxBitmap.getPixels(intValues, 0, inputSize, 0, 0, inputSize, inputSize)
        inputBuffer.rewind()
        val floatBuffer = inputBuffer.asFloatBuffer()
        val channelSize = inputSize * inputSize

        for (i in 0 until channelSize) {
            val px = intValues[i]
            floatBuffer.put(i, ((px shr 16) and 0xFF) / 255.0f)                 // R
            floatBuffer.put(channelSize + i, ((px shr 8) and 0xFF) / 255.0f)    // G
            floatBuffer.put(channelSize * 2 + i, (px and 0xFF) / 255.0f)        // B
        }

        // 3. Запуск нейросети
        interpreter.run(inputBuffer, outputArray)

        // 4. Парсинг выходного тензора [1][26][8400]
        val raw = outputArray[0]
        val candidates = ArrayList<DetectionResult>()

        for (a in 0 until numAnchors) {
            var maxScore = 0f
            var bestClass = -1
            for (c in 0 until numClasses) {
                val score = raw[4 + c][a]
                if (score > maxScore) {
                    maxScore = score
                    bestClass = c
                }
            }

            if (maxScore >= confThreshold && bestClass >= 0) {
                // Координаты в YOLOv8 TFLite могут быть нормализованы [0..1] или в пикселях [0..640]
                var cx = raw[0][a]
                var cy = raw[1][a]
                var w = raw[2][a]
                var h = raw[3][a]

                if (cx <= 1.5f && w <= 1.5f) {
                    cx *= inputSize
                    cy *= inputSize
                    w *= inputSize
                    h *= inputSize
                }

                // Переводим из координат letterbox 640x640 в нормализованные [0..1] исходного кадра
                val x1 = ((cx - w / 2f) - padX) / newW
                val y1 = ((cy - h / 2f) - padY) / newH
                val x2 = ((cx + w / 2f) - padX) / newW
                val y2 = ((cy + h / 2f) - padY) / newH

                val clampedRect = RectF(
                    x1.coerceIn(0f, 1f),
                    y1.coerceIn(0f, 1f),
                    x2.coerceIn(0f, 1f),
                    y2.coerceIn(0f, 1f)
                )

                if (clampedRect.width() > 0f && clampedRect.height() > 0f) {
                    candidates.add(
                        DetectionResult(
                            bbox = clampedRect,
                            classId = bestClass,
                            score = maxScore,
                            signInfo = GostSignMapper.getSign(bestClass)
                        )
                    )
                }
            }
        }

        val finalResults = applyNMS(candidates)
        val elapsedMs = System.currentTimeMillis() - startTime
        return Pair(finalResults, elapsedMs)
    }

    private fun applyNMS(boxes: List<DetectionResult>): List<DetectionResult> {
        val sorted = boxes.sortedByDescending { it.score }
        val selected = ArrayList<DetectionResult>()

        for (candidate in sorted) {
            var keep = true
            for (existing in selected) {
                if (calculateIoU(candidate.bbox, existing.bbox) > iouThreshold) {
                    keep = false
                    break
                }
            }
            if (keep) selected.add(candidate)
        }
        return selected
    }

    private fun calculateIoU(a: RectF, b: RectF): Float {
        val interLeft = max(a.left, b.left)
        val interTop = max(a.top, b.top)
        val interRight = min(a.right, b.right)
        val interBottom = min(a.bottom, b.bottom)

        val interArea = max(0f, interRight - interLeft) * max(0f, interBottom - interTop)
        val areaA = a.width() * a.height()
        val areaB = b.width() * b.height()
        return interArea / (areaA + areaB - interArea + 1e-6f)
    }

    fun close() {
        interpreter.close()
    }
}
