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

    fun squareName(file: Int, rank: Int) = "${'a' + file}${rank + 1}"

    /**
     * Orientación SIN adivinar: los peones blancos suelen estar en filas más cercanas a su lado que los negros.
     * g = matriz tal como se ve en pantalla. Devuelve true si las blancas están abajo, null si no es concluyente.
     */
    fun detectWhiteBottom(g: Array<CharArray>): Boolean? {
        val w = mutableListOf<Int>(); val b = mutableListOf<Int>()
        for (r in 0..7) for (c in 0..7) { if (g[r][c] == 'P') w += r else if (g[r][c] == 'p') b += r }
        if (w.isEmpty() || b.isEmpty()) return null
        val diff = w.average() - b.average()
        return if (kotlin.math.abs(diff) < 0.5) null else diff > 0
    }

    /** ¿Está atacado el rey de ese color? (para descartar posiciones ilegales al cambiar de turno) */
    fun kingAttacked(c: Array<CharArray>, white: Boolean): Boolean {
        val k = if (white) 'K' else 'k'
        var kr = -1; var kf = -1
        for (r in 0..7) for (f in 0..7) if (c[r][f] == k) { kr = r; kf = f }
        if (kr < 0) return false
        fun at(r: Int, f: Int) = if (r in 0..7 && f in 0..7) c[r][f] else '#'
        fun enemy(ch: Char, t: Char) = ch == (if (white) t.lowercaseChar() else t.uppercaseChar())
        val pr = if (white) kr + 1 else kr - 1
        for (df in listOf(-1, 1)) if (enemy(at(pr, kf + df), 'P')) return true
        for ((dr, df) in listOf(1 to 2, 2 to 1, -1 to 2, -2 to 1, 1 to -2, 2 to -1, -1 to -2, -2 to -1))
            if (enemy(at(kr + dr, kf + df), 'N')) return true
        for (dr in -1..1) for (df in -1..1) if ((dr != 0 || df != 0) && enemy(at(kr + dr, kf + df), 'K')) return true
        for ((dr, df) in listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1, 1 to 1, 1 to -1, -1 to 1, -1 to -1)) {
            var r = kr + dr; var f = kf + df
            while (r in 0..7 && f in 0..7) {
                val ch = c[r][f]
                if (ch != '.') {
                    val diag = dr != 0 && df != 0
                    if (enemy(ch, 'Q') || (diag && enemy(ch, 'B')) || (!diag && enemy(ch, 'R'))) return true
                    break
                }
                r += dr; f += df
            }
        }
        return false
    }

    /** Descarta lecturas imposibles (demasiadas piezas, peones en la primera/última fila). */
    fun plausible(c: Array<CharArray>): Boolean {
        var wp = 0; var bp = 0; var w = 0; var b = 0
        for (r in 0..7) for (f in 0..7) {
            val ch = c[r][f]
            if (ch == '.') continue
            if (ch.isUpperCase()) w++ else b++
            if (ch == 'P') { wp++; if (r == 0 || r == 7) return false }
            if (ch == 'p') { bp++; if (r == 0 || r == 7) return false }
        }
        return wp <= 8 && bp <= 8 && w <= 16 && b <= 16
    }

    /** Parte de piezas de un FEN -> matriz [rango 0..7 (1..8)][columna a..h]. */
    fun fromFen(placement: String): Array<CharArray> {
        val out = Array(8) { CharArray(8) { '.' } }
        placement.split("/").forEachIndexed { i, row ->
            if (i > 7) return@forEachIndexed
            var f = 0
            for (ch in row) {
                if (ch.isDigit()) f += ch.digitToInt() else { if (f < 8) out[7 - i][f] = ch; f++ }
            }
        }
        return out
    }

    /** Copia de la posición tras jugar [uci] (enroque, captura al paso y coronación incluidos). */
    fun applyMove(c: Array<CharArray>, uci: String): Array<CharArray> {
        val n = Array(8) { c[it].clone() }
        val ff = uci[0] - 'a'; val fr = uci[1] - '1'; val tf = uci[2] - 'a'; val tr = uci[3] - '1'
        var p = n[fr][ff]
        if (p.uppercaseChar() == 'P' && ff != tf && n[tr][tf] == '.') n[fr][tf] = '.'
        if (p.uppercaseChar() == 'K' && kotlin.math.abs(tf - ff) == 2) {
            if (tf > ff) { n[fr][5] = n[fr][7]; n[fr][7] = '.' } else { n[fr][3] = n[fr][0]; n[fr][0] = '.' }
        }
        if (uci.length > 4) p = if (p.isUpperCase()) uci[4].uppercaseChar() else uci[4].lowercaseChar()
        n[tr][tf] = p; n[fr][ff] = '.'
        return n
    }
}
