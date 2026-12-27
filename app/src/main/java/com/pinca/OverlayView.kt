package com.pinca

import android.content.Context
import android.graphics.*
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.View
import kotlin.math.*

class Hand(val p: FloatArray, val z: FloatArray)

/** Formas em coordenadas da imagem analisada (240x320). */
class OverlayView(context: Context) : View(context) {
    private data class Shape(
        var x: Float, var y: Float, var size: Float = 45f, var roll: Float = 0f,
        val type: Int = 0, var color: Int = 0, var locked: Boolean = false,
        var vx: Float = 0f, var vy: Float = 0f,
        var yaw: Float = 0.6f, var pitch: Float = 0.5f
    ) {
        val halfW get() = size * (if (type == 2) 1.7f else 1f) / 2f
        val halfH get() = size * (if (type == 2) 0.8f else 1f) / 2f
    }

    private val palette = intArrayOf(0xFF28BEF0.toInt(), 0xFFE5484D.toInt(), 0xFF9B5DE5.toInt(), 0xFFFF8A1F.toInt(), 0xFFEC5FA8.toInt())
    private val shapes = mutableListOf<Shape>()
    private val history = ArrayDeque<List<Shape>>()
    private val prefs = context.getSharedPreferences("pinca", Context.MODE_PRIVATE)
    private var held: Shape? = null
    private var selected: Shape? = null
    private var hover: Shape? = null
    private var hands = emptyList<Hand>()
    private val mesh = HandMesh()
    private var use3d = true
    private var physics = false
    private var anchored = true
    private var seen = false
    private var camX = 0f
    private var camY = 0f
    private var roll = 0f
    private var rotating = false
    private var lineMode = false
    private var drawing: FloatArray? = null
    private val surfaces = mutableListOf<FloatArray>() // x1, y1, x2, y2
    var nextType = 0
    private var imageW = 240
    private var imageH = 320
    private var pinched = false
    private var secondOn = false
    private var lost = 0
    private var px = 0f
    private var py = 0f
    private var offX = 0f
    private var offY = 0f
    private var startHand = 1f
    private var startSize = 45f
    private var startAngle = 0f
    private var startRoll = 0f
    private var twoDist = 1f
    private var twoAngle = 0f
    private val fx = OneEuro(1f, 0.02f)
    private val fy = OneEuro(1f, 0.02f)
    private val fs = OneEuro(1f, 0.02f)
    private var frames = 0
    private var fps = 0
    private var cameraFps = 0
    private var screenFps = 0
    private var latency = 0L
    private var mark = SystemClock.uptimeMillis()
    private var lastStep = mark
    private var failure: String? = null

    private val vibrator = context.getSystemService(Vibrator::class.java)
    private val tone = try { ToneGenerator(AudioManager.STREAM_MUSIC, 60) } catch (e: RuntimeException) { null }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val v = Array(8) { FloatArray(3) }
    private val boxFaces = arrayOf(
        intArrayOf(0, 2, 6, 4), intArrayOf(1, 3, 7, 5), intArrayOf(0, 1, 5, 4),
        intArrayOf(2, 3, 7, 6), intArrayOf(0, 1, 3, 2), intArrayOf(4, 5, 7, 6)
    )
    private val pyramidFaces = arrayOf(
        intArrayOf(0, 1, 3, 2), intArrayOf(0, 1, 4), intArrayOf(1, 3, 4), intArrayOf(3, 2, 4), intArrayOf(2, 0, 4)
    )
    private val bones = intArrayOf(
        0, 1, 1, 2, 2, 3, 3, 4, 0, 5, 5, 6, 6, 7, 7, 8, 5, 9, 9, 10, 10, 11,
        11, 12, 9, 13, 13, 14, 14, 15, 15, 16, 13, 17, 17, 18, 18, 19, 19, 20, 0, 17
    )

    init { load() }

    // ---- botões ----
    fun addShape() {
        if (shapes.size >= 8) return
        remember()
        val n = shapes.size
        shapes.add(Shape(imageW * (0.3f + 0.4f * (n % 2)), imageH * (0.2f + 0.08f * n), type = nextType, color = n % palette.size))
        selected = shapes.last()
        save()
    }

    fun nextColor() {
        val s = selected ?: shapes.lastOrNull() ?: return
        remember()
        s.color = (s.color + 1) % palette.size
        save()
    }

    fun toggleLock() {
        val s = selected ?: return
        remember()
        s.locked = !s.locked
        if (s === held) held = null
        save()
    }

    fun undo() {
        val last = history.removeLastOrNull() ?: return
        held = null
        selected = null
        shapes.clear()
        shapes.addAll(last)
        save()
    }

    fun reset() {
        remember()
        held = null
        selected = null
        shapes.clear()
        shapes.add(Shape(imageW / 2f, imageH / 2f))
        save()
    }

    fun togglePhysics(): Boolean {
        physics = !physics
        shapes.forEach { it.vx = 0f; it.vy = 0f }
        return physics
    }

    fun toggleHand(): Boolean {
        use3d = !use3d
        invalidate()
        return use3d
    }

    fun toggleRotate(): Boolean {
        rotating = !rotating
        return rotating
    }

    fun toggleLine(): Boolean {
        lineMode = !lineMode
        drawing = null
        release(true)
        return lineMode
    }

    fun clearLines() {
        surfaces.clear()
        save()
    }

    fun toggleAnchor(): Boolean {
        anchored = !anchored
        return anchored
    }

    /** O fundo andou (dx, dy): as formas andam junto e ficam no lugar. */
    fun move(dx: Float, dy: Float, found: Boolean) {
        seen = found
        if (!anchored) return
        camX += dx
        camY += dy
        for (s in shapes) { s.x += dx; s.y += dy }
        for (old in history) for (s in old) { s.x += dx; s.y += dy }
        for (l in surfaces) { l[0] += dx; l[1] += dy; l[2] += dx; l[3] += dy }
    }

    /** Gira a cena ao contrário do celular, para as formas ficarem niveladas. */
    fun tilt(angle: Float) {
        val d = atan2(sin(angle - roll), cos(angle - roll))
        if (!anchored || abs(d) < 0.01f) return
        roll = angle
        val c = cos(d)
        val n = sin(d)
        fun turn(s: Shape) {
            val x = s.x - imageW / 2f
            val y = s.y - imageH / 2f
            s.x = imageW / 2f + x * c - y * n
            s.y = imageH / 2f + x * n + y * c
            s.roll += d
        }
        shapes.forEach(::turn)
        history.forEach { it.forEach(::turn) }
        startRoll += d
        for (l in surfaces) for (i in 0..2 step 2) {
            val x = l[i] - imageW / 2f
            val y = l[i + 1] - imageH / 2f
            l[i] = imageW / 2f + x * c - y * n
            l[i + 1] = imageH / 2f + x * n + y * c
        }
        invalidate()
    }

    private fun remember() {
        history.addLast(shapes.map { it.copy() })
        if (history.size > 20) history.removeFirst()
    }

    fun save() {
        prefs.edit().putString("cena", shapes.joinToString(";") {
            "${it.x},${it.y},${it.size},${it.roll - roll},${it.type},${it.color},${it.locked},${it.yaw},${it.pitch}"
        }).putString("linhas", surfaces.joinToString(";") { it.joinToString(",") }).apply()
        invalidate()
    }

    private fun load() {
        prefs.getString("linhas", "")?.split(";")?.forEach { item ->
            val a = item.split(",")
            if (a.size == 4) surfaces.add(FloatArray(4) { a[it].toFloat() })
        }
        val text = prefs.getString("cena", null)
        if (text == null) {
            shapes.add(Shape(imageW / 2f, imageH / 2f))
            return
        }
        for (item in text.split(";")) {
            val a = item.split(",")
            if (a.size >= 7) shapes.add(Shape(a[0].toFloat().coerceIn(0f, imageW.toFloat()), a[1].toFloat().coerceIn(0f, imageH.toFloat()), a[2].toFloat(), a[3].toFloat(),
                a[4].toInt(), a[5].toInt(), a[6].toBoolean(),
                yaw = a.getOrNull(7)?.toFloat() ?: 0.6f, pitch = a.getOrNull(8)?.toFloat() ?: 0.5f))
        }
    }

    // ---- rastreio ----
    fun rates(camera: Int, screen: Int) {
        cameraFps = camera
        screenFps = screen
        invalidate()
    }

    fun fail(message: String) {
        failure = message
        hands = emptyList()
        release(false)
        invalidate()
    }

    fun update(found: List<Hand>, w: Int, h: Int, ms: Long) {
        imageW = w
        imageH = h
        latency = ms
        hands = found
        frames++
        val now = SystemClock.uptimeMillis()
        if (now - mark >= 1000) {
            fps = (frames * 1000 / (now - mark)).toInt()
            frames = 0
            mark = now
        }
        val dt = ((now - lastStep) / 1000f).coerceIn(0.001f, 0.05f)
        lastStep = now
        if (found.isEmpty()) {
            if (++lost > 5) release(false)
        } else {
            lost = 0
            gesture(now, dt)
        }
        if (physics) step(dt)
        invalidate()
    }

    private fun dist(p: FloatArray, a: Int, b: Int) = hypot(p[a * 2] - p[b * 2], p[a * 2 + 1] - p[b * 2 + 1])
    private fun ratio(p: FloatArray) = dist(p, 4, 8) / dist(p, 0, 9).coerceAtLeast(1f)

    private fun gesture(now: Long, dt: Float) {
        // a mão principal é a mais próxima da última posição
        val main = hands.minByOrNull { hypot((it.p[8] + it.p[16]) / 2f - px, (it.p[9] + it.p[17]) / 2f - py) } ?: return
        val p = main.p
        val oldX = px
        val oldY = py
        px = fx.filter((p[8] + p[16]) / 2f, now)
        py = fy.filter((p[9] + p[17]) / 2f, now)
        val scale = fs.filter(dist(p, 0, 9).coerceAtLeast(1f), now)
        val angle = atan2(p[19] - p[1], p[18] - p[0])
        val was = pinched
        pinched = if (was) ratio(p) < 0.55f else ratio(p) < 0.3f

        if (lineMode) {
            hover = null
            if (pinched && !was) drawing = floatArrayOf(px, py, px, py)
            val line = drawing ?: return
            if (pinched) {
                line[2] = px
                line[3] = py
            } else {
                drawing = null
                if (abs(line[2] - line[0]) > 20f) {
                    if (surfaces.size >= 6) surfaces.removeAt(0)
                    surfaces.add(line)
                    save()
                }
            }
            return
        }

        hover = shapes.lastOrNull { !it.locked && hypot(it.x - px, it.y - py) < it.size }
        // toque em forma travada só seleciona, para poder destravar
        if (pinched && !was && hover == null) selected = shapes.lastOrNull { hypot(it.x - px, it.y - py) < it.size }
        if (pinched && !was) hover?.let {
            remember()
            held = it
            selected = it
            shapes.remove(it)
            shapes.add(it)
            anchor(it, scale, angle)
            feedback(ToneGenerator.TONE_PROP_BEEP)
        }
        if (!pinched) release(true)

        val s = held ?: return
        if (rotating) {
            if (was) {
                s.yaw += (px - oldX) * 0.04f
                s.pitch -= (py - oldY) * 0.04f
                s.roll = startRoll + (angle - startAngle)
            }
            s.vx = 0f
            s.vy = 0f
            return
        }
        val other = hands.firstOrNull { it !== main && ratio(it.p) < (if (secondOn) 0.55f else 0.3f) }
        if (other != null) {
            val ox = (other.p[8] + other.p[16]) / 2f
            val oy = (other.p[9] + other.p[17]) / 2f
            val d = hypot(ox - px, oy - py).coerceAtLeast(10f)
            val a = atan2(oy - py, ox - px)
            if (!secondOn) {
                secondOn = true
                twoDist = d
                twoAngle = a
                startSize = s.size
                startRoll = s.roll
            }
            s.size = (startSize * d / twoDist).coerceIn(20f, 110f)
            s.roll = startRoll + (a - twoAngle)
        } else {
            if (secondOn) { secondOn = false; anchor(s, scale, angle) }
            s.size = (startSize * scale / startHand).coerceIn(20f, 110f)
            s.roll = startRoll + (angle - startAngle)
        }
        s.x = (px + offX).coerceIn(0f, imageW.toFloat())
        s.y = (py + offY).coerceIn(0f, imageH.toFloat())
        if (was) {
            s.vx = (px - oldX) / dt
            s.vy = (py - oldY) / dt
        } else {
            s.vx = 0f
            s.vy = 0f
        }
    }

    private fun anchor(s: Shape, scale: Float, angle: Float) {
        offX = s.x - px
        offY = s.y - py
        startHand = scale
        startSize = s.size
        startAngle = angle
        startRoll = s.roll
    }

    private fun inTrash(s: Shape) = s.x > imageW - 40f && s.y < 40f

    private fun release(onPurpose: Boolean) {
        val s = held
        held = null
        secondOn = false
        if (!onPurpose) {
            pinched = false
            hover = null
            drawing = null
            fx.reset(); fy.reset(); fs.reset()
        }
        if (s == null) return
        if (onPurpose && inTrash(s)) {
            shapes.remove(s)
            selected = null
        } else if (onPurpose && !rotating) {
            snap(s)
        }
        feedback(ToneGenerator.TONE_PROP_ACK)
        save()
    }

    /** Encaixa na lateral ou em cima/embaixo do vizinho mais próximo. */
    private fun snap(s: Shape) {
        val o = shapes.filter { it !== s }.minByOrNull { hypot(it.x - s.x, it.y - s.y) } ?: return
        val dx = s.x - o.x
        val dy = s.y - o.y
        val w = s.halfW + o.halfW
        val h = s.halfH + o.halfH
        if (abs(dx) > w * 1.3f || abs(dy) > h * 1.3f) return
        s.roll = o.roll
        s.vx = 0f
        s.vy = 0f
        if (abs(dx) / w > abs(dy) / h) {
            s.x = o.x + (if (dx > 0) w else -w)
            s.y = o.y
        } else {
            s.x = o.x
            s.y = o.y + (if (dy > 0) h else -h)
        }
    }

    private fun step(dt: Float) {
        for (s in shapes) {
            if (s === held || s.locked) continue
            val bottom = s.y + s.halfH
            s.vy += 600f * dt
            s.x += s.vx * dt
            s.y += s.vy * dt
            val left = camX + s.halfW
            val right = max(left, camX + imageW - s.halfW)
            if (s.x < left || s.x > right) {
                s.x = s.x.coerceIn(left, right)
                s.vx *= -0.5f
            }
            var floor = camY + imageH - s.halfH
            for (o in shapes) {
                if (o !== s && o !== held && o.y > s.y && abs(o.x - s.x) < (o.halfW + s.halfW) * 0.8f)
                    floor = min(floor, o.y - o.halfH - s.halfH)
            }
            for (l in surfaces) {
                val dx = l[2] - l[0]
                if (abs(dx) < 10f) continue
                val t = (s.x - l[0]) / dx
                if (t < 0f || t > 1f) continue
                val top = l[1] + (l[3] - l[1]) * t
                if (bottom <= top + 6f && top - s.halfH < floor) {
                    floor = top - s.halfH
                    // escorrega em superfície inclinada
                    if (s.y >= floor) s.vx += ((l[3] - l[1]) / dx) * 300f * dt
                }
            }
            if (s.y >= floor) {
                s.y = floor
                s.vy = if (s.vy > 120f) -s.vy * 0.35f else 0f
                s.vx *= 0.85f
            }
        }
    }

    private fun feedback(sound: Int) {
        vibrator?.vibrate(VibrationEffect.createOneShot(25, VibrationEffect.DEFAULT_AMPLITUDE))
        tone?.startTone(sound, 80)
    }

    // ---- desenho ----
    override fun onDraw(canvas: Canvas) {
        val k = min(width / imageW.toFloat(), height / imageH.toFloat())
        canvas.save()
        canvas.translate((width - imageW * k) / 2f, (height - imageH * k) / 2f)
        canvas.scale(k, k)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f
        paint.color = if (held?.let { inTrash(it) } == true) Color.RED else Color.WHITE
        canvas.drawRect(imageW - 36f, 4f, imageW - 4f, 36f, paint)
        canvas.drawLine(imageW - 28f, 12f, imageW - 12f, 28f, paint)
        canvas.drawLine(imageW - 12f, 12f, imageW - 28f, 28f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3f
        paint.color = Color.YELLOW
        for (l in surfaces) canvas.drawLine(l[0], l[1], l[2], l[3], paint)
        drawing?.let { canvas.drawLine(it[0], it[1], it[2], it[3], paint) }
        for (s in shapes) {
            if (s.x in 0f..imageW.toFloat() && s.y in 0f..imageH.toFloat()) draw(canvas, s)
            else {
                // forma fora da tela: ponto na borda indica para onde virar
                paint.style = Paint.Style.FILL
                paint.color = palette[s.color % palette.size]
                canvas.drawCircle(s.x.coerceIn(8f, imageW - 8f), s.y.coerceIn(8f, imageH - 8f), 6f, paint)
            }
        }
        for (hand in hands) if (use3d) mesh.draw(canvas, hand.p, hand.z, pinched) else skeleton(canvas, hand.p)
        canvas.restore()
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        paint.textSize = 34f
        canvas.drawText("Câmera $cameraFps | Tela $screenFps | Mão $fps FPS | $latency ms", 20f, 80f, paint)
        if (anchored && !seen) canvas.drawText("Sem referência: aponte para um fundo com detalhes", 20f, 180f, paint)
        failure?.let {
            paint.color = Color.RED
            canvas.drawText(it.take(60), 20f, 130f, paint)
        }
    }

    private fun skeleton(canvas: Canvas, p: FloatArray) {
        paint.strokeWidth = 1.5f
        paint.color = if (pinched) Color.GREEN else Color.CYAN
        for (i in bones.indices step 2) {
            val a = bones[i] * 2
            val b = bones[i + 1] * 2
            canvas.drawLine(p[a], p[a + 1], p[b], p[b + 1], paint)
        }
    }

    private fun draw(canvas: Canvas, s: Shape) {
        val pyramid = s.type == 1
        val h = s.size / 2f
        for (i in 0 until if (pyramid) 5 else 8) {
            var x = if (i and 1 != 0) s.halfW else -s.halfW
            var y = if (i and 2 != 0) s.halfH else -s.halfH
            var z = if (i and 4 != 0) h else -h
            if (pyramid) {
                // base em 0..3 (embaixo), ponta em 4
                x = if (i == 4) 0f else if (i and 1 != 0) h else -h
                y = if (i == 4) -h else h
                z = if (i == 4) 0f else if (i and 2 != 0) h else -h
            }
            val x1 = x * cos(s.yaw) + z * sin(s.yaw)
            val z1 = -x * sin(s.yaw) + z * cos(s.yaw)
            val y2 = y * cos(s.pitch) - z1 * sin(s.pitch)
            v[i][0] = x1 * cos(s.roll) - y2 * sin(s.roll)
            v[i][1] = x1 * sin(s.roll) + y2 * cos(s.roll)
            v[i][2] = y * sin(s.pitch) + z1 * cos(s.pitch)
        }
        // perspectiva: o lado que aparece muda conforme a posição na tela
        // sombra simples embaixo da forma
        paint.style = Paint.Style.FILL
        paint.color = 0x55000000
        canvas.drawOval(s.x - s.halfW, s.y + s.halfH * 1.1f, s.x + s.halfW, s.y + s.halfH * 1.5f, paint)
        val focal = imageH * 0.65f
        val cx = s.x - imageW / 2f
        val cy = s.y - imageH / 2f
        fun sx(p: FloatArray) = imageW / 2f + (cx + p[0]) * focal / (focal - p[2])
        fun sy(p: FloatArray) = imageH / 2f + (cy + p[1]) * focal / (focal - p[2])
        val base = when {
            s === held -> Color.rgb(40, 220, 90)
            s === hover -> Color.rgb(255, 210, 40)
            else -> palette[s.color % palette.size]
        }
        for (f in if (pyramid) pyramidFaces else boxFaces) {
            val a = v[f[0]]
            val b = v[f[1]]
            val c = v[f[2]]
            val ux = b[0] - a[0]; val uy = b[1] - a[1]; val uz = b[2] - a[2]
            val wx = c[0] - a[0]; val wy = c[1] - a[1]; val wz = c[2] - a[2]
            var nx = uy * wz - uz * wy
            var ny = uz * wx - ux * wz
            var nz = ux * wy - uy * wx
            // vira a normal para fora do sólido
            var out = 0f
            for (i in f) out += nx * v[i][0] + ny * v[i][1] + nz * v[i][2]
            if (out < 0f) { nx = -nx; ny = -ny; nz = -nz }
            var mx = 0f
            var my = 0f
            var mz = 0f
            for (i in f) { mx += v[i][0]; my += v[i][1]; mz += v[i][2] }
            if (-nx * (cx + mx / f.size) - ny * (cy + my / f.size) + nz * (focal - mz / f.size) <= 0f) continue
            val light = 0.45f + 0.55f * abs(nz) / sqrt(nx * nx + ny * ny + nz * nz)
            path.rewind()
            path.moveTo(sx(a), sy(a))
            for (i in 1 until f.size) path.lineTo(sx(v[f[i]]), sy(v[f[i]]))
            path.close()
            paint.style = Paint.Style.FILL
            paint.color = Color.rgb((Color.red(base) * light).toInt(),
                (Color.green(base) * light).toInt(), (Color.blue(base) * light).toInt())
            canvas.drawPath(path, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = if (s === selected) 2f else 1f
            paint.color = if (s.locked) Color.BLACK else Color.WHITE
            canvas.drawPath(path, paint)
        }
    }
}
