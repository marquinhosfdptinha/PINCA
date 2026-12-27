package com.pinca

import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.View
import kotlin.math.*

/** Cubos em coordenadas da imagem analisada. */
class OverlayView(context: Context) : View(context) {
    private class Cube(var x: Float, var y: Float, var size: Float = 45f, var roll: Float = 0f)

    private val cubes = mutableListOf<Cube>()
    private var held: Cube? = null
    private var hover: Cube? = null
    private var hand: FloatArray? = null
    private var imageW = 240
    private var imageH = 320
    private var pinched = false
    private var lost = 0
    private var offX = 0f
    private var offY = 0f
    private var startHand = 1f
    private var startSize = 45f
    private var startAngle = 0f
    private var startRoll = 0f
    private var px = 0f
    private var py = 0f
    private val fx = OneEuro(1f, 0.02f)
    private val fy = OneEuro(1f, 0.02f)
    private val fs = OneEuro(1f, 0.02f)
    private var frames = 0
    private var fps = 0
    private var cameraFps = 0
    private var screenFps = 0
    private var failure: String? = null
    private val lines = FloatArray(21 * 4)
    private val bones = intArrayOf(
        0, 1, 1, 2, 2, 3, 3, 4, 0, 5, 5, 6, 6, 7, 7, 8, 5, 9, 9, 10, 10, 11,
        11, 12, 9, 13, 13, 14, 14, 15, 15, 16, 13, 17, 17, 18, 18, 19, 19, 20, 0, 17
    )
    private var latency = 0L
    private var mark = SystemClock.uptimeMillis()

    private val vibrator = context.getSystemService(Vibrator::class.java)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val vx = FloatArray(8)
    private val vy = FloatArray(8)
    private val vz = FloatArray(8)
    private val faces = arrayOf(
        intArrayOf(0, 2, 6, 4), intArrayOf(1, 3, 7, 5), intArrayOf(0, 1, 5, 4),
        intArrayOf(2, 3, 7, 6), intArrayOf(0, 1, 3, 2), intArrayOf(4, 5, 7, 6)
    )

    init { reset() }

    fun reset() {
        held = null
        cubes.clear()
        cubes.add(Cube(imageW / 2f, imageH / 2f))
        invalidate()
    }

    fun addCube() {
        if (cubes.size >= 5) return
        val n = cubes.size
        cubes.add(Cube(imageW * (0.25f + 0.5f * (n % 2)), imageH * (0.2f + 0.15f * n)))
        invalidate()
    }

    fun update(points: FloatArray?, w: Int, h: Int, ms: Long) {
        imageW = w
        imageH = h
        latency = ms
        frames++
        val now = SystemClock.uptimeMillis()
        if (now - mark >= 1000) {
            fps = (frames * 1000 / (now - mark)).toInt()
            frames = 0
            mark = now
        }
        hand = points
        if (points == null) {
            if (++lost > 5) release()
        } else {
            lost = 0
            gesture(points, now)
        }
        invalidate()
    }

    fun rates(camera: Int, screen: Int) {
        cameraFps = camera
        screenFps = screen
        invalidate()
    }

    fun fail(message: String) {
        failure = message
        hand = null
        release()
        invalidate()
    }

    private fun release() {
        held = null
        hover = null
        pinched = false
        fx.reset(); fy.reset(); fs.reset()
    }

    private fun gesture(p: FloatArray, now: Long) {
        fun dist(a: Int, b: Int) = hypot(p[a * 2] - p[b * 2], p[a * 2 + 1] - p[b * 2 + 1])
        val palm = dist(0, 9).coerceAtLeast(1f)
        val ratio = dist(4, 8) / palm
        px = fx.filter((p[8] + p[16]) / 2f, now)
        py = fy.filter((p[9] + p[17]) / 2f, now)
        val scale = fs.filter(palm, now)
        val angle = atan2(p[19] - p[1], p[18] - p[0])
        val was = pinched
        // histerese: um limite para pegar, outro para soltar
        pinched = if (was) ratio < 0.55f else ratio < 0.3f

        hover = cubes.lastOrNull { hypot(it.x - px, it.y - py) < it.size }
        if (pinched && !was) {
            hover?.let {
                held = it
                offX = it.x - px
                offY = it.y - py
                startHand = scale
                startSize = it.size
                startAngle = angle
                startRoll = it.roll
                cubes.remove(it)
                cubes.add(it)
                vibrator?.vibrate(VibrationEffect.createOneShot(30, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        }
        if (!pinched) held = null
        held?.let {
            it.x = (px + offX).coerceIn(0f, imageW.toFloat())
            it.y = (py + offY).coerceIn(0f, imageH.toFloat())
            it.size = (startSize * scale / startHand).coerceIn(20f, 110f)
            it.roll = startRoll + (angle - startAngle)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val s = min(width / imageW.toFloat(), height / imageH.toFloat())
        canvas.save()
        canvas.translate((width - imageW * s) / 2f, (height - imageH * s) / 2f)
        canvas.scale(s, s)
        for (c in cubes) drawCube(canvas, c)
        hand?.let { drawHand(canvas, it) }
        canvas.restore()
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        paint.textSize = 34f
        canvas.drawText("Câmera $cameraFps | Tela $screenFps | Mão $fps FPS | $latency ms", 20f, 80f, paint)
        failure?.let {
            paint.color = Color.RED
            canvas.drawText(it.take(60), 20f, 130f, paint)
        }
    }

    private fun drawHand(canvas: Canvas, p: FloatArray) {
        for (i in bones.indices) {
            lines[i * 2] = p[bones[i] * 2]
            lines[i * 2 + 1] = p[bones[i] * 2 + 1]
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.5f
        paint.color = if (pinched) Color.GREEN else Color.CYAN
        canvas.drawLines(lines, 0, bones.size * 2, paint)
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        for (i in 0 until 21) canvas.drawCircle(p[i * 2], p[i * 2 + 1], 2f, paint)
    }

    private fun drawCube(canvas: Canvas, c: Cube) {
        val yaw = 0.6f
        val pitch = 0.5f
        val h = c.size / 2f
        for (i in 0 until 8) {
            val x0 = if (i and 1 != 0) h else -h
            val y0 = if (i and 2 != 0) h else -h
            val z0 = if (i and 4 != 0) h else -h
            val x1 = x0 * cos(yaw) + z0 * sin(yaw)
            val z1 = -x0 * sin(yaw) + z0 * cos(yaw)
            val y2 = y0 * cos(pitch) - z1 * sin(pitch)
            vz[i] = y0 * sin(pitch) + z1 * cos(pitch)
            vx[i] = c.x + x1 * cos(c.roll) - y2 * sin(c.roll)
            vy[i] = c.y + x1 * sin(c.roll) + y2 * cos(c.roll)
        }
        val base = when (c) {
            held -> Color.rgb(40, 220, 90)
            hover -> Color.rgb(255, 210, 40)
            else -> Color.rgb(40, 190, 240)
        }
        for (f in faces) {
            var z = 0f
            for (i in f) z += vz[i]
            if (z <= 0f) continue // face de trás
            val light = 0.45f + 0.55f * (z / 4f / h)
            path.rewind()
            path.moveTo(vx[f[0]], vy[f[0]])
            for (k in 1..3) path.lineTo(vx[f[k]], vy[f[k]])
            path.close()
            paint.style = Paint.Style.FILL
            paint.color = Color.rgb((Color.red(base) * light).toInt(),
                (Color.green(base) * light).toInt(), (Color.blue(base) * light).toInt())
            canvas.drawPath(path, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1f
            paint.color = Color.WHITE
            canvas.drawPath(path, paint)
        }
    }
}
