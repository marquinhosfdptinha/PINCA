package com.pinca

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Bundle
import android.os.SystemClock
import android.util.Size
import android.view.Gravity
import android.view.WindowManager
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private lateinit var preview: PreviewView
    private lateinit var overlay: OverlayView
    private val executor = Executors.newSingleThreadExecutor()
    private var landmarker: HandLandmarker? = null // usado só no executor
    @Volatile private var busy = false
    private var lastTs = 0L
    private var gpu = false

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) startCamera() else Toast.makeText(this, "PINCA precisa da câmera", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FIT_CENTER }
        overlay = OverlayView(this)
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER }
        fun button(label: String, action: (Button) -> Unit) = Button(this).also { b ->
            b.text = label
            b.setOnClickListener { action(b) }
            bar.addView(b)
        }
        button("+ Cubo") { overlay.addCube() }
        button("Reset") { overlay.reset() }
        button("CPU") { b ->
            gpu = !gpu
            b.text = if (gpu) "GPU" else "CPU"
            createLandmarker(gpu)
        }
        setContentView(FrameLayout(this).apply {
            addView(preview)
            addView(this@MainActivity.overlay)
            addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        })
        createLandmarker(false)
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
        else permission.launch(Manifest.permission.CAMERA)
    }

    private fun createLandmarker(useGpu: Boolean) = executor.execute {
        landmarker?.close()
        landmarker = null
        busy = false
        try {
            val base = BaseOptions.builder().setModelAssetPath("hand_landmarker.task")
                .setDelegate(if (useGpu) Delegate.GPU else Delegate.CPU).build()
            val options = HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(base)
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setNumHands(1)
                .setResultListener { result, image ->
                    busy = false
                    val latency = SystemClock.uptimeMillis() - result.timestampMs()
                    val w = image.width
                    val h = image.height
                    val points = result.landmarks().firstOrNull()?.let { list ->
                        FloatArray(42) { i -> if (i % 2 == 0) list[i / 2].x() * w else list[i / 2].y() * h }
                    }
                    runOnUiThread { overlay.update(points, w, h, latency) }
                }
                .setErrorListener { busy = false }
                .build()
            landmarker = HandLandmarker.createFromOptions(this, options)
        } catch (e: Exception) {
            runOnUiThread { Toast.makeText(this, "Falha no rastreador: ${e.message}", Toast.LENGTH_LONG).show() }
        }
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val selector = ResolutionSelector.Builder()
                .setResolutionStrategy(ResolutionStrategy(Size(640, 480),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                .build()
            val view = Preview.Builder().setResolutionSelector(selector).build()
            view.setSurfaceProvider(preview.surfaceProvider)
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(selector)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
            analysis.setAnalyzer(executor, ::analyze)
            val provider = future.get()
            provider.unbindAll()
            provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, view, analysis)
        }, mainExecutor)
    }

    private fun analyze(proxy: ImageProxy) {
        proxy.use {
            val tracker = landmarker ?: return
            val now = SystemClock.uptimeMillis()
            if (busy && now - lastTs < 500) return
            val matrix = Matrix().apply { postRotate(it.imageInfo.rotationDegrees.toFloat()) }
            val raw = it.toBitmap()
            val bitmap = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
            busy = true
            lastTs = maxOf(now, lastTs + 1)
            tracker.detectAsync(BitmapImageBuilder(bitmap).build(), lastTs)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.execute { landmarker?.close(); landmarker = null }
        executor.shutdown()
    }
}
