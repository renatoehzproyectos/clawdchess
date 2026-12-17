package com.clawd.chessbuddy

/**
 * Reconstruye lo que pasó cuando el rastreo se perdió una o varias jugadas: busca la secuencia de jugadas
 * (hasta 4) que, aplicada a la partida, deja ocupadas exactamente las casillas que se ven ocupadas en pantalla.
 * Generador validado con perft (20 / 400 / 8902 desde la posición inicial, y posiciones con enroque, al paso y coronación).
 */
object Recon {
    class Pos(val b: Array<CharArray>, val white: Boolean, val ep: Int, val cast: String)

    private val KN = listOf(1 to 2, 2 to 1, -1 to 2, -2 to 1, 1 to -2, 2 to -1, -1 to -2, -2 to -1)
    private val DIAG = listOf(1 to 1, 1 to -1, -1 to 1, -1 to -1)
    private val ORTH = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)

    fun parse(fen: String): Pos {
        val p = fen.split(" ")
        val ep = if (p.size > 3 && p[3].length == 2) (p[3][0] - 'a') + 8 * (p[3][1] - '1') else -1
        return Pos(Chess.fromFen(p[0]), p[1] == "w", ep, p.getOrElse(2) { "-" })
    }

    private fun sq(r: Int, f: Int) = "${'a' + f}${'1' + r}"

    /** Jugadas legales (coronación solo a dama). */
    fun gen(p: Pos): List<String> {
        val b = p.b; val me = p.white; val out = ArrayList<String>()
        fun add(r: Int, f: Int, r2: Int, f2: Int, promo: Boolean = false) { out += sq(r, f) + sq(r2, f2) + (if (promo) "q" else "") }
        for (r in 0..7) for (f in 0..7) {
            val ch = b[r][f]
            if (ch == '.' || ch.isUpperCase() != me) continue
            when (ch.uppercaseChar()) {
                'P' -> {
                    val dr = if (me) 1 else -1; val start = if (me) 1 else 6; val last = if (me) 7 else 0; val r1 = r + dr
                    if (r1 in 0..7 && b[r1][f] == '.') {
                        add(r, f, r1, f, r1 == last)
                        if (r == start && b[r + 2 * dr][f] == '.') add(r, f, r + 2 * dr, f)
                    }
                    for (df in intArrayOf(-1, 1)) {
                        val ff = f + df
                        if (ff !in 0..7 || r1 !in 0..7) continue
                        val t = b[r1][ff]
                        if (t != '.' && t.isUpperCase() != me) add(r, f, r1, ff, r1 == last)
                        else if (t == '.' && p.ep == r1 * 8 + ff) add(r, f, r1, ff)
                    }
                }
                'N' -> for ((a, c) in KN) {
                    val rr = r + a; val ff = f + c
                    if (rr in 0..7 && ff in 0..7 && (b[rr][ff] == '.' || b[rr][ff].isUpperCase() != me)) add(r, f, rr, ff)
                }
                'K' -> {
                    for (a in -1..1) for (c in -1..1) {
                        if (a == 0 && c == 0) continue
                        val rr = r + a; val ff = f + c
                        if (rr in 0..7 && ff in 0..7 && (b[rr][ff] == '.' || b[rr][ff].isUpperCase() != me)) add(r, f, rr, ff)
                    }
                    val home = if (me) 0 else 7
                    if (r == home && f == 4 && !Chess.kingAttacked(b, me)) {
                        val ks = if (me) 'K' else 'k'; val qs = if (me) 'Q' else 'q'; val rook = if (me) 'R' else 'r'
                        fun passAttacked(file: Int): Boolean {
                            val t = Array(8) { b[it].clone() }; t[home][4] = '.'; t[home][file] = ch
                            return Chess.kingAttacked(t, me)
                        }
                        if (p.cast.indexOf(ks) >= 0 && b[home][7] == rook && b[home][5] == '.' && b[home][6] == '.' && !passAttacked(5)) add(home, 4, home, 6)
                        if (p.cast.indexOf(qs) >= 0 && b[home][0] == rook && b[home][1] == '.' && b[home][2] == '.' && b[home][3] == '.' && !passAttacked(3)) add(home, 4, home, 2)
                    }
                }
                else -> {
                    val dirs = when (ch.uppercaseChar()) { 'B' -> DIAG; 'R' -> ORTH; else -> DIAG + ORTH }
                    for ((a, c) in dirs) {
                        var rr = r + a; var ff = f + c
                        while (rr in 0..7 && ff in 0..7) {
                            val t = b[rr][ff]
                            if (t == '.') add(r, f, rr, ff)
                            else { if (t.isUpperCase() != me) add(r, f, rr, ff); break }
                            rr += a; ff += c
                        }
                    }
                }
            }
        }
        return out.filter { !Chess.kingAttacked(Chess.applyMove(b, it), white = me) }
    }

    fun apply(p: Pos, uci: String): Pos {
        val nb = Chess.applyMove(p.b, uci)
        val ff = uci[0] - 'a'; val fr = uci[1] - '1'; val tf = uci[2] - 'a'; val tr = uci[3] - '1'
        val piece = p.b[fr][ff]
        var ep = -1
        if (piece.uppercaseChar() == 'P' && kotlin.math.abs(tr - fr) == 2) ep = ((fr + tr) / 2) * 8 + ff
        var c = p.cast
        fun drop(x: Char) { c = c.replace(x.toString(), "") }
        if (piece == 'K') { drop('K'); drop('Q') }
        if (piece == 'k') { drop('k'); drop('q') }
        for (s in intArrayOf(fr * 8 + ff, tr * 8 + tf)) when (s) { 0 -> drop('Q'); 7 -> drop('K'); 56 -> drop('q'); 63 -> drop('k') }
        return Pos(nb, !p.white, ep, c.ifEmpty { "-" })
    }

    /**
     * [occ]: por casilla 1 = ocupada, 0 = vacía, -1 = no se sabe. [colorMis]: 1 si el color de la pieza que habría
     * en esa casilla no cuadra con lo que se ve (se tolera 1). Devuelve la secuencia más corta que lo explica.
     */
    fun solve(fen: String, occ: IntArray, colorMis: (Int, Char) -> Int, maxPlies: Int): List<String>? {
        val start = parse(fen)
        fun mism(b: Array<CharArray>): Int {
            var m = 0
            for (s in 0..63) { val o = occ[s]; if (o < 0) continue; if ((o == 1) != (b[s / 8][s % 8] != '.')) m++ }
            return m
        }
        if (mism(start.b) == 0) return null
        for (k in 1..maxPlies) {
            var best: Pair<List<String>, Int>? = null
            fun dfs(p: Pos, seq: ArrayList<String>, depth: Int) {
                val m = mism(p.b)
                if (depth == k) {
                    if (m == 0) {
                        var cm = 0
                        for (s in 0..63) { if (occ[s] != 1) continue; val ch = p.b[s / 8][s % 8]; if (ch != '.') cm += colorMis(s, ch) }
                        val cur = best
                        if (cm <= 1 && (cur == null || cm < cur.second)) best = ArrayList(seq) to cm
                    }
                    return
                }
                if (m > 4 * (k - depth)) return                     // cada jugada arregla como mucho 4 casillas
                for (mv in gen(p)) { seq.add(mv); dfs(apply(p, mv), seq, depth + 1); seq.removeAt(seq.lastIndex) }
            }
            dfs(start, ArrayList(), 0)
            best?.let { return it.first }
        }
        return null
    }
}
