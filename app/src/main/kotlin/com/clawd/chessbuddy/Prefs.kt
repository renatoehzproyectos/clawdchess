package com.clawd.chessbuddy

import android.content.Context
import android.graphics.RectF
import org.json.JSONArray
import org.json.JSONObject

data class Profile(val name: String, val rect: RectF, val whiteBottom: Boolean)

/** Calibración activa + lista de calibraciones guardadas. */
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

    // ---- calibraciones guardadas ----
    fun profiles(c: Context): MutableList<Profile> {
        val out = ArrayList<Profile>()
        try {
            val a = JSONArray(sp(c).getString("profiles", "[]"))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out += Profile(o.getString("n"),
                    RectF(o.getDouble("l").toFloat(), o.getDouble("t").toFloat(), o.getDouble("r").toFloat(), o.getDouble("b").toFloat()),
                    o.getBoolean("wb"))
            }
        } catch (_: Exception) {}
        return out
    }

    private fun write(c: Context, list: List<Profile>) {
        val a = JSONArray()
        for (p in list) a.put(JSONObject().put("n", p.name).put("l", p.rect.left.toDouble()).put("t", p.rect.top.toDouble())
            .put("r", p.rect.right.toDouble()).put("b", p.rect.bottom.toDouble()).put("wb", p.whiteBottom))
        sp(c).edit().putString("profiles", a.toString()).apply()
    }

    /** Guarda la calibración con nombre automático. Si ya existe una igual (±3 px), devuelve la existente. */
    fun addProfile(c: Context, r: RectF, wb: Boolean): String {
        val list = profiles(c)
        list.firstOrNull {
            it.whiteBottom == wb && Math.abs(it.rect.left - r.left) < 3 && Math.abs(it.rect.top - r.top) < 3 &&
                Math.abs(it.rect.width() - r.width()) < 3
        }?.let { return it.name }
        var n = list.size + 1
        while (list.any { it.name == "Tablero $n" }) n++
        list += Profile("Tablero $n", RectF(r), wb)
        write(c, list)
        return "Tablero $n"
    }

    fun deleteProfile(c: Context, index: Int) {
        val list = profiles(c)
        if (index in list.indices) { list.removeAt(index); write(c, list) }
    }

    fun renameProfile(c: Context, index: Int, name: String) {
        val list = profiles(c)
        if (index in list.indices) { list[index] = list[index].copy(name = name.trim().ifEmpty { list[index].name }); write(c, list) }
    }
}
