package com.clawd.chessbuddy

import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.math.abs

object Analyzer {
    const val BLUE = 0xCC2979FF.toInt()   // blancas
    const val RED = 0xCCFF3D3D.toInt()    // negras

    data class Arrow(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val sq: Float, val color: Int, val thick: Boolean)
    data class Result(val text: String, val arrows: List<Arrow>)

    private class Pick(val side: Char, val an: StockfishEngine.Analysis, val piece: Char, val captured: Char)

    suspend fun run(bmp: Bitmap, key: String, model: String, engine: StockfishEngine): Result =
        withContext(Dispatchers.IO) {
            // 1) Gemini lee el tablero
            val scaled = if (bmp.width > 1080)
                Bitmap.createScaledBitmap(bmp, 1080, (bmp.height * 1080f / bmp.width).toInt(), true) else bmp
            val jpeg = ByteArrayOutputStream().also { scaled.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
            val read = Gemini.readBoard(key, model, jpeg)
            if (!read.found) return@withContext Result("No veo un tablero de ajedrez en la pantalla 🧐 Abre la partida y vuelve a intentarlo.", emptyList())

            val grid = Chess.expand(read.placement)
                ?: return@withContext Result("No pude leer bien las piezas 😿 Inténtalo otra vez.", emptyList())
            val canon = Chess.canonical(grid, read.whiteBottom)
            if (!Chess.kingsOk(canon))
                return@withContext Result("No encuentro los dos reyes, así que la lectura debió fallar 😿 Inténtalo otra vez.", emptyList())

            // 2) Cuadrícula del tablero en píxeles reales de pantalla
            val W = bmp.width.toFloat(); val H = bmp.height.toFloat()
            var l = read.left / 1000f * W; var r = read.right / 1000f * W
            var t = read.top / 1000f * H; var b = read.bottom / 1000f * H
            if (r - l < W * 0.3f || b - t < W * 0.3f)
                return@withContext Result("No pude ubicar el tablero en la pantalla 😿 Inténtalo otra vez.", emptyList())
            val size = ((r - l) + (b - t)) / 2f              // el tablero es cuadrado
            val cx = (l + r) / 2f; val cy = (t + b) / 2f
            l = cx - size / 2; r = cx + size / 2; t = cy - size / 2; b = cy + size / 2
            val sq = size / 8f

            // 3) Stockfish: mejor jugada para blancas y para negras
            val base = Chess.placement(canon)
            val picks = mutableListOf<Pick>()
            for (side in listOf('w', 'b')) {
                val an = engine.analyze("$base $side - - 0 1") ?: continue
                val (ff, fr) = an.best[0] - 'a' to an.best[1] - '1'
                val (tf, tr) = an.best[2] - 'a' to an.best[3] - '1'
                val piece = canon[fr][ff]
                if (piece == '.' || piece.isUpperCase() != (side == 'w')) continue // posición dudosa
                picks += Pick(side, an, piece, canon[tr][tf])
            }
            if (picks.isEmpty())
                return@withContext Result("No encuentro jugadas legales (¿partida terminada?) 🤔", emptyList())

            // 4) Flechas
            val arrows = picks.map { p ->
                val a = p.an.best
                val s = Chess.center(a[0] - 'a', a[1] - '1', read.whiteBottom, l, t, r, b)
                val e = Chess.center(a[2] - 'a', a[3] - '1', read.whiteBottom, l, t, r, b)
                Arrow(s.x, s.y, e.x, e.y, sq, if (p.side == 'w') BLUE else RED, p.side == read.sideToMove)
            }

            // 5) Gemini narra con la voz de Clawd
            val facts = buildString {
                append("Le toca mover a: ${if (read.sideToMove == 'w') "blancas" else "negras"}\n")
                for (side in listOf('w', 'b')) {
                    val p = picks.firstOrNull { it.side == side }
                    append(if (side == 'w') "JUGADA BLANCAS: " else "JUGADA NEGRAS: ")
                    if (p == null) append("ninguna\n") else {
                        val a = p.an.best
                        append("pieza=${Chess.pieceName(p.piece)}, de ${a.substring(0, 2)} a ${a.substring(2, 4)}")
                        if (p.captured != '.') append(", captura ${Chess.pieceName(p.captured)}")
                        if (a.length > 4) append(", promociona")
                        append(", evaluación (perspectiva blancas)=${evalText(p)}, línea principal UCI: ${p.an.pv.split(" ").take(6).joinToString(" ")}\n")
                    }
                }
            }
            val (wTxt, bTxt) = try { Gemini.narrate(key, model, facts) } catch (e: Exception) { "" to "" }

            fun line(side: Char): String? {
                val p = picks.firstOrNull { it.side == side } ?: return null
                val dot = if (side == 'w') "🔵 Blancas" else "🔴 Negras"
                val mark = if (side == read.sideToMove) " (te toca)" else ""
                val a = p.an.best
                val txt = (if (side == 'w') wTxt else bTxt).ifBlank {
                    "${Chess.pieceName(p.piece).replaceFirstChar { it.uppercase() }} ${a.substring(0, 2)} → ${a.substring(2, 4)} (${evalText(p)})"
                }
                return "$dot$mark: $txt"
            }
            Result(listOfNotNull(line(read.sideToMove), line(if (read.sideToMove == 'w') 'b' else 'w')).joinToString("\n\n"), arrows)
        }

    private fun evalText(p: Pick): String {
        val an = p.an
        an.mate?.let { m ->
            val moverWins = m > 0
            val winner = if (moverWins == (p.side == 'w')) "blancas" else "negras"
            return "mate en ${abs(m)} para $winner"
        }
        val cp = an.cp ?: return "?"
        val white = if (p.side == 'w') cp else -cp
        return String.format(Locale.US, "%+.2f", white / 100.0)
    }
}
