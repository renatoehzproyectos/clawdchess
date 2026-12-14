package com.clawd.chessbuddy

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import kotlin.math.hypot

/** Capa transparente a pantalla completa que dibuja las flechas. No intercepta toques. */
class ArrowsView(c: Context) : View(c) {
    private var arrows: List<Analyzer.Arrow> = emptyList()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    fun set(a: List<Analyzer.Arrow>) { arrows = a; invalidate() }

    override fun onDraw(c: Canvas) {
        for (a in arrows) {
            val dx = a.x2 - a.x1; val dy = a.y2 - a.y1
            val len = hypot(dx, dy)
            if (len < 1f) continue
            val ux = dx / len; val uy = dy / len
            val headLen = a.sq * 0.5f
            val headW = a.sq * 0.6f
            val w = if (a.thick) a.sq * 0.24f else a.sq * 0.15f
            line.color = a.color; line.strokeWidth = w
            fill.color = a.color
            val bx = a.x2 - ux * headLen; val by = a.y2 - uy * headLen
            c.drawLine(a.x1, a.y1, bx, by, line)
            c.drawCircle(a.x1, a.y1, w * 0.9f, fill)
            val px = -uy * headW / 2; val py = ux * headW / 2
            val path = Path().apply {
                moveTo(a.x2, a.y2); lineTo(bx + px, by + py); lineTo(bx - px, by - py); close()
            }
            c.drawPath(path, fill)
        }
    }
}
