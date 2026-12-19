package com.example.drivershelper

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import com.example.drivershelper.databinding.ActivityMainBinding
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var binding: ActivityMainBinding
    private lateinit var detector: SignDetector
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private var cameraProvider: ProcessCameraProvider? = null

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val lastSpokenMap = mutableMapOf<Int, Long>()
    private val speakCooldownMs = 8000L

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) startCamera()
        else Toast.makeText(this, "Нужен доступ к камере!", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        tts = TextToSpeech(this, this)

        val prefs = getSharedPreferences("drivers_helper_prefs", MODE_PRIVATE)
        val savedConf = prefs.getFloat("conf_threshold", 0.45f)

        detector = SignDetector(this, confThreshold = savedConf)

        binding.sliderConf.value = savedConf
        binding.tvConfValue.text = "Порог уверенности: ${(savedConf * 100).toInt()}%"

        binding.sliderConf.addOnChangeListener { _, value, _ ->
            detector.confThreshold = value
            binding.tvConfValue.text = "Порог уверенности: ${(value * 100).toInt()}%"
            prefs.edit().putFloat("conf_threshold", value).apply()
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            requestPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val res = tts?.setLanguage(Locale("ru", "RU"))
            ttsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
        }
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            if (isDestroyed || isFinishing) return@addListener

            val provider = cameraProviderFuture.get()
            cameraProvider = provider

            val preview = Preview.Builder().build().also {
                it.surfaceProvider = binding.viewFinder.surfaceProvider
            }

            val imageAnalyzer = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
                .also { analysis ->
                    analysis.setAnalyzer(cameraExecutor) { imageProxy ->
                        try {
                            val rotationDegrees = imageProxy.imageInfo.rotationDegrees
                            val bitmap = imageProxy.toBitmap()
                            val (detections, inferenceMs, frameSize) = detector.detect(bitmap, rotationDegrees)

                            runOnUiThread {
                                if (isDestroyed || isFinishing) return@runOnUiThread

                                val fps = if (inferenceMs > 0) 1000f / inferenceMs else 0f
                                binding.tvStats.text = String.format(
                                    Locale.US,
                                    "%s | %d мс (%.1f FPS) | Знаков: %d",
                                    detector.activeBackend, inferenceMs, fps, detections.size
                                )
                                binding.overlayView.setResults(detections, frameSize.first, frameSize.second)

                                if (binding.switchVoice.isChecked && detections.isNotEmpty()) {
                                    announceSigns(detections)
                                }
                            }
                        } catch (e: Exception) {
                            e.printStackTrace()
                        } finally {
                            imageProxy.close()
                        }
                    }
                }

            try {
                provider.unbindAll()
                provider.bindToLifecycle(
                    this, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageAnalyzer
                )
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun announceSigns(detections: List<DetectionResult>) {
        if (!ttsReady) return
        val now = System.currentTimeMillis()
        val topSign = detections.minByOrNull { it.signInfo.priority.ordinal } ?: return
        val lastTime = lastSpokenMap[topSign.classId] ?: 0L

        if (now - lastTime >= speakCooldownMs) {
            lastSpokenMap[topSign.classId] = now
            tts?.speak(topSign.signInfo.title, TextToSpeech.QUEUE_ADD, null, "sign_${topSign.classId}")
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraProvider?.unbindAll()
        cameraExecutor.shutdown()
        detector.close()
        tts?.stop()
        tts?.shutdown()
    }
}