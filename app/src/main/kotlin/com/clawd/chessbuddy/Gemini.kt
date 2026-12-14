package com.clawd.chessbuddy

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object Gemini {

    data class BoardRead(
        val found: Boolean, val placement: String, val whiteBottom: Boolean, val sideToMove: Char,
        val left: Float, val top: Float, val right: Float, val bottom: Float // 0..1000
    )

    private fun call(key: String, model: String, body: JSONObject): String {
        val c = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            .openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 15000; c.readTimeout = 90000; c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("x-goog-api-key", key)
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = c.responseCode
        val txt = (if (code in 200..299) c.inputStream else c.errorStream).bufferedReader().use { it.readText() }
        if (code !in 200..299) error("Gemini $code: ${txt.take(250)}")
        val parts = JSONObject(txt).getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts")
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val p = parts.getJSONObject(i)
            if (!p.optBoolean("thought", false)) sb.append(p.optString("text"))
        }
        return sb.toString().trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
    }

    private fun obj(vararg props: Pair<String, String>) = JSONObject().apply {
        put("type", "OBJECT")
        put("properties", JSONObject().apply { props.forEach { (k, t) -> put(k, JSONObject().put("type", t)) } })
        put("required", JSONArray(props.map { it.first }))
    }

    fun readBoard(key: String, model: String, jpeg: ByteArray): BoardRead {
        val prompt = """
You are a precise chess board reader. The image is a phone screenshot that contains a chess game.
Find the 8x8 board and read EVERY piece carefully (do not confuse bishops/knights or queens/kings, and check each piece colour).
Return JSON with:
- found: true if a chess board is visible.
- placement: FEN-style piece placement describing the board EXACTLY AS DISPLAYED ON SCREEN: first the TOP row of the screen read left to right, then the next row down, ... 8 rows separated by '/'. Digits = consecutive empty squares. Uppercase = white pieces (PNBRQK), lowercase = black pieces (pnbrqk). Do NOT flip or reorder anything, even if black is at the bottom.
- white_at_bottom: true if white's side (white pieces' home rows) is at the bottom of the screen. Use pawn direction, coordinate labels and player names as clues.
- side_to_move: "w" or "b" using clues (highlighted last move, clocks, turn indicator, whose avatar is highlighted). If you cannot tell, "w".
- left, top, right, bottom: bounding box of the 8x8 grid of squares only (exclude frame, coordinate labels and captured pieces), integers 0-1000 relative to image width (left/right) and image height (top/bottom).
""".trimIndent()
        val body = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().put("parts", JSONArray()
                .put(JSONObject().put("text", prompt))
                .put(JSONObject().put("inline_data", JSONObject()
                    .put("mime_type", "image/jpeg")
                    .put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP)))))))
            put("generationConfig", JSONObject()
                .put("temperature", 0)
                .put("responseMimeType", "application/json")
                .put("responseSchema", obj(
                    "found" to "BOOLEAN", "placement" to "STRING", "white_at_bottom" to "BOOLEAN",
                    "side_to_move" to "STRING", "left" to "INTEGER", "top" to "INTEGER",
                    "right" to "INTEGER", "bottom" to "INTEGER")))
        }
        val j = JSONObject(call(key, model, body))
        return BoardRead(
            j.optBoolean("found", false), j.optString("placement", ""), j.optBoolean("white_at_bottom", true),
            if (j.optString("side_to_move", "w").lowercase().startsWith("b")) 'b' else 'w',
            j.optDouble("left", 0.0).toFloat(), j.optDouble("top", 0.0).toFloat(),
            j.optDouble("right", 1000.0).toFloat(), j.optDouble("bottom", 1000.0).toFloat()
        )
    }

    /** Devuelve (texto blancas, texto negras) en la voz de Clawd. */
    fun narrate(key: String, model: String, facts: String): Pair<String, String> {
        val prompt = """
Eres Clawd, una mascota flotante muy tierna y simpática que acompaña a una persona mientras juega ajedrez.
Habla en español, tuteando. Para cada jugada que te doy escribe 1-2 frases cortas (máx. 220 caracteres):
primero la jugada en lenguaje natural (ej. "Peón a e4"), luego POR QUÉ es la mejor.
Usa SOLO los datos del motor Stockfish que te paso (evaluación, línea principal, pieza, captura). No inventes jugadas ni variantes.
Sin markdown, sin listas. Si una jugada viene como "ninguna", deja ese texto vacío.

$facts
""".trimIndent()
        val body = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            put("generationConfig", JSONObject()
                .put("temperature", 0.7)
                .put("responseMimeType", "application/json")
                .put("responseSchema", obj("white" to "STRING", "black" to "STRING")))
        }
        val j = JSONObject(call(key, model, body))
        return j.optString("white") to j.optString("black")
    }
}
