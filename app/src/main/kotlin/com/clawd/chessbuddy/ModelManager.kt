package com.clawd.chessbuddy

import android.content.Context
import android.os.SystemClock
import org.json.JSONException
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Elige el modelo de Gemini automáticamente:
 *  - descubre los modelos disponibles para tu key,
 *  - mide cuáles responden y cuánto tardan (el más rápido va primero),
 *  - guarda los que no funcionan (404/400/403) para no volver a intentarlos.
 */
object ModelManager {
    private val cooldown = ConcurrentHashMap<String, Long>()
    private val FALLBACK = listOf("gemini-2.5-flash-lite", "gemini-2.5-flash", "gemini-flash-lite-latest", "gemini-flash-latest")
    private val EXCLUDE = listOf("tts", "image", "live", "embedding", "audio", "aqa", "imagen", "veo",
        "robotics", "computer-use", "learnlm", "banana", "dialog", "customtools")

    private fun tier(n: String) = when { "lite" in n -> 0; "flash" in n -> 1; "pro" in n -> 3; else -> 2 }
    private fun version(n: String) = Regex("gemini-(\\d+(?:\\.\\d+)?)").find(n)?.groupValues?.get(1)?.toDouble() ?: 50.0
    private fun preview(n: String) = if ("preview" in n || "exp" in n) 1 else 0
    private val heuristic = compareBy<String>({ tier(it) }, { preview(it) }, { -version(it) })

    private fun csv(c: Context, k: String) = Prefs.get(c, k).split(",").filter { it.isNotBlank() }
    private fun bad(c: Context) = csv(c, "bad_models").toMutableSet()
    fun markBad(c: Context, m: String) { Prefs.put(c, "bad_models", (bad(c) + m).joinToString(",")) }

    private fun latencies(c: Context): Map<String, Long> =
        Prefs.get(c, "latencies").split(";").mapNotNull {
            val p = it.split("="); if (p.size == 2) p[0] to (p[1].toLongOrNull() ?: return@mapNotNull null) else null
        }.toMap()

    private fun setLatency(c: Context, m: String, ms: Long) {
        val map = latencies(c).toMutableMap(); map[m] = ms
        Prefs.put(c, "latencies", map.entries.joinToString(";") { "${it.key}=${it.value}" })
    }

    fun reset(c: Context) {
        Prefs.put(c, "bad_models", ""); Prefs.put(c, "latencies", ""); Prefs.put(c, "model_list", ""); Prefs.put(c, "bench_ts", "")
        cooldown.clear()
    }

    fun summary(c: Context): String {
        val best = latencies(c).minByOrNull { it.value }
        return "Gemini auto: ${best?.let { "${it.key} (${it.value} ms)" } ?: "sin medir aún"} · descartados: ${bad(c).size}"
    }

    private fun all(c: Context, key: String): List<String> {
        val ts = Prefs.get(c, "model_list_ts").toLongOrNull() ?: 0L
        val cached = csv(c, "model_list")
        if (cached.isNotEmpty() && System.currentTimeMillis() - ts < 24 * 3600_000L) return cached
        val fetched = try {
            Gemini.listModels(key).filter { n -> n.contains("gemini") && EXCLUDE.none { it in n } }
        } catch (e: Gemini.HttpError) { if (e.isKeyProblem) throw e else emptyList() }
        catch (e: Exception) { emptyList() }
        val list = fetched.ifEmpty { FALLBACK }
        Prefs.put(c, "model_list", list.joinToString(","))
        Prefs.put(c, "model_list_ts", System.currentTimeMillis().toString())
        return list
    }

    private fun ordered(c: Context, key: String): List<String> {
        val bad = bad(c); val lat = latencies(c)
        val cands = all(c, key).filter { it !in bad }
        return cands.filter { it in lat }.sortedBy { lat[it] } + cands.filter { it !in lat }.sortedWith(heuristic)
    }

    /** Ejecuta [block] con el mejor modelo disponible; si falla, pasa al siguiente y recuerda los que no sirven. */
    fun <T> run(c: Context, key: String, block: (String) -> T): Pair<String, T> {
        var list = ordered(c, key)
        if (list.isEmpty()) { Prefs.put(c, "bad_models", ""); list = ordered(c, key) } // todos descartados: reintentar desde cero
        var last: Exception? = null
        for (m in list) {
            if ((cooldown[m] ?: 0L) > System.currentTimeMillis()) continue
            try {
                val t = SystemClock.elapsedRealtime()
                val r = block(m)
                setLatency(c, m, SystemClock.elapsedRealtime() - t)
                return m to r
            } catch (e: Gemini.HttpError) {
                when {
                    e.isKeyProblem -> throw e
                    e.code in listOf(400, 403, 404) -> markBad(c, m)
                    else -> cooldown[m] = System.currentTimeMillis() + 5 * 60_000L   // 429 / 5xx: pausa temporal
                }
                last = e
            } catch (e: IOException) { cooldown[m] = System.currentTimeMillis() + 60_000L; last = e }
            catch (e: JSONException) { cooldown[m] = System.currentTimeMillis() + 60_000L; last = e }
        }
        throw last ?: IllegalStateException("No hay modelos disponibles ahora. Toca «Restablecer modelos».")
    }

    /** Prueba los modelos en paralelo con una petición mínima, descarta los muertos y ordena por velocidad. */
    fun benchmark(c: Context, key: String, max: Int = 8): List<String> {
        val found = try { all(c, key) } catch (e: Gemini.HttpError) {
            return listOf(if (e.isKeyProblem) "🔑 API key inválida" else "❌ ${e.message}")
        }
        val cands = found.filter { it !in bad(c) }.sortedWith(heuristic).take(max)
        val pool = Executors.newFixedThreadPool(4)
        try {
            val futs = cands.map { m ->
                pool.submit(Callable {
                    try {
                        var best = Long.MAX_VALUE
                        repeat(2) { val t = SystemClock.elapsedRealtime(); Gemini.ping(key, m); best = minOf(best, SystemClock.elapsedRealtime() - t) }
                        setLatency(c, m, best); "✅ $m · $best ms"
                    } catch (e: Gemini.HttpError) {
                        when {
                            e.isKeyProblem -> "🔑 key inválida"
                            e.code in listOf(400, 403, 404) -> { markBad(c, m); "❌ $m · ${e.code} (descartado)" }
                            else -> { cooldown[m] = System.currentTimeMillis() + 5 * 60_000L; "⏳ $m · ${e.code} (reintento luego)" }
                        }
                    } catch (e: Exception) { "⏳ $m · ${e.javaClass.simpleName}" }
                })
            }
            Prefs.put(c, "bench_ts", System.currentTimeMillis().toString())
            return futs.map { it.get() }
        } finally { pool.shutdown() }
    }

    fun needsBenchmark(c: Context): Boolean {
        val ts = Prefs.get(c, "bench_ts").toLongOrNull() ?: 0L
        return System.currentTimeMillis() - ts > 12 * 3600_000L
    }
}
