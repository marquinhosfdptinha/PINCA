package com.pinca

import kotlin.math.PI
import kotlin.math.abs

/** Filtro One Euro: suaviza parado, responde rápido em movimento. */
class OneEuro(private val minCutoff: Float = 1.2f, private val beta: Float = 0.01f) {
    private var x = 0f
    private var dx = 0f
    private var t = 0L

    private fun alpha(cutoff: Float, dt: Float) = 1f / (1f + 1f / (2f * PI.toFloat() * cutoff * dt))

    fun filter(value: Float, now: Long): Float {
        if (t == 0L) { x = value; t = now; return value }
        val dt = ((now - t) / 1000f).coerceAtLeast(0.001f)
        t = now
        dx += alpha(1f, dt) * ((value - x) / dt - dx)
        x += alpha(minCutoff + beta * abs(dx), dt) * (value - x)
        return x
    }

    fun reset() { t = 0L; dx = 0f }
}
