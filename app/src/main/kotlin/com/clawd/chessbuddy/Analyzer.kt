package com.clawd.chessbuddy

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.Locale

object Analyzer {
    const val BLUE = 0xCC2979FF.toInt()   // blancas
    const val RED = 0xCCFF3D3D.toInt()    // negras

    data class Arrow(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val sq: Float, val color: Int, val thick: Boolean)
    data class Result(val text: String, val footer: String, val arrows: List<Arrow>)

    private class BoardInfo(val canon: Array<CharArray>, val whiteBottom: Boolean, val box: RectF, val model: String, val geminiMs: Long)
    private class Pick(val side: Char, val an: StockfishEngine.Analysis, val piece: Char)

    // Recordamos dónde está el tablero para buscarlo más rápido la próxima vez
    @Volatile private var lastBoard: RectF? = null

    suspend fun run(ctx: Context, bmp: Bitmap, key: String, engine: StockfishEngine): Result = withContext(Dispatchers.IO) {
        val t0 = SystemClock.elapsedRealtime()

        // 1) El tablero se localiza por píxeles (exacto), no con Gemini
        val box = BoardFinder.find(bmp, lastBoard)
            ?: return@withContext Result("No encuentro el tablero 🧐 Asegúrate de que se vea completo en pantalla.", "", emptyList())
        lastBoard = box

        // 2) Gemini solo lee las piezas del recorte (2 intentos si la lectura es imposible)
        var found: BoardInfo? = null
        var err = ""
        for (attempt in 1..2) {
            val (i, e) = readBoard(ctx, bmp, key, box)
            err = e
            if (i != null && Chess.plausible(i.canon)) { found = i; break }
            if (i != null) err = "La lectura de las piezas fue dudosa 😿 Inténtalo otra vez."
        }
        val board = found ?: return@withContext Result(err, "", emptyList())
        val sq = box.width() / 8f
        val canon = board.canon
        val base = Chess.placement(canon)

        // Stockfish: mejor jugada para blancas y para negras (sin adivinar a quién le toca)
        val picks = mutableListOf<Pick>()
        val notes = mutableMapOf<Char, String>()
        for (side in listOf('w', 'b')) {
            val otherKingInCheck = Chess.kingAttacked(canon, white = side == 'b')
            if (otherKingInCheck) { notes[side] = "no aplica (el rey ${if (side == 'w') "negro" else "blanco"} está en jaque)"; continue }
            val an = engine.analyze("$base $side - - 0 1")
            if (an == null) { notes[side] = "sin jugadas legales"; continue }
            val fr = an.best[1] - '1'; val ff = an.best[0] - 'a'
            val piece = canon[fr][ff]
            if (piece == '.' || piece.isUpperCase() != (side == 'w')) { notes[side] = "no pude calcularla"; continue }
            picks += Pick(side, an, piece)
        }

        val arrows = picks.map { p ->
            val a = p.an.best
            val s = Chess.center(a[0] - 'a', a[1] - '1', board.whiteBottom, board.box.left, board.box.top, board.box.right, board.box.bottom)
            val e = Chess.center(a[2] - 'a', a[3] - '1', board.whiteBottom, board.box.left, board.box.top, board.box.right, board.box.bottom)
            Arrow(s.x, s.y, e.x, e.y, sq, if (p.side == 'w') BLUE else RED, true)
        }

        fun line(side: Char): String {
            val label = if (side == 'w') "🔵 Blancas" else "🔴 Negras"
            val p = picks.firstOrNull { it.side == side } ?: return "$label: ${notes[side] ?: "—"}"
            val a = p.an.best
            var s = "$label: ${Chess.pieceName(p.piece)} de ${a.substring(0, 2)} a ${a.substring(2, 4)}"
            if (a.length > 4) s += " y corona a ${Chess.pieceName(a[4])}"
            val m = p.an.mate
            if (m != null && m > 0) s += " · mate en $m"
            return s
        }

        val total = (SystemClock.elapsedRealtime() - t0) / 1000.0
        val nodes = picks.sumOf { it.an.nodes }
        val depth = picks.maxOfOrNull { it.an.depth } ?: 0
        val nodesTxt = if (nodes >= 1_000_000) String.format(Locale.US, "%.1fM", nodes / 1e6) else "${nodes / 1000}k"
        val footer = "⚙ ${engine.engineName} · prof. $depth · $nodesTxt nodos\n" +
            "Gemini ${board.model} ${String.format(Locale.US, "%.1f", board.geminiMs / 1000.0)}s · total ${String.format(Locale.US, "%.1f", total)}s"
        Result(line('w') + "\n" + line('b'), footer, arrows)
    }

    /** Gemini lee las piezas del recorte exacto del tablero. Devuelve (info, mensaje de error). */
    private fun readBoard(ctx: Context, bmp: Bitmap, key: String, box: RectF): Pair<BoardInfo?, String> {
        val W = bmp.width; val H = bmp.height
        val m = box.width() * 0.02f
        val x = (box.left - m).toInt().coerceIn(0, W - 1)
        val y = (box.top - m).toInt().coerceIn(0, H - 1)
        val x2 = (box.right + m).toInt().coerceIn(x + 1, W)
        val y2 = (box.bottom + m).toInt().coerceIn(y + 1, H)
        val part = Bitmap.createBitmap(bmp, x, y, x2 - x, y2 - y)
        val targetW = 560
        val small = if (part.width > targetW)
            Bitmap.createScaledBitmap(part, targetW, (part.height * targetW.toFloat() / part.width).toInt(), true) else part
        val jpeg = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()

        val t = SystemClock.elapsedRealtime()
        val (model, read) = try {
            ModelManager.run(ctx, key) { mm -> Gemini.readBoard(key, mm, jpeg) }
        } catch (e: Gemini.HttpError) {
            return null to (if (e.isKeyProblem) "Tu API key de Gemini no es válida 🔑 Revísala en la app." else "Gemini respondió ${e.code} 😿")
        } catch (e: Exception) {
            return null to "No pude hablar con Gemini 😿 ${e.message?.take(120)}"
        }
        val ms = SystemClock.elapsedRealtime() - t

        if (!read.found) return null to "No veo piezas en el tablero 🧐"
        val grid = Chess.expand(read.placement) ?: return null to "No pude leer bien las piezas 😿 Inténtalo otra vez."
        // La orientación se deduce de las piezas (peones blancos vs. negros); Gemini solo desempata
        val whiteBottom = Chess.detectWhiteBottom(grid) ?: read.whiteBottom
        val canon = Chess.canonical(grid, whiteBottom)
        if (!Chess.kingsOk(canon)) return null to "No encuentro los dos reyes, la lectura falló 😿 Inténtalo otra vez."
        return BoardInfo(canon, whiteBottom, box, model, ms) to ""
    }
}
