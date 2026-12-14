package com.clawd.chessbuddy

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File

/** Ejecuta el binario de Stockfish (empaquetado como libstockfish.so) y habla UCI por stdin/stdout. */
class StockfishEngine(private val ctx: Context) {

    data class Analysis(val best: String, val cp: Int?, val mate: Int?, val pv: String)

    private var proc: Process? = null
    private var out: BufferedWriter? = null
    private var inp: BufferedReader? = null
    private val mutex = Mutex()

    private fun send(cmd: String) { out!!.write(cmd); out!!.write("\n"); out!!.flush() }

    private fun waitFor(token: String) {
        while (true) {
            val l = inp!!.readLine() ?: error("Stockfish se cerró inesperadamente")
            if (l.startsWith(token)) return
        }
    }

    private fun start() {
        val exe = File(ctx.applicationInfo.nativeLibraryDir, "libstockfish.so")
        check(exe.exists()) { "No encuentro libstockfish.so (¿está en jniLibs/arm64-v8a?)" }
        val p = ProcessBuilder(exe.absolutePath).redirectErrorStream(true).start()
        proc = p
        out = p.outputStream.bufferedWriter()
        inp = p.inputStream.bufferedReader()
        send("uci"); waitFor("uciok")
        val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
        send("setoption name Threads value $threads")
        send("setoption name Hash value 128")
        send("isready"); waitFor("readyok")
    }

    suspend fun analyze(fen: String, movetimeMs: Int = 1500): Analysis? = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (proc?.isAlive != true) start()
            send("ucinewgame")
            send("position fen $fen")
            send("go movetime $movetimeMs")
            var cp: Int? = null; var mate: Int? = null; var pv = ""
            val scoreRe = Regex("score (cp|mate) (-?\\d+)")
            while (true) {
                val l = inp!!.readLine() ?: return@withContext null
                if (l.startsWith("info") && " pv " in l && "bound" !in l) {
                    scoreRe.find(l)?.let {
                        val v = it.groupValues[2].toInt()
                        if (it.groupValues[1] == "cp") { cp = v; mate = null } else { mate = v; cp = null }
                    }
                    pv = l.substringAfter(" pv ")
                }
                if (l.startsWith("bestmove")) {
                    val m = l.split(" ").getOrNull(1) ?: return@withContext null
                    return@withContext if (m == "(none)" || m == "0000") null else Analysis(m, cp, mate, pv)
                }
            }
            @Suppress("UNREACHABLE_CODE") null
        }
    }

    fun close() {
        try { out?.let { send("quit") } } catch (_: Exception) {}
        proc?.destroy(); proc = null
    }
}
