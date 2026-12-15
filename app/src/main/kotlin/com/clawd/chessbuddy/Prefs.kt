package com.clawd.chessbuddy

import android.content.Context
import android.graphics.RectF

/** Guarda la calibración del tablero (4 puntos) y de qué lado estás jugando. */
object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("clawd", Context.MODE_PRIVATE)

    fun board(c: Context): RectF? {
        val s = sp(c)
        if (!s.contains("l")) return null
        return RectF(s.getFloat("l", 0f), s.getFloat("t", 0f), s.getFloat("r", 0f), s.getFloat("b", 0f))
    }

    fun whiteBottom(c: Context): Boolean = sp(c).getBoolean("wb", true)

    fun saveBoard(c: Context, r: RectF, whiteBottom: Boolean) {
        sp(c).edit().putFloat("l", r.left).putFloat("t", r.top).putFloat("r", r.right).putFloat("b", r.bottom)
            .putBoolean("wb", whiteBottom).apply()
    }

    fun setWhiteBottom(c: Context, wb: Boolean) { sp(c).edit().putBoolean("wb", wb).apply() }
}
