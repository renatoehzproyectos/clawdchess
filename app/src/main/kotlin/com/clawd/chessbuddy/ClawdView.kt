package com.clawd.chessbuddy

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

/** Mascota original dibujada en estilo pixel, inspirada en Clawd. Para usar tu propio arte, cambia esta vista por un ImageView. */
class ClawdView(c: Context) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        val u = minOf(width / 12f, height / 8.6f)
        val ox = (width - 12 * u) / 2f
        val oy = (height - 8.6f * u) / 2f
        fun rect(x1: Float, y1: Float, x2: Float, y2: Float, color: Int) {
            p.color = color
            c.drawRect(ox + x1 * u, oy + y1 * u, ox + x2 * u, oy + y2 * u, p)
        }
        val body = Color.parseColor("#D97757")
        val dark = Color.parseColor("#2B1A14")
        rect(0f, 3f, 2f, 5f, body)       // brazo izq
        rect(10f, 3f, 12f, 5f, body)     // brazo der
        rect(2f, 1f, 10f, 6.2f, body)    // cuerpo
        for (x in listOf(3f, 5f, 7f, 9f)) rect(x, 6.2f, x + 1f, 8.4f, body) // patitas
        rect(4f, 2.2f, 5f, 4f, dark)     // ojos
        rect(7f, 2.2f, 8f, 4f, dark)
        rect(3f, 4.2f, 4f, 5.2f, 0x66FF9DA8)  // mejillas
        rect(8f, 4.2f, 9f, 5.2f, 0x66FF9DA8)
    }
}
