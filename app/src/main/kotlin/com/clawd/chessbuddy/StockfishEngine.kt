package com.clawd.chessbuddy

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Ejecuta el binario de Stockfish (empaquetado como libstockfish.so) y habla UCI por stdin/stdout. */
class StockfishEngine(private val ctx: Context) {

    data class Analysis(val best: String, val cp: Int?, val mate: Int?, val pv: String, val depth: Int, val nodes: Long)

    @Volatile var engineName: String = "Stockfish"

    private var proc: Process? = null
    private var out: BufferedWriter? = null
    private var inp: BufferedReader? = null
    private val mutex = Mutex()
    private val wlock = Any()
    @Volatile private var stopGen = 0

    /** Explica por qué murió el proceso: código de salida/señal, lo que alcanzó a imprimir, ABI y versión. */
    private fun diag(): String {
        val p = proc
        val exit = try {
            if (p == null) "sin proceso" else if (p.waitFor(1500, TimeUnit.MILLISECONDS)) {
                val v = p.exitValue()
                if (v > 128) "código $v (señal ${v - 128}: ${sigName(v - 128)})" else "código $v"
            } else "sigue vivo"
        } catch (e: Exception) { "?" }
        val lines = mutableListOf<String>()
        try { while (lines.size < 10 && inp?.ready() == true) inp!!.readLine()?.let { lines += it } } catch (_: Exception) {}
        return "Stockfish se cerró: $exit. Salida: ${lines.joinToString(" | ").ifEmpty { "(vacía)" }}. " +
            "ABI=${Build.SUPPORTED_ABIS.joinToString()}, Android ${Build.VERSION.RELEASE}, ${Build.MANUFACTURER} ${Build.MODEL}"
    }

    private fun sigName(s: Int) = when (s) {
        4 -> "SIGILL, instrucción no soportada"; 6 -> "SIGABRT"; 7 -> "SIGBUS"; 9 -> "SIGKILL"
        11 -> "SIGSEGV"; 31 -> "SIGSYS, bloqueado por seccomp"; else -> "?"
    }

    private fun send(cmd: String) {
        try { synchronized(wlock) { out!!.write(cmd); out!!.write("\n"); out!!.flush() } }
        catch (e: IOException) { throw IllegalStateException(diag()) }
    }

    private fun readLine(): String = try { inp!!.readLine() } catch (e: IOException) { null } ?: throw IllegalStateException(diag())

    private fun waitFor(token: String) { while (!readLine().startsWith(token)) { /* seguir leyendo */ } }

    private fun start() {
        val exe = File(ctx.applicationInfo.nativeLibraryDir, "libstockfish.so")
        check(exe.exists()) { "No encuentro libstockfish.so en ${exe.parent}" }
        val p = try { ProcessBuilder(exe.absolutePath).redirectErrorStream(true).start() }
        catch (e: IOException) { throw IllegalStateException("No pude ejecutar Stockfish: ${e.message} (ABI=${Build.SUPPORTED_ABIS.joinToString()})") }
        proc = p
        out = p.outputStream.bufferedWriter()
        inp = p.inputStream.bufferedReader()
        engineName = readLine().substringBefore(" by").ifBlank { "Stockfish" } // Stockfish imprime su banner al arrancar
        send("uci"); waitFor("uciok")
        val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
        send("setoption name Threads value $threads")
        send("setoption name Hash value 64")
        send("isready"); waitFor("readyok")
    }

    /** Corta cualquier búsqueda en curso (devuelve enseguida) y anula las que estén esperando turno. */
    fun interrupt() {
        stopGen++
        try { if (proc?.isAlive == true) synchronized(wlock) { out?.write("stop\n"); out?.flush() } } catch (_: Exception) {}
    }

    /**
     * Busca la mejor jugada con el mismo tiempo de siempre. Si se pasa [onInfo], avisa en cada profundidad
     * nueva (>= 8) con la mejor jugada provisional; el resultado final es el mismo que sin [onInfo].
     */
    suspend fun analyze(fen: String, movetimeMs: Int = 450, onInfo: ((Analysis) -> Unit)? = null): Analysis? {
        val g = stopGen
        return mutex.withLock {
            withContext(Dispatchers.IO) {
                if (stopGen != g) return@withContext null          // cancelada mientras esperaba
                if (proc?.isAlive != true) start()
                send("position fen $fen")                          // sin ucinewgame: se conserva la tabla hash
                send("go movetime $movetimeMs")
                if (stopGen != g) send("stop")
                var cp: Int? = null; var mate: Int? = null; var pv = ""; var depth = 0; var nodes = 0L
                var reported = 0
                val scoreRe = Regex("score (cp|mate) (-?\\d+)")
                val depthRe = Regex("depth (\\d+)")
                val nodesRe = Regex("nodes (\\d+)")
                var result: Analysis? = null
                while (true) {
                    val l = readLine()
                    if (l.startsWith("info") && " pv " in l && "bound" !in l) {
                        scoreRe.find(l)?.let {
                            val v = it.groupValues[2].toInt()
                            if (it.groupValues[1] == "cp") { cp = v; mate = null } else { mate = v; cp = null }
                        }
                        pv = l.substringAfter(" pv ")
                        depthRe.find(l)?.let { depth = it.groupValues[1].toInt() }
                        nodesRe.find(l)?.let { nodes = it.groupValues[1].toLong() }
                        if (onInfo != null && depth >= 8 && depth > reported) {
                            reported = depth
                            onInfo(Analysis(pv.substringBefore(" "), cp, mate, pv, depth, nodes))
                        }
                    }
                    if (l.startsWith("bestmove")) {
                        val m = l.split(" ").getOrNull(1)
                        if (m != null && m != "(none)" && m != "0000") result = Analysis(m, cp, mate, pv, depth, nodes)
                        break
                    }
                }
                result
            }
        }
    }

    /** Posición tras [moves] desde [baseFen]: (FEN, jugadas legales). Stockfish es quien aplica las reglas. */
    suspend fun state(baseFen: String, moves: List<String>): Pair<String, Set<String>> = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (proc?.isAlive != true) start()
            val pos = if (baseFen == Game.START_FEN) "position startpos" else "position fen $baseFen"
            send(pos + if (moves.isEmpty()) "" else " moves " + moves.joinToString(" "))
            send("go perft 1")
            send("d")                                              // los tres comandos de una vez: menos idas y vueltas
            val legal = HashSet<String>()
            val re = Regex("^([a-h][1-8][a-h][1-8][qrbn]?): \\d+")
            while (true) {
                val l = readLine()
                re.find(l)?.let { legal += it.groupValues[1] }
                if (l.startsWith("Nodes searched")) break
            }
            var fen = ""
            while (true) {
                val l = readLine()
                if (l.startsWith("Fen:")) fen = l.removePrefix("Fen:").trim()
                if (l.startsWith("Checkers:")) break
            }
            fen to legal
        }
    }

    /** Nueva partida: limpia la memoria del motor. */
    suspend fun newGame() = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (proc?.isAlive == true) { send("ucinewgame"); send("isready"); waitFor("readyok") }
        }
    }

    fun close() {
        try { out?.let { send("quit") } } catch (_: Exception) {}
        proc?.destroy(); proc = null
    }
}
