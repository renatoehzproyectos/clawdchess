package com.clawd.chessbuddy

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

object Gemini {

    class HttpError(val code: Int, val body: String) : Exception("Gemini $code: ${body.take(160)}") {
        val isKeyProblem get() = code == 401 || body.contains("API_KEY_INVALID") ||
            body.contains("API key not valid") || body.contains("API key expired")
    }

    data class BoardRead(
        val found: Boolean, val placement: String, val whiteBottom: Boolean,
        val left: Float, val top: Float, val right: Float, val bottom: Float // 0..1000
    )

    private const val BASE = "https://generativelanguage.googleapis.com/v1beta"

    private fun open(url: String, key: String, post: Boolean): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = if (post) "POST" else "GET"
        c.connectTimeout = 10000; c.readTimeout = 45000
        c.setRequestProperty("x-goog-api-key", key)
        if (post) { c.doOutput = true; c.setRequestProperty("Content-Type", "application/json") }
        return c
    }

    private fun read(c: HttpURLConnection): String {
        val code = c.responseCode
        val txt = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        if (code !in 200..299) throw HttpError(code, txt)
        return txt
    }

    /** Lista los modelos que soportan generateContent con esta API key. */
    fun listModels(key: String): List<String> {
        val out = mutableListOf<String>()
        var token = ""
        repeat(3) {
            val j = JSONObject(read(open("$BASE/models?pageSize=200$token", key, false)))
            val arr = j.optJSONArray("models") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val m = arr.getJSONObject(i)
                val methods = m.optJSONArray("supportedGenerationMethods")?.toString() ?: ""
                if ("generateContent" in methods) out += m.getString("name").removePrefix("models/")
            }
            val next = j.optString("nextPageToken", "")
            if (next.isEmpty()) return out
            token = "&pageToken=$next"
        }
        return out
    }

    // --- Configuración de "thinking": lo apagamos para ir rápido; cada modelo acepta una forma distinta ---
    private val thinkChoice = ConcurrentHashMap<String, Int>()
    private fun thinkConfigs(model: String): List<JSONObject?> {
        val budget = JSONObject().put("thinkingBudget", 0)
        val level = JSONObject().put("thinkingLevel", "minimal")
        return when {
            "gemini-3" in model -> listOf(level, budget, null)
            "pro" in model -> listOf(null)
            else -> listOf(budget, level, null)
        }
    }

    private fun generate(key: String, model: String, body: JSONObject): String {
        val cfgs = thinkConfigs(model)
        var last: HttpError? = null
        for (i in (thinkChoice[model] ?: 0) until cfgs.size) {
            val b = JSONObject(body.toString())
            cfgs[i]?.let { b.getJSONObject("generationConfig").put("thinkingConfig", it) }
            try {
                val c = open("$BASE/models/$model:generateContent", key, true)
                c.outputStream.use { it.write(b.toString().toByteArray()) }
                val txt = read(c)
                thinkChoice[model] = i
                val parts = JSONObject(txt).optJSONArray("candidates")?.optJSONObject(0)
                    ?.optJSONObject("content")?.optJSONArray("parts") ?: return ""
                val sb = StringBuilder()
                for (k in 0 until parts.length()) {
                    val p = parts.getJSONObject(k)
                    if (!p.optBoolean("thought", false)) sb.append(p.optString("text"))
                }
                return sb.toString().trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
            } catch (e: HttpError) {
                if (e.code == 400 && !e.isKeyProblem && "think" in e.body.lowercase() && i < cfgs.size - 1) { last = e; continue }
                throw e
            }
        }
        throw last ?: IllegalStateException("sin configuración")
    }

    /** Petición mínima para medir si un modelo responde y cuánto tarda. */
    fun ping(key: String, model: String) {
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", "Reply with: ok")))))
            .put("generationConfig", JSONObject().put("maxOutputTokens", 64).put("temperature", 0))
        generate(key, model, body)
    }

    private fun obj(vararg props: Pair<String, String>) = JSONObject().apply {
        put("type", "OBJECT")
        put("properties", JSONObject().apply { props.forEach { (k, t) -> put(k, JSONObject().put("type", t)) } })
        put("required", JSONArray(props.map { it.first }))
    }

    fun readBoard(key: String, model: String, jpeg: ByteArray): BoardRead {
        val prompt = """
You are a precise chess board reader. The image contains a chess game (a phone screenshot or a crop of the board).
Find the 8x8 board and read EVERY piece carefully (do not confuse bishops/knights or queens/kings).
Piece colour: light-coloured pieces are WHITE and dark-coloured pieces are BLACK, regardless of the square colour.
Return JSON with:
- found: true if a chess board is visible.
- placement: FEN-style piece placement describing the board EXACTLY AS DISPLAYED ON SCREEN: first the TOP row of the screen read left to right, then the next row down, ... 8 rows separated by '/'. Digits = consecutive empty squares. Uppercase = white pieces (PNBRQK), lowercase = black pieces (pnbrqk). Do NOT flip or reorder anything.
- white_at_bottom: true if the white pieces' home side is at the bottom of the screen.
- left, top, right, bottom: bounding box of the 8x8 grid of squares only (exclude frame, labels, captured pieces), integers 0-1000 relative to the image width (left/right) and height (top/bottom).
""".trimIndent()
        val body = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().put("parts", JSONArray()
                .put(JSONObject().put("inline_data", JSONObject()
                    .put("mime_type", "image/jpeg")
                    .put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP))))
                .put(JSONObject().put("text", prompt)))))
            put("generationConfig", JSONObject()
                .put("temperature", 0)
                .put("maxOutputTokens", 512)
                .put("responseMimeType", "application/json")
                .put("responseSchema", obj(
                    "found" to "BOOLEAN", "placement" to "STRING", "white_at_bottom" to "BOOLEAN",
                    "left" to "INTEGER", "top" to "INTEGER", "right" to "INTEGER", "bottom" to "INTEGER")))
        }
        val j = JSONObject(generate(key, model, body))
        return BoardRead(
            j.optBoolean("found", false), j.optString("placement", ""), j.optBoolean("white_at_bottom", true),
            j.optDouble("left", 0.0).toFloat(), j.optDouble("top", 0.0).toFloat(),
            j.optDouble("right", 1000.0).toFloat(), j.optDouble("bottom", 1000.0).toFloat()
        )
    }
}
