package com.example.drivershelper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.util.Log
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import org.tensorflow.lite.gpu.GpuDelegateFactory
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.max
import kotlin.math.min

data class DetectionResult(
    val bbox: RectF,
    val classId: Int,
    val score: Float,
    val signInfo: RoadSignInfo
)

class SignDetector(
    context: Context,
    modelAssetName: String = "best.tflite",
    @Volatile var confThreshold: Float = 0.45f,
    private val iouThreshold: Float = 0.45f
) {
    private val interpreter: Interpreter
    private var gpuDelegate: GpuDelegate? = null
    val activeBackend: String

    // Блокировка и флаг для безопасного закрытия при повороте экрана
    private val lock = Any()
    @Volatile
    private var isClosed = false

    private val inputSize = 640
    private val numClasses = 22
    private val numAnchors = 8400

    private val inputBuffer: ByteBuffer = ByteBuffer
        .allocateDirect(1 * 3 * inputSize * inputSize * 4)
        .order(ByteOrder.nativeOrder())

    private val floatArray = FloatArray(3 * inputSize * inputSize)
    private val intValues = IntArray(inputSize * inputSize)

    private val letterboxBitmap = Bitmap.createBitmap(inputSize, inputSize, Bitmap.Config.ARGB_8888)
    private val letterboxCanvas = Canvas(letterboxBitmap)
    private val letterboxPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    private val outputArray = Array(1) { Array(4 + numClasses) { FloatArray(numAnchors) } }

    init {
        val compatList = CompatibilityList()
        val options = Interpreter.Options()

        if (compatList.isDelegateSupportedOnThisDevice) {
            val delegateOptions = compatList.bestOptionsForThisDevice.apply {
                inferencePreference = GpuDelegateFactory.Options.INFERENCE_PREFERENCE_SUSTAINED_SPEED
                isPrecisionLossAllowed = true
            }
            gpuDelegate = GpuDelegate(delegateOptions)
            options.addDelegate(gpuDelegate)
            activeBackend = "GPU (${getGpuRendererName()})"
        } else {
            options.setNumThreads(4)
            options.setUseXNNPACK(true)
            activeBackend = "CPU (XNNPACK)"
        }

        interpreter = Interpreter(loadModelFile(context, modelAssetName), options)
        Log.i("SignDetector", "Активный ускоритель: $activeBackend")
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

    // Возвращаем Triple: (результаты, время мс, реальные ширина и высота после поворота)
    fun detect(rawBitmap: Bitmap, rotationDegrees: Int): Triple<List<DetectionResult>, Long, Pair<Int, Int>> {
        synchronized(lock) {
            if (isClosed) {
                return Triple(emptyList(), 0L, Pair(rawBitmap.width, rawBitmap.height))
            }

            val startTime = System.currentTimeMillis()

            // Поворачиваем кадр, если сенсор камеры повернут относительно экрана
            val bitmap = if (rotationDegrees != 0) {
                val matrix = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
                Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, true)
            } else {
                rawBitmap
            }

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

            if (bitmap !== rawBitmap) {
                bitmap.recycle()
            }

            letterboxBitmap.getPixels(intValues, 0, inputSize, 0, 0, inputSize, inputSize)
            val channelSize = inputSize * inputSize
            val inv255 = 1.0f / 255.0f

            for (i in 0 until channelSize) {
                val px = intValues[i]
                floatArray[i] = ((px shr 16) and 0xFF) * inv255
                floatArray[channelSize + i] = ((px shr 8) and 0xFF) * inv255
                floatArray[channelSize * 2 + i] = (px and 0xFF) * inv255
            }

            inputBuffer.rewind()
            inputBuffer.asFloatBuffer().put(floatArray)

            interpreter.run(inputBuffer, outputArray)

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
            return Triple(finalResults, elapsedMs, Pair(srcW, srcH))
        }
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

    private fun getGpuRendererName(): String {
        return try {
            val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val version = IntArray(2)
            EGL14.eglInitialize(display, version, 0, version, 1)

            val configAttribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, numConfigs, 0)

            val contextAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            val context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, contextAttribs, 0)

            val surfaceAttribs = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
            val surface = EGL14.eglCreatePbufferSurface(display, configs[0], surfaceAttribs, 0)

            EGL14.eglMakeCurrent(display, surface, surface, context)
            val renderer = GLES20.glGetString(GLES20.GL_RENDERER) ?: "Unknown"

            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, surface)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglTerminate(display)
            renderer
        } catch (e: Exception) {
            "Unknown"
        }
    }
    fun close() {
        synchronized(lock) {
            if (!isClosed) {
                isClosed = true
                interpreter.close()
                gpuDelegate?.close()
            }
        }
    }
}