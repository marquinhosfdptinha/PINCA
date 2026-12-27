package com.pinca

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import kotlin.math.*

/** Mão 3D leve: um tubo de 6 lados por osso e a palma, sem alocar por quadro. */
class HandMesh {
    private val sides = 6
    private val bones = intArrayOf(
        0, 1, 1, 2, 2, 3, 3, 4, 0, 5, 5, 6, 6, 7, 7, 8, 5, 9, 9, 10, 10, 11,
        11, 12, 9, 13, 13, 14, 14, 15, 15, 16, 13, 17, 17, 18, 18, 19, 19, 20, 0, 17
    )
    // raio de cada ponto, em fração do tamanho da palma
    private val radius = floatArrayOf(
        .17f, .16f, .13f, .11f, .09f, .15f, .11f, .095f, .08f, .15f, .11f, .095f, .08f,
        .14f, .105f, .09f, .075f, .13f, .095f, .08f, .07f
    )
    private val palm = intArrayOf(0, 1, 5, 0, 5, 9, 0, 9, 13, 0, 13, 17)
    private val boneCount = bones.size / 2
    private val total = boneCount + palm.size / 3
    private val depth = FloatArray(total)
    private val order = IntArray(total)
    private val cosA = FloatArray(sides) { cos(it * 2f * PI.toFloat() / sides) }
    private val sinA = FloatArray(sides) { sin(it * 2f * PI.toFloat() / sides) }
    private val ax = FloatArray(sides)
    private val ay = FloatArray(sides)
    private val bx = FloatArray(sides)
    private val by = FloatArray(sides)
    private val nz = FloatArray(sides)
    private val tone = IntArray(sides)
    private val verts = FloatArray(sides * 12)
    private val colors = IntArray(sides * 12)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

    /** p: x,y dos 21 pontos; z: profundidade na mesma escala (menor = mais perto). */
    fun draw(canvas: Canvas, p: FloatArray, z: FloatArray, pinched: Boolean) {
        val size = sqrt(sq(p[18] - p[0]) + sq(p[19] - p[1]) + sq(z[9] - z[0])).coerceAtLeast(1f)
        for (i in 0 until total) {
            depth[i] = if (i < boneCount) {
                (z[bones[i * 2]] + z[bones[i * 2 + 1]]) / 2f
            } else {
                val t = (i - boneCount) * 3
                (z[palm[t]] + z[palm[t + 1]] + z[palm[t + 2]]) / 3f
            }
            // ordena do mais longe para o mais perto
            var j = i - 1
            while (j >= 0 && depth[order[j]] < depth[i]) { order[j + 1] = order[j]; j-- }
            order[j + 1] = i
        }
        val red = if (pinched) 90 else 120
        val green = if (pinched) 240 else 190
        val blue = if (pinched) 130 else 255
        fun shade(light: Float) = Color.rgb((red * light).toInt(), (green * light).toInt(), (blue * light).toInt())

        for (item in order) {
            if (item >= boneCount) {
                val t = (item - boneCount) * 3
                for (k in 0 until 3) {
                    verts[k * 2] = p[palm[t + k] * 2]
                    verts[k * 2 + 1] = p[palm[t + k] * 2 + 1]
                    colors[k] = shade(0.6f)
                }
                flush(canvas, 3)
                continue
            }
            val a = bones[item * 2]
            val b = bones[item * 2 + 1]
            var dx = p[b * 2] - p[a * 2]
            var dy = p[b * 2 + 1] - p[a * 2 + 1]
            var dz = z[b] - z[a]
            val len = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(0.001f)
            dx /= len; dy /= len; dz /= len
            // u e v: dois eixos perpendiculares ao osso
            val flat = sqrt(dx * dx + dy * dy)
            val ux = if (flat > 0.001f) dy / flat else 1f
            val uy = if (flat > 0.001f) -dx / flat else 0f
            val vx = -dz * uy
            val vy = dz * ux
            val vz = dx * uy - dy * ux
            val ra = radius[a] * size
            val rb = radius[b] * size
            for (k in 0 until sides) {
                val x = ux * cosA[k] + vx * sinA[k]
                val y = uy * cosA[k] + vy * sinA[k]
                nz[k] = vz * sinA[k]
                ax[k] = p[a * 2] + x * ra
                ay[k] = p[a * 2 + 1] + y * ra
                bx[k] = p[b * 2] + x * rb
                by[k] = p[b * 2 + 1] + y * rb
                val light = (-0.4f * x - 0.55f * y - 0.73f * nz[k]).coerceAtLeast(0f)
                tone[k] = shade(0.35f + 0.65f * light.coerceAtMost(1f))
            }
            var n = 0
            fun put(x: Float, y: Float, color: Int) {
                verts[n * 2] = x
                verts[n * 2 + 1] = y
                colors[n] = color
                n++
            }
            for (k in 0 until sides) {
                val m = (k + 1) % sides
                if (nz[k] + nz[m] > 0.01f) continue // face de trás
                put(ax[k], ay[k], tone[k]); put(bx[k], by[k], tone[k]); put(bx[m], by[m], tone[m])
                put(ax[k], ay[k], tone[k]); put(bx[m], by[m], tone[m]); put(ax[m], ay[m], tone[m])
            }
            flush(canvas, n)
            paint.color = shade(0.75f)
            canvas.drawCircle(p[b * 2], p[b * 2 + 1], rb, paint)
            paint.color = Color.WHITE
        }
    }

    private fun flush(canvas: Canvas, count: Int) {
        if (count == 0) return
        canvas.drawVertices(
            Canvas.VertexMode.TRIANGLES, count * 2, verts, 0, null, 0, colors, 0, null, 0, 0, paint
        )
    }

    private fun sq(v: Float) = v * v
}
