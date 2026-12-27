package com.pinca

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.util.Range
import android.view.Choreographer
import androidx.camera.camera2.interop.Camera2Interop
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
    private var lastTs = 0L
    private var twoHands = false
    private val motion = Motion()
    private var gx = 0f
    private var gy = 9.8f

    // acelerômetro: mede a inclinação lateral pela gravidade
    private val gravity = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            gx += 0.15f * (e.values[0] - gx)
            gy += 0.15f * (e.values[1] - gy)
            // com o celular quase deitado a inclinação não é confiável
            if (gx * gx + gy * gy > 16f) overlay.tilt(kotlin.math.atan2(gx, gy))
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }
    private var cameraFrames = 0 // thread principal
    private var screenFrames = 0
    private var mark = 0L

    private val tick = object : Choreographer.FrameCallback {
        override fun doFrame(nanos: Long) {
            screenFrames++
            val now = SystemClock.uptimeMillis()
            if (now - mark >= 1000) {
                overlay.rates((cameraFrames * 1000 / (now - mark)).toInt(), (screenFrames * 1000 / (now - mark)).toInt())
                cameraFrames = 0
                screenFrames = 0
                mark = now
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) startCamera() else Toast.makeText(this, "pinca precisa da câmera", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FIT_CENTER }
        overlay = OverlayView(this)
        val bar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        var row = LinearLayout(this)
        fun newRow() { row = LinearLayout(this); bar.addView(row) }
        fun button(label: String, action: (Button) -> Unit) = Button(this).also { b ->
            b.text = label
            b.isAllCaps = false
            b.textSize = 12f
            b.setOnClickListener { action(b) }
            row.addView(b, LinearLayout.LayoutParams(0, -2, 1f))
        }
        val types = arrayOf("Cubo", "Pirâmide", "Bloco")
        newRow()
        button("+ Forma") { overlay.addShape() }
        button("Cubo") { b ->
            overlay.nextType = (overlay.nextType + 1) % 3
            b.text = types[overlay.nextType]
        }
        button("Cor") { overlay.nextColor() }
        button("Travar") { overlay.toggleLock() }
        button("Desfazer") { overlay.undo() }
        newRow()
        button("Reset") { overlay.reset() }
        button("Física: não") { b -> b.text = if (overlay.togglePhysics()) "Física: sim" else "Física: não" }
        button("1 mão") { b ->
            twoHands = !twoHands
            b.text = if (twoHands) "2 mãos" else "1 mão"
            createLandmarker()
        }
        button("Mão 3D") { b -> b.text = if (overlay.toggleHand()) "Mão 3D" else "Esqueleto" }
        button("Fixo") { b -> b.text = if (overlay.toggleAnchor()) "Fixo" else "Solto" }
        button("?") { tutorial() }
        newRow()
        button("Girar: não") { b -> b.text = if (overlay.toggleRotate()) "Girar: sim" else "Girar: não" }
        button("Linha: não") { b -> b.text = if (overlay.toggleLine()) "Linha: sim" else "Linha: não" }
        button("Apagar linhas") { overlay.clearLines() }
        setContentView(FrameLayout(this).apply {
            addView(preview)
            addView(this@MainActivity.overlay)
            addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        })
        createLandmarker()
        val prefs = getSharedPreferences("pinca", MODE_PRIVATE)
        if (!prefs.getBoolean("visto", false)) {
            tutorial()
            prefs.edit().putBoolean("visto", true).apply()
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
        else permission.launch(Manifest.permission.CAMERA)
    }

    private fun tutorial() {
        android.app.AlertDialog.Builder(this).setTitle("Como usar")
            .setMessage("Junte polegar e indicador sobre uma forma para pegar. Abra para soltar.\n\n" +
                "Aproxime ou afaste a mão para mudar o tamanho. Gire o pulso para girar.\n\n" +
                "Solte no X para apagar, ou perto de outra forma para encaixar.\n\n" +
                "Com 2 mãos: pince com a segunda para redimensionar e girar.")
            .setPositiveButton("OK", null).show()
    }

    // só GPU, modo VIDEO: criado e usado na mesma thread
    private fun createLandmarker() = executor.execute {
        try {
            landmarker?.close()
            landmarker = null
            val base = BaseOptions.builder().setModelAssetPath("hand_landmarker.task")
                .setDelegate(Delegate.GPU).build()
            val options = HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(base)
                .setRunningMode(RunningMode.VIDEO)
                .setNumHands(if (twoHands) 2 else 1)
                .build()
            landmarker = HandLandmarker.createFromOptions(this, options)
        } catch (e: Exception) {
            fail("GPU falhou: ${e.message}")
        }
    }

    private fun fail(message: String) = runOnUiThread { overlay.fail(message) }

    override fun onResume() {
        super.onResume()
        mark = SystemClock.uptimeMillis()
        cameraFrames = 0
        screenFrames = 0
        Choreographer.getInstance().postFrameCallback(tick)
        val sensors = getSystemService(SensorManager::class.java)
        sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sensors.registerListener(gravity, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    override fun onPause() {
        Choreographer.getInstance().removeFrameCallback(tick)
        getSystemService(SensorManager::class.java).unregisterListener(gravity)
        overlay.save()
        super.onPause()
    }

    /** Maior faixa até 60 FPS que a câmera frontal anuncia, com o piso mais alto. */
    private fun bestRange(): Range<Int>? {
        val manager = getSystemService(CameraManager::class.java)
        val id = manager.cameraIdList.firstOrNull {
            manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) ==
                CameraCharacteristics.LENS_FACING_FRONT
        } ?: return null
        return manager.getCameraCharacteristics(id)
            .get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.filter { it.upper <= 60 }
            ?.maxWithOrNull(compareBy<Range<Int>> { it.upper }.thenBy { it.lower })
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val selector = ResolutionSelector.Builder()
                .setResolutionStrategy(ResolutionStrategy(Size(640, 480),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                .build()
            val small = ResolutionSelector.Builder()
                .setResolutionStrategy(ResolutionStrategy(Size(320, 240),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                .build()
            val builder = Preview.Builder().setResolutionSelector(selector)
            val interop = Camera2Interop.Extender(builder)
            bestRange()?.let { interop.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
            interop.setSessionCaptureCallback(object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult
                ) {
                    if (result.get(CaptureResult.SENSOR_TIMESTAMP) != null) runOnUiThread { cameraFrames++ }
                }
            })
            val view = builder.build()
            view.setSurfaceProvider(preview.surfaceProvider)
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(small)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
            analysis.setAnalyzer(executor, ::analyze)
            val provider = future.get()
            provider.unbindAll()
            provider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, view, analysis)
        }, mainExecutor)
    }

    private fun analyze(proxy: ImageProxy) {
        proxy.use {
            val tracker = landmarker ?: return
            val start = SystemClock.uptimeMillis()
            val matrix = Matrix().apply { postRotate(it.imageInfo.rotationDegrees.toFloat())
                postScale(-1f, 1f) // espelhado, igual à prévia da câmera frontal
            }
            val raw = it.toBitmap()
            val bitmap = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, false)
            lastTs = maxOf(start, lastTs + 1)
            try {
                val result = tracker.detectForVideo(BitmapImageBuilder(bitmap).build(), lastTs)
                val w = bitmap.width
                val h = bitmap.height
                val found = result.landmarks().map { list ->
                    Hand(
                        FloatArray(42) { i -> if (i % 2 == 0) list[i / 2].x() * w else list[i / 2].y() * h },
                        FloatArray(21) { i -> list[i].z() * w }
                    )
                }
                motion.update(bitmap, found.map { it.p })
                val mx = motion.dx
                val my = motion.dy
                val seen = motion.found
                val ms = SystemClock.uptimeMillis() - start
                runOnUiThread {
                    overlay.move(mx, my, seen)
                    overlay.update(found, w, h, ms)
                }
            } catch (e: RuntimeException) {
                landmarker = null
                fail("GPU falhou: ${e.message}")
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.execute { landmarker?.close(); landmarker = null }
        executor.shutdown()
    }
}
