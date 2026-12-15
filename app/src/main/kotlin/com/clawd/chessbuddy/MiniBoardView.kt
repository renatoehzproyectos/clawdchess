package com.clawd.chessbuddy

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import kotlin.math.min

/** Tablero flotante pequeño: refleja la partida y también acepta toques para mover piezas (p. ej. las del rival). */
class MiniBoardView(c: Context) : View(c) {
    var placement = "8/8/8/8/8/8/8/8"
    var whiteBottom = true
    var selected = -1
    var targets: Set<Int> = emptySet()
    var lastMove: String? = null
    var arrows: List<Pair<String, Int>> = emptyList()
    var onSquare: ((Int, Int) -> Unit)? = null

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val glyphOk: Boolean by lazy { p.hasGlyph("\u265A") && p.hasGlyph("\u265E") }

    private fun glyph(k: Char) = when (k) {
        'K' -> "\u265A"; 'Q' -> "\u265B"; 'R' -> "\u265C"; 'B' -> "\u265D"; 'N' -> "\u265E"; else -> "\u265F\uFE0E"
    }

    private fun colOf(file: Int) = if (whiteBottom) file else 7 - file
    private fun rowOf(rank: Int) = if (whiteBottom) 7 - rank else rank

    override fun onDraw(c: Canvas) {
        val sq = min(width, height) / 8f
        val canon = Chess.fromFen(placement)
        val last = lastMove
        for (r in 0..7) for (col in 0..7) {
            val file = if (whiteBottom) col else 7 - col
            val rank = if (whiteBottom) 7 - r else r
            val x = col * sq; val y = r * sq
            p.style = Paint.Style.FILL
            p.color = if ((file + rank) % 2 == 1) 0xFFEEEED2.toInt() else 0xFF769656.toInt()
            c.drawRect(x, y, x + sq, y + sq, p)
            val s = file + 8 * rank
            if (last != null && last.length >= 4 &&
                (s == (last[0] - 'a') + 8 * (last[1] - '1') || s == (last[2] - 'a') + 8 * (last[3] - '1'))) {
                p.color = 0x66FFEB3B; c.drawRect(x, y, x + sq, y + sq, p)
            }
            if (s == selected) { p.color = 0x884FC3F7.toInt(); c.drawRect(x, y, x + sq, y + sq, p) }
        }
        for (r in 0..7) for (col in 0..7) {
            val file = if (whiteBottom) col else 7 - col
            val rank = if (whiteBottom) 7 - r else r
            val x = col * sq; val y = r * sq
            val ch = canon[rank][file]
            if (ch != '.') drawPiece(c, ch, x, y, sq)
            if ((file + 8 * rank) in targets) {
                p.style = Paint.Style.FILL; p.color = 0x99000000.toInt()
                if (ch == '.') c.drawCircle(x + sq / 2, y + sq / 2, sq * 0.16f, p)
                else { p.style = Paint.Style.STROKE; p.strokeWidth = sq * 0.08f; c.drawCircle(x + sq / 2, y + sq / 2, sq * 0.42f, p) }
            }
        }
        for ((uci, color) in arrows) {
            if (uci.length < 4) continue
            val x1 = (colOf(uci[0] - 'a') + 0.5f) * sq; val y1 = (rowOf(uci[1] - '1') + 0.5f) * sq
            val x2 = (colOf(uci[2] - 'a') + 0.5f) * sq; val y2 = (rowOf(uci[3] - '1') + 0.5f) * sq
            drawArrow(c, Arrow(x1, y1, x2, y2, sq, color), line, fill)
        }
    }

    private fun drawPiece(c: Canvas, ch: Char, x: Float, y: Float, sq: Float) {
        val white = ch.isUpperCase()
        val text = if (glyphOk) glyph(ch.uppercaseChar()) else ch.uppercaseChar().toString()
        p.textSize = sq * 0.82f; p.textAlign = Paint.Align.CENTER
        val fm = p.fontMetrics
        val ty = y + sq / 2 - (fm.ascent + fm.descent) / 2
        p.style = Paint.Style.STROKE; p.strokeWidth = sq * 0.07f
        p.color = if (white) 0xFF1B1B1B.toInt() else 0xFFF2F2F2.toInt()
        c.drawText(text, x + sq / 2, ty, p)
        p.style = Paint.Style.FILL
        p.color = if (white) 0xFFFFFFFF.toInt() else 0xFF1B1B1B.toInt()
        c.drawText(text, x + sq / 2, ty, p)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_UP -> {
                val sq = min(width, height) / 8f
                val col = (e.x / sq).toInt().coerceIn(0, 7); val row = (e.y / sq).toInt().coerceIn(0, 7)
                onSquare?.invoke(if (whiteBottom) col else 7 - col, if (whiteBottom) 7 - row else row)
                return true
            }
        }
        return true
    }
}
