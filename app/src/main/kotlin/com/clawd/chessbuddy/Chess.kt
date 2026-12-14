package com.clawd.chessbuddy

import android.graphics.PointF

object Chess {
    /** "rnbqkbnr/pppp1ppp/..." (tal como se ve en pantalla) -> matriz 8x8 [fila de pantalla][columna de pantalla] */
    fun expand(placement: String): Array<CharArray>? {
        val rows = placement.trim().split("/")
        if (rows.size != 8) return null
        val g = Array(8) { CharArray(8) { '.' } }
        for ((i, row) in rows.withIndex()) {
            var c = 0
            for (ch in row) {
                if (ch.isDigit()) c += ch.digitToInt()
                else {
                    if (c > 7 || ch.uppercaseChar() !in "PNBRQK") return null
                    g[i][c] = ch; c++
                }
            }
            if (c != 8) return null
        }
        return g
    }

    /** Pasa de "como se ve en pantalla" a orientación estándar: out[rango 0..7 (1..8)][columna a..h] */
    fun canonical(g: Array<CharArray>, whiteBottom: Boolean): Array<CharArray> {
        val out = Array(8) { CharArray(8) }
        for (r in 0..7) for (f in 0..7) {
            val row = if (whiteBottom) 7 - r else r
            val col = if (whiteBottom) f else 7 - f
            out[r][f] = g[row][col]
        }
        return out
    }

    fun placement(c: Array<CharArray>): String {
        val sb = StringBuilder()
        for (r in 7 downTo 0) {
            var empty = 0
            for (f in 0..7) {
                val ch = c[r][f]
                if (ch == '.') empty++ else {
                    if (empty > 0) { sb.append(empty); empty = 0 }
                    sb.append(ch)
                }
            }
            if (empty > 0) sb.append(empty)
            if (r > 0) sb.append('/')
        }
        return sb.toString()
    }

    fun kingsOk(c: Array<CharArray>): Boolean {
        val flat = c.flatMap { it.toList() }
        return flat.count { it == 'K' } == 1 && flat.count { it == 'k' } == 1
    }

    /** Centro de una casilla en píxeles de pantalla. (l,t,r,b) = cuadrícula del tablero en píxeles. */
    fun center(file: Int, rank: Int, whiteBottom: Boolean, l: Float, t: Float, r: Float, b: Float): PointF {
        val col = if (whiteBottom) file else 7 - file
        val row = if (whiteBottom) 7 - rank else rank
        return PointF(l + (col + 0.5f) * (r - l) / 8f, t + (row + 0.5f) * (b - t) / 8f)
    }

    fun pieceName(ch: Char) = when (ch.uppercaseChar()) {
        'P' -> "peón"; 'N' -> "caballo"; 'B' -> "alfil"
        'R' -> "torre"; 'Q' -> "dama"; 'K' -> "rey"; else -> "pieza"
    }
}
