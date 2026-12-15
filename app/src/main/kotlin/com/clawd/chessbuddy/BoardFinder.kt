package com.clawd.chessbuddy

import android.graphics.Bitmap
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Localiza el tablero 8x8 analizando los píxeles (patrón de casillas alternas).
 * No depende de Gemini, así que las flechas caen exactamente sobre las casillas.
 */
object BoardFinder {
    private const val BIN = 6
    private const val MIN_SCORE = 1.5f          // el máximo posible es 2.0
    private val OX = floatArrayOf(0.2f, 0.8f, 0.2f, 0.8f)
    private val OY = floatArrayOf(0.2f, 0.2f, 0.8f, 0.8f)

    private class Img(val w: Int, val h: Int, val l: IntArray) {
        val h0 = IntArray(48)
        val h1 = IntArray(48)
    }

    private fun argMax(h: IntArray): Int { var b = 0; for (i in h.indices) if (h[i] > h[b]) b = i; return b }
    private fun inliers(h: IntArray, m: Int): Int { var s = 0; for (i in max(0, m - 1)..min(h.size - 1, m + 1)) s += h[i]; return s }

    /** 0..2: cuánto se parece la cuadrícula candidata a un tablero (dos colores alternos, muestreando las esquinas de cada casilla). */
    private fun score(im: Img, left: Float, top: Float, sq: Float): Float {
        if (left < 0f || top < 0f || left + 8 * sq >= im.w || top + 8 * sq >= im.h) return 0f
        java.util.Arrays.fill(im.h0, 0); java.util.Arrays.fill(im.h1, 0)
        for (r in 0..7) for (c in 0..7) {
            val h = if (((r + c) and 1) == 0) im.h0 else im.h1
            for (i in 0..3) {
                val x = (left + (c + OX[i]) * sq).toInt()
                val y = (top + (r + OY[i]) * sq).toInt()
                h[im.l[y * im.w + x] / BIN]++
            }
        }
        val m0 = argMax(im.h0); val m1 = argMax(im.h1)
        if (abs(m0 - m1) < 3) return 0f                 // las dos clases de casilla deben tener colores distintos
        return (inliers(im.h0, m0) + inliers(im.h1, m1)) / 128f
    }

    /** Devuelve el cuadro del tablero en píxeles de pantalla, o null si no hay tablero visible. */
    fun find(bmp: Bitmap, prior: RectF?): RectF? {
        val w = bmp.width; val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        for (i in px.indices) {
            val p = px[i]
            px[i] = (((p shr 16) and 255) * 3 + ((p shr 8) and 255) * 6 + (p and 255)) / 10   // luminancia
        }
        val im = Img(w, h, px)

        var best = 0f; var bl = 0f; var bt = 0f; var bs = 0f
        fun consider(l: Float, t: Float, s: Float) {
            val sc = score(im, l, t, s)
            if (sc > best) { best = sc; bl = l; bt = t; bs = s }
        }

        // 1) Búsqueda rápida cerca de donde estaba la última vez
        if (prior != null) {
            val s0 = prior.width() / 8f
            var s = s0 - 8f
            while (s <= s0 + 8f) {
                var l = prior.left - 24f
                while (l <= prior.left + 24f) {
                    var t = prior.top - 24f
                    while (t <= prior.top + 24f) { consider(l, t, s); t += 4f }
                    l += 4f
                }
                s += 2f
            }
        }
        // 2) Búsqueda global (primera vez o si el tablero se movió)
        if (best < MIN_SCORE) {
            best = 0f
            var sq = ((w * 0.06f).toInt() / 4) * 4
            val sqMax = min((w * 0.145f).toInt(), (w - 1) / 8)
            while (sq <= sqMax) {
                var l = 0
                while (l + 8 * sq < w) {
                    var t = 0
                    while (t + 8 * sq < h) { consider(l.toFloat(), t.toFloat(), sq.toFloat()); t += 8 }
                    l += 8
                }
                sq += 4
            }
        }
        if (best < MIN_SCORE) return null

        // 3) Refinado por bordes: las líneas entre casillas dan picos de gradiente (precisión ~1 px)
        val l0 = max(0, bl.toInt()); val t0 = max(0, bt.toInt())
        val r0 = min(w - 2, (bl + 8 * bs).toInt()); val b0 = min(h - 2, (bt + 8 * bs).toInt())
        val gx = DoubleArray(w - 2); val gy = DoubleArray(h - 2)
        for (y in t0 until b0) { val row = y * w; for (x in 0 until w - 2) gx[x] += abs(px[row + x + 2] - px[row + x]).toDouble() }
        for (y in 0 until h - 2) { for (x in l0 until r0) gy[y] += abs(px[(y + 2) * w + x] - px[y * w + x]).toDouble() }

        fun comb(g: DoubleArray, p: Float, s: Float): Double {
            var tot = 0.0
            for (k in 1..7) {
                val x = Math.round(p + k * s) - 1
                if (x < 0 || x >= g.size) return -1.0
                tot += g[x]
            }
            return tot
        }
        fun fit(g: DoubleArray, p: Float, s: Float): Pair<Float, Float> {
            var bt2 = -1.0; var bp = p; var bsz = s
            var s2 = s - 5f
            while (s2 <= s + 5f) {
                var p2 = p - 35f
                while (p2 <= p + 35f) {
                    val v = comb(g, p2, s2)
                    if (v > bt2) { bt2 = v; bp = p2; bsz = s2 }
                    p2 += 1f
                }
                s2 += 0.5f
            }
            return bp to bsz
        }
        fun fit1(g: DoubleArray, p: Float, s: Float): Float {
            var bt2 = -1.0; var bp = p
            var p2 = p - 6f
            while (p2 <= p + 6f) {
                val v = comb(g, p2, s)
                if (v > bt2) { bt2 = v; bp = p2 }
                p2 += 0.5f
            }
            return bp
        }
        val (lx, sx) = fit(gx, bl, bs)
        val (ty, sy) = fit(gy, bt, bs)
        val sqf = (sx + sy) / 2f
        val left = fit1(gx, lx, sqf); val top = fit1(gy, ty, sqf)
        return RectF(left, top, left + 8 * sqf, top + 8 * sqf)
    }
}
