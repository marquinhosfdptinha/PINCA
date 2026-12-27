package com.pinca

import android.graphics.Bitmap
import kotlin.math.*

/** Mede quanto o fundo andou na imagem (blocos em cinza 4x menor), ignorando a mão. */
class Motion {
    private var gw = 0
    private var gh = 0
    private var pixels = IntArray(0)
    private var cur = IntArray(0)
    private var key = IntArray(0)
    private var lastX = 0f
    private var lastY = 0f
    private var ready = false
    private val xs = FloatArray(20)
    private val ys = FloatArray(20)
    private val cost = IntArray(13 * 13)
    var found = false
        private set
    var dx = 0f
        private set
    var dy = 0f
        private set

    fun update(bitmap: Bitmap, hands: List<FloatArray>) {
        val w = bitmap.width
        val h = bitmap.height
        if (gw != w / 4 || gh != h / 4) {
            gw = w / 4; gh = h / 4
            pixels = IntArray(w * h); cur = IntArray(gw * gh); key = IntArray(gw * gh)
            ready = false
        }
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        for (y in 0 until gh) for (x in 0 until gw) {
            val c = pixels[y * 4 * w + x * 4]
            cur[y * gw + x] = ((c shr 16 and 255) + 2 * (c shr 8 and 255) + (c and 255)) shr 2
        }
        dx = 0f; dy = 0f
        var n = 0
        if (ready) {
            // caixas das mãos, na escala pequena
            val boxes = hands.map { p ->
                var l = 1e9f; var t = 1e9f; var r = -1e9f; var b = -1e9f
                for (i in 0 until 21) {
                    l = min(l, p[i * 2]); r = max(r, p[i * 2]); t = min(t, p[i * 2 + 1]); b = max(b, p[i * 2 + 1])
                }
                floatArrayOf(l / 4 - 6, t / 4 - 6, r / 4 + 6, b / 4 + 6)
            }
            for (row in 0 until 5) for (col in 0 until 4) {
                val bx = 6 + col * (gw - 24) / 3
                val by = 6 + row * (gh - 24) / 4
                if (boxes.any { bx + 6 > it[0] && bx + 6 < it[2] && by + 6 > it[1] && by + 6 < it[3] }) continue
                if (match(bx, by, n)) n++
            }
        }
        found = n >= 4
        if (found) {
            xs.sort(0, n); ys.sort(0, n)
            val mx = xs[n / 2]
            val my = ys[n / 2]
            dx = (mx - lastX) * 4
            dy = (my - lastY) * 4
            lastX = mx; lastY = my
        }
        // troca a referência só quando andou bastante: menos deriva parado
        if (!found || abs(lastX) > 3 || abs(lastY) > 3) {
            cur.copyInto(key)
            lastX = 0f; lastY = 0f
            ready = true
        }
    }

    private fun match(bx: Int, by: Int, n: Int): Boolean {
        var sum = 0
        var diff = 0
        for (y in 0 until 12) for (x in 1 until 12) {
            val i = (by + y) * gw + bx + x
            diff += abs(key[i] - key[i - 1])
            sum++
        }
        if (diff / sum < 4) return false // bloco liso não serve
        var best = 0
        for (oy in -6..6) for (ox in -6..6) {
            var s = 0
            for (y in 0 until 12) {
                val a = (by + y) * gw + bx
                val b = (by + y + oy) * gw + bx + ox
                for (x in 0 until 12) s += abs(key[a + x] - cur[b + x])
            }
            val i = (oy + 6) * 13 + ox + 6
            cost[i] = s
            if (s < cost[best] || i == 0) best = i
        }
        val ox = best % 13
        val oy = best / 13
        if (ox == 0 || ox == 12 || oy == 0 || oy == 12 || cost[best] > 144 * 18) return false
        fun refine(a: Int, b: Int, c: Int) = if (a - 2 * b + c == 0) 0f else 0.5f * (a - c) / (a - 2 * b + c)
        xs[n] = ox - 6 + refine(cost[best - 1], cost[best], cost[best + 1])
        ys[n] = oy - 6 + refine(cost[best - 13], cost[best], cost[best + 13])
        return true
    }
}
