package com.clawd.chessbuddy

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import kotlin.math.hypot

data class Arrow(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val sq: Float, val color: Int)

object Colors {
    val BLUE = 0xCC2979FF.toInt()   // blancas
    val RED = 0xCCFF3D3D.toInt()    // negras
}

fun drawArrow(c: Canvas, a: Arrow, line: Paint, fill: Paint) {
    val dx = a.x2 - a.x1; val dy = a.y2 - a.y1
    val len = hypot(dx, dy)
    if (len < 1f) return
    val ux = dx / len; val uy = dy / len
    val headLen = a.sq * 0.5f
    val headW = a.sq * 0.6f
    val w = a.sq * 0.2f
    line.color = a.color; line.strokeWidth = w
    fill.color = a.color
    val bx = a.x2 - ux * headLen; val by = a.y2 - uy * headLen
    c.drawLine(a.x1, a.y1, bx, by, line)
    c.drawCircle(a.x1, a.y1, w * 0.9f, fill)
    val px = -uy * headW / 2; val py = ux * headW / 2
    val path = Path().apply { moveTo(a.x2, a.y2); lineTo(bx + px, by + py); lineTo(bx - px, by - py); close() }
    c.drawPath(path, fill)
}

/** Capa transparente a pantalla completa con las flechas y la casilla seleccionada. No intercepta toques. */
class ArrowsView(c: Context) : View(c) {
    private var arrows: List<Arrow> = emptyList()
    private var selected: RectF? = null
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sel = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFFFFD54F.toInt() }

    fun set(a: List<Arrow>) { arrows = a; invalidate() }
    fun setSelected(r: RectF?) { selected = r; invalidate() }

    override fun onDraw(c: Canvas) {
        selected?.let { sel.strokeWidth = it.width() * 0.07f; c.drawRect(it, sel) }
        for (a in arrows) drawArrow(c, a, line, fill)
    }
}
