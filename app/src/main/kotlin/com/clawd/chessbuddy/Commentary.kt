package com.clawd.chessbuddy

import java.util.Locale
import kotlin.math.abs

object Openings {
    private val TABLE: List<Pair<String, String>> = listOf(
        "e2e4 e7e5 g1f3 b8c6 f1b5" to "Apertura Española (Ruy López)",
        "e2e4 e7e5 g1f3 b8c6 f1c4" to "Apertura Italiana",
        "e2e4 e7e5 g1f3 b8c6 d2d4" to "Apertura Escocesa",
        "e2e4 e7e5 g1f3 g8f6" to "Defensa Petrov",
        "e2e4 e7e5 f2f4" to "Gambito de Rey",
        "e2e4 e7e5 g1f3" to "Apertura de Caballo de Rey",
        "e2e4 e7e5" to "Juego abierto (1.e4 e5)",
        "e2e4 c7c5" to "Defensa Siciliana",
        "e2e4 e7e6" to "Defensa Francesa",
        "e2e4 c7c6" to "Defensa Caro-Kann",
        "e2e4 d7d5" to "Defensa Escandinava",
        "e2e4 g8f6" to "Defensa Alekhine",
        "e2e4 d7d6" to "Defensa Pirc",
        "e2e4 g7g6" to "Defensa Moderna",
        "d2d4 d7d5 c2c4" to "Gambito de Dama",
        "d2d4 d7d5 c1f4" to "Sistema Londres",
        "d2d4 d7d5" to "Juego de peón de dama",
        "d2d4 g8f6 c2c4 g7g6" to "Defensa India de Rey",
        "d2d4 g8f6 c2c4 e7e6" to "Defensa India (…e6)",
        "d2d4 g8f6 c1g5" to "Ataque Trompowsky",
        "d2d4 g8f6" to "Defensa India",
        "d2d4 f7f5" to "Defensa Holandesa",
        "c2c4" to "Apertura Inglesa",
        "g1f3" to "Apertura Réti",
        "f2f4" to "Apertura Bird",
        "e2e4" to "Apertura de peón de rey",
        "d2d4" to "Apertura de peón de dama"
    ).sortedByDescending { it.first.split(" ").size }

    fun name(game: Game): String? {
        if (game.baseFen != Game.START_FEN || game.moves.isEmpty() || game.moves.size > 12) return null
        val s = game.moves.joinToString(" ")
        return TABLE.firstOrNull { s == it.first || s.startsWith(it.first + " ") }?.second
    }
}

/**
 * Explica una jugada con datos reales de la posición (ataques, defensas, material, jaques, clavadas…) y con la
 * evaluación de Stockfish. Todo se calcula localmente; no se afirma nada que no se haya comprobado en el tablero.
 */
object Commentary {
    class Ctx(val fenBefore: String, val uci: String, val fenAfter: String, val noReplies: Boolean, val opening: String?)

    private val KN = listOf(1 to 2, 2 to 1, -1 to 2, -2 to 1, 1 to -2, 2 to -1, -1 to -2, -2 to -1)
    private val DIAG = listOf(1 to 1, 1 to -1, -1 to 1, -1 to -1)
    private val ORTH = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)

    private fun v(ch: Char) = when (ch.uppercaseChar()) { 'P' -> 1; 'N', 'B' -> 3; 'R' -> 5; 'Q' -> 9; else -> 0 }
    private fun va(ch: Char) = if (ch.uppercaseChar() == 'K') 100 else v(ch)
    private fun isW(ch: Char) = ch.isUpperCase()
    private fun nm(ch: Char) = Chess.pieceName(ch)
    private fun art(ch: Char) = if (ch.uppercaseChar() == 'Q' || ch.uppercaseChar() == 'R') "la" else "el"
    private fun sqn(i: Int) = "${'a' + i % 8}${'1' + i / 8}"
    private fun at(c: Array<CharArray>, i: Int) = c[i / 8][i % 8]
    private fun side(white: Boolean) = if (white) "las blancas" else "las negras"
    private fun fmt(cp: Int) = String.format(Locale.US, "%+.2f", cp / 100.0)

    // ------------------------------------------------------------------ ataques
    fun attacksFrom(c: Array<CharArray>, r: Int, f: Int): List<Int> {
        val ch = c[r][f]; val out = ArrayList<Int>()
        fun add(rr: Int, ff: Int) { if (rr in 0..7 && ff in 0..7) out += rr * 8 + ff }
        when (ch.uppercaseChar()) {
            'P' -> { val dr = if (isW(ch)) 1 else -1; add(r + dr, f - 1); add(r + dr, f + 1) }
            'N' -> KN.forEach { (a, b) -> add(r + a, f + b) }
            'K' -> for (a in -1..1) for (b in -1..1) if (a != 0 || b != 0) add(r + a, f + b)
            'B', 'R', 'Q' -> {
                val dirs = when (ch.uppercaseChar()) { 'B' -> DIAG; 'R' -> ORTH; else -> DIAG + ORTH }
                for ((a, b) in dirs) {
                    var rr = r + a; var ff = f + b
                    while (rr in 0..7 && ff in 0..7) { out += rr * 8 + ff; if (c[rr][ff] != '.') break; rr += a; ff += b }
                }
            }
        }
        return out
    }

    fun attackers(c: Array<CharArray>, r: Int, f: Int, byWhite: Boolean): List<Int> {
        val res = ArrayList<Int>(); val target = r * 8 + f
        for (rr in 0..7) for (ff in 0..7) {
            val p = c[rr][ff]
            if (p == '.' || isW(p) != byWhite) continue
            if (target in attacksFrom(c, rr, ff)) res += rr * 8 + ff
        }
        return res
    }

    private fun kingSq(c: Array<CharArray>, white: Boolean): Int {
        val k = if (white) 'K' else 'k'
        for (r in 0..7) for (f in 0..7) if (c[r][f] == k) return r * 8 + f
        return -1
    }

    private fun hanging(c: Array<CharArray>, i: Int): Boolean {
        val p = at(c, i)
        if (p == '.' || p.uppercaseChar() == 'K') return false
        val w = isW(p)
        val atk = attackers(c, i / 8, i % 8, !w)
        if (atk.isEmpty()) return false
        val def = attackers(c, i / 8, i % 8, w)
        return def.isEmpty() || atk.minOf { va(at(c, it)) } < v(p)
    }

    // ------------------------------------------------------------------ notación (SAN en español)
    private fun letter(ch: Char) = when (ch.uppercaseChar()) { 'K' -> "R"; 'Q' -> "D"; 'R' -> "T"; 'B' -> "A"; 'N' -> "C"; else -> "" }

    fun san(c: Array<CharArray>, uci: String): String {
        val ff = uci[0] - 'a'; val fr = uci[1] - '1'; val tf = uci[2] - 'a'; val tr = uci[3] - '1'
        val p = c[fr][ff]; val up = p.uppercaseChar()
        val after = Chess.applyMove(c, uci)
        val chk = if (Chess.kingAttacked(after, white = !isW(p))) "+" else ""
        if (up == 'K' && abs(tf - ff) == 2) return (if (tf > ff) "O-O" else "O-O-O") + chk
        val cap = c[tr][tf] != '.' || (up == 'P' && ff != tf)
        val sb = StringBuilder()
        if (up == 'P') {
            if (cap) sb.append('a' + ff).append('x')
            sb.append("${'a' + tf}${'1' + tr}")
            if (uci.length > 4) sb.append('=').append(letter(uci[4]))
        } else {
            sb.append(letter(up))
            val target = tr * 8 + tf
            val others = ArrayList<Int>()
            for (r in 0..7) for (f in 0..7) if ((r != fr || f != ff) && c[r][f] == p && target in attacksFrom(c, r, f)) others += r * 8 + f
            if (others.isNotEmpty()) {
                val sameFile = others.any { it % 8 == ff }; val sameRank = others.any { it / 8 == fr }
                sb.append(if (!sameFile) "${'a' + ff}" else if (!sameRank) "${'1' + fr}" else "${'a' + ff}${'1' + fr}")
            }
            if (cap) sb.append('x')
            sb.append("${'a' + tf}${'1' + tr}")
        }
        return sb.toString() + chk
    }

    fun pvSan(fen: String, pv: String, max: Int = 5): String {
        val parts = fen.split(" ")
        var c = Chess.fromFen(parts[0]); var white = parts[1] == "w"; var num = parts.getOrNull(5)?.toIntOrNull() ?: 1
        val out = ArrayList<String>(); var first = true
        for (m in pv.split(" ").take(max)) {
            if (m.length < 4) break
            val p = c[m[1] - '1'][m[0] - 'a']
            if (p == '.' || isW(p) != white) break
            val s = san(c, m)
            out += if (white) "$num.$s" else if (first) "$num…$s" else s
            c = Chess.applyMove(c, m); if (!white) num++; white = !white; first = false
        }
        return out.joinToString(" ")
    }

    // ------------------------------------------------------------------ por qué se juega una jugada
    private fun reasons(b: Array<CharArray>, uci: String, noReplies: Boolean, fullmove: Int): List<String> {
        val a = Chess.applyMove(b, uci)
        val ff = uci[0] - 'a'; val fr = uci[1] - '1'; val tf = uci[2] - 'a'; val tr = uci[3] - '1'
        val from = fr * 8 + ff; val to = tr * 8 + tf
        val piece = b[fr][ff]; val me = isW(piece); val up = piece.uppercaseChar()
        val ep = up == 'P' && ff != tf && b[tr][tf] == '.'
        val captured = if (ep) (if (me) 'p' else 'P') else b[tr][tf]
        val capSq = if (ep) fr * 8 + tf else to
        val promo = if (uci.length > 4) uci[4].uppercaseChar() else null
        val mv = v(piece)
        val out = ArrayList<String>()

        val ek = kingSq(a, !me)
        val checkers = if (ek >= 0) attackers(a, ek / 8, ek % 8, me) else emptyList()
        val check = checkers.isNotEmpty()
        if (check && noReplies) out += "da jaque mate: el rey no tiene escapatoria"
        else if (!check && noReplies) out += "deja al rival sin jugadas legales (tablas por ahogado)"
        else if (check) out += if (to !in checkers) "da jaque descubierto: al apartarse ${art(piece)} ${nm(piece)}, otra pieza abre su línea contra el rey"
        else "da jaque con ${art(piece)} ${nm(piece)} y obliga al rival a responder"

        if (promo != null) out += "corona el peón a ${nm(promo)} y convierte su avance en material"
        if (up == 'K' && abs(tf - ff) == 2) out += "enroca ${if (tf > ff) "corto" else "largo"}: pone al rey a salvo y activa la torre"

        if (captured != '.') {
            val cv = v(captured)
            val atk = attackers(a, tr, tf, !me); val def = attackers(a, tr, tf, me)
            val what = if (ep) "captura al paso el peón de ${sqn(capSq)}" else "captura ${art(captured)} ${nm(captured)} de ${sqn(to)}"
            out += when {
                atk.isEmpty() -> "$what y gana $cv ${if (cv == 1) "punto" else "puntos"} de material sin que el rival pueda recuperarlo"
                cv > mv -> "$what: aunque ${art(piece)} ${nm(piece)} queda atacada, el cambio gana material ($cv por $mv)"
                cv == mv -> "$what e inicia un cambio de piezas de igual valor"
                def.isNotEmpty() -> "$what: cambia $mv por $cv, algo que solo compensa por razones posicionales o tácticas"
                else -> "$what, pero ${art(piece)} ${nm(piece)} queda atacada sin protección"
            }
        }

        // amenazas creadas por la pieza movida
        val threats = attacksFrom(a, tr, tf).filter { s ->
            val p = at(a, s)
            p != '.' && isW(p) != me && p.uppercaseChar() != 'K' && (v(p) > mv || attackers(a, s / 8, s % 8, !me).isEmpty())
        }
        if (threats.size >= 2) out += "crea una horquilla: ataca a la vez " + threats.take(3).joinToString(" y ") { "${art(at(a, it))} ${nm(at(a, it))} de ${sqn(it)}" }
        else if (threats.size == 1) {
            val s = threats[0]; val p = at(a, s)
            val und = attackers(a, s / 8, s % 8, !me).isEmpty()
            out += "amenaza ${art(p)} ${nm(p)} de ${sqn(s)}" + if (und) ", que está sin protección" else ", de mayor valor que la pieza atacante"
        }

        // clavadas y ataques en rayos X de piezas de largo alcance
        if (up == 'B' || up == 'R' || up == 'Q') {
            val dirs = when (up) { 'B' -> DIAG; 'R' -> ORTH; else -> DIAG + ORTH }
            loop@ for ((dr, df) in dirs) {
                var r = tr + dr; var f = tf + df; var x = -1; var y = -1
                while (r in 0..7 && f in 0..7) {
                    val p = a[r][f]
                    if (p != '.') {
                        if (x < 0) { if (isW(p) == me || p.uppercaseChar() == 'K') continue@loop; x = r * 8 + f }
                        else { y = r * 8 + f; break }
                    }
                    r += dr; f += df
                }
                if (x >= 0 && y >= 0 && isW(at(a, y)) != me) {
                    val px = at(a, x); val py = at(a, y)
                    if (py.uppercaseChar() == 'K') { out += "clava ${art(px)} ${nm(px)} de ${sqn(x)} contra el rey: no puede moverse sin exponerlo"; break@loop }
                    else if (v(py) > v(px)) { out += "clava ${art(px)} ${nm(px)} de ${sqn(x)} contra ${art(py)} ${nm(py)} de ${sqn(y)}"; break@loop }
                    else if (v(px) > v(py)) { out += "ataca en rayos X: si ${art(px)} ${nm(px)} de ${sqn(x)} se aparta, cae ${art(py)} ${nm(py)} de ${sqn(y)}"; break@loop }
                }
            }
        }

        // piezas propias amenazadas que quedan a salvo
        if (captured == '.') {
            if (hanging(b, from) && !hanging(a, to)) out += "pone a salvo ${art(piece)} ${nm(piece)}, que estaba atacada"
            else for (r in 0..7) for (f in 0..7) {
                val s = r * 8 + f
                if (s != from && s != to && at(b, s) != '.' && isW(at(b, s)) == me && hanging(b, s) && !hanging(a, s) && out.size < 3)
                    out += "defiende ${art(at(b, s))} ${nm(at(b, s))} de ${sqn(s)}, que estaba amenazada"
            }
        }

        // principios generales
        if (fullmove <= 15 && (up == 'N' || up == 'B') && fr == (if (me) 0 else 7)) {
            val ctr = setOf(27, 28, 35, 36)
            val n = attacksFrom(a, tr, tf).count { it in ctr } + if (to in ctr) 1 else 0
            out += "desarrolla ${art(piece)} ${nm(piece)} de ${if (ff >= 4) "rey" else "dama"} a ${sqn(to)}" + if (n > 0) " y presiona el centro" else ""
        }
        if (up == 'P' && captured == '.' && fullmove <= 15 && tf in 3..4 && tr == (if (me) 3 else 4))
            out += "ocupa el centro con el peón: gana espacio y abre líneas para alfil y dama"
        if (up == 'Q' && captured == '.' && !check && fullmove <= 7)
            out += "saca la dama muy pronto: puede perder tiempo si el rival la ataca con piezas menores"
        if (up == 'K' && abs(tf - ff) != 2 && fullmove <= 20 && ff == 4 && fr == (if (me) 0 else 7))
            out += "mueve el rey antes de enrocar, por lo que pierde el derecho a hacerlo"
        if (up == 'P' && captured == '.') {
            val ahead = if (me) (tr + 1)..7 else 0..(tr - 1)
            val passed = (maxOf(0, tf - 1)..minOf(7, tf + 1)).none { f -> ahead.any { r -> a[r][f] == (if (me) 'p' else 'P') } }
            if (passed && (if (me) tr >= 4 else tr <= 3)) out += "avanza su peón pasado: nada lo frena en su camino a la coronación"
        }

        if (out.isEmpty()) {
            val m0 = attacksFrom(b, fr, ff).size; val m1 = attacksFrom(a, tr, tf).size
            out += if (m1 > m0) "activa ${art(piece)} ${nm(piece)}: pasa de controlar $m0 a $m1 casillas"
            else "reubica ${art(piece)} ${nm(piece)} de ${sqn(from)} a ${sqn(to)} para mejorar la coordinación de sus piezas"
        }
        return out.take(3)
    }

    // ------------------------------------------------------------------ evaluación
    private fun cp(an: StockfishEngine.Analysis): Int {
        val m = an.mate
        return if (m != null) (if (m > 0) 10000 - m * 10 else -10000 - m * 10) else (an.cp ?: 0)
    }

    private fun evalPhrase(cpW: Int, mateW: Int?): String {
        if (mateW != null) return "mate forzado en ${abs(mateW)} a favor de ${side(mateW > 0)}"
        val a = abs(cpW); val s = side(cpW > 0); val f = fmt(cpW)
        return when {
            a < 25 -> "posición igualada ($f)"
            a < 70 -> "ligera ventaja de $s ($f)"
            a < 180 -> "ventaja clara de $s ($f)"
            a < 400 -> "ventaja decisiva de $s ($f)"
            else -> "posición ganadora para $s ($f)"
        }
    }

    /** Comentario completo: qué significó la última jugada, si fue buena, y por qué se recomienda la siguiente. */
    fun build(ctx: Ctx?, an0: StockfishEngine.Analysis?, an1: StockfishEngine.Analysis?, fen1: String, mySide: Char): String {
        val sb = StringBuilder()
        if (ctx != null) {
            val p0 = ctx.fenBefore.split(" "); val b0 = Chess.fromFen(p0[0]); val mover = p0[1][0]
            val fm0 = p0.getOrNull(5)?.toIntOrNull() ?: 1
            val b1 = Chess.fromFen(ctx.fenAfter.substringBefore(" "))
            val who = if (mover == mySide) "Tú" else "Rival"
            sb.append("🗨 $who (${if (mover == 'w') "blancas" else "negras"}): ${san(b0, ctx.uci)}\n")
            sb.append("• Significado: ${reasons(b0, ctx.uci, ctx.noReplies, fm0).joinToString("; ")}.\n")
            if (an0 != null && an1 != null && an0.depth > 0 && an1.depth > 0) {
                val loss = cp(an0) + cp(an1)                       // lo que cede el que movió respecto a su mejor opción
                val pawns = String.format(Locale.US, "%.1f", loss / 100.0)
                val q = when {
                    loss <= 8 -> if (ctx.uci == an0.best) "Es la jugada que prefería el motor." else "Jugada de primer nivel, equivalente a la mejor."
                    loss <= 30 -> "Buena jugada."
                    loss <= 75 -> "Imprecisión: cede $pawns peones frente a la mejor opción."
                    loss <= 160 -> "Error: cede $pawns peones de ventaja."
                    else -> "Error grave: cede unos $pawns peones."
                }
                val stm1 = ctx.fenAfter.split(" ")[1][0]
                val evW = if (stm1 == 'w') cp(an1) else -cp(an1)
                val mateW = an1.mate?.let { if (stm1 == 'w') it else -it }
                sb.append("• Valoración: $q Tras ella: ${evalPhrase(evW, mateW)}.\n")
                if (loss > 75 && an0.best != ctx.uci) {
                    sb.append("• Mejor era ${san(b0, an0.best)}: ${reasons(b0, an0.best, false, fm0).firstOrNull() ?: "mantenía la ventaja"}.\n")
                    reasons(b1, an1.best, false, fm0).firstOrNull()?.let { sb.append("• Ahora el rival puede ${san(b1, an1.best)}: $it.\n") }
                }
            }
            ctx.opening?.let { sb.append("• Apertura: $it.\n") }
        }
        if (an1 != null) {
            val p1 = fen1.split(" "); val b1 = Chess.fromFen(p1[0]); val stm = p1[1][0]
            val fm1 = p1.getOrNull(5)?.toIntOrNull() ?: 1
            val who = if (stm == mySide) "Te recomiendo" else "El motor jugaría"
            sb.append("\n💡 $who ${san(b1, an1.best)}: ${reasons(b1, an1.best, false, fm1).joinToString("; ")}.")
            if (an1.depth > 0) {
                val evW = if (stm == 'w') cp(an1) else -cp(an1)
                val mateW = an1.mate?.let { if (stm == 'w') it else -it }
                sb.append(" Con ella: ${evalPhrase(evW, mateW)}.")
                if (an1.pv.contains(" ")) sb.append("\n• Línea principal: ${pvSan(fen1, an1.pv, 5)}")
            }
        }
        return sb.toString().trim()
    }
}
