package com.clawd.chessbuddy

import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/** Captura la pantalla con `screencap` (permisos de shell vía Shizuku, sin diálogos). */
object ScreenGrabber {
    class Frame(val w: Int, val h: Int, val fmt: Int, val data: ByteArray, val off: Int)
    private var buf = ByteArray(0)

    /** Captura un cuadro y ejecuta [block] con él mientras nadie más puede reutilizar el búfer. */
    @Synchronized
    fun <T> use(block: (Frame) -> T): T = block(grab())

    /** screencap crudo: cabecera de 4 enteros (ancho, alto, formato, espacio de color) + píxeles RGBA. */
    @Synchronized
    fun grab(): Frame {
        val p = ShizukuHelper.newProcess("screencap")
        try {
            val ins = p.inputStream
            var n = 0
            while (true) {
                if (n == buf.size) buf = buf.copyOf(max(buf.size * 2, 16_000_000))
                val r = ins.read(buf, n, buf.size - n)
                if (r < 0) break
                n += r
            }
            if (n < 64) {
                val err = try { p.errorStream.bufferedReader().readText().take(120) } catch (_: Exception) { "" }
                throw IllegalStateException("screencap no devolvió datos $err")
            }
            val bb = ByteBuffer.wrap(buf, 0, 12).order(ByteOrder.LITTLE_ENDIAN)
            val w = bb.getInt(0); val h = bb.getInt(4); val f = bb.getInt(8)
            val off = n - w * h * 4
            if (f == 22 || off < 12 || off > 64) throw IllegalStateException("formato de captura no soportado ($f, cabecera $off)")
            return Frame(w, h, f, buf, off)
        } finally { try { p.destroy() } catch (_: Exception) {} }
    }

    fun rgb(fr: Frame, x: Int, y: Int): Int {
        val i = fr.off + (y * fr.w + x) * 4
        val d = fr.data
        return if (fr.fmt == 43) {                                   // RGBA_1010102 (pantallas de 10 bits)
            val v = (d[i].toInt() and 255) or ((d[i + 1].toInt() and 255) shl 8) or ((d[i + 2].toInt() and 255) shl 16) or ((d[i + 3].toInt() and 255) shl 24)
            (((v and 0x3FF) shr 2) shl 16) or ((((v shr 10) and 0x3FF) shr 2) shl 8) or (((v shr 20) and 0x3FF) shr 2)
        } else ((d[i].toInt() and 255) shl 16) or ((d[i + 1].toInt() and 255) shl 8) or (d[i + 2].toInt() and 255)
    }
}

/**
 * Seguimiento automático de piezas. Cada casilla lleva 25 puntos de muestra invisibles; se compara la pantalla
 * con la última posición confirmada, se ve qué casillas cambiaron y se busca QUÉ jugada legal explica ese cambio.
 * Mientras espera al rival, las flechas de Clawd en el tablero real se ocultan (si no, taparían justo las casillas
 * que hay que vigilar).
 */
class BoardTracker(private val host: Host) {

    interface Host {
        fun boardRect(): RectF?
        fun whiteBottom(): Boolean
        fun screenSize(): Pair<Int, Int>
        fun blockedRects(): List<RectF>        // ventanas propias que tapan el tablero
        fun arrowsPx(): List<Arrow>            // flechas visibles encima del tablero (se ignoran)
        fun canon(): Array<CharArray>
        fun legalMoves(): Set<String>
        fun sideToMove(): Char
        fun mySide(): Char
        fun mirrorOn(): Boolean
        fun lastMove(): String?
        fun detected(uci: String)
        fun message(msg: String)
        fun status(text: String)               // estado del rastreo, para mostrarlo en pantalla
        fun pollChanged()                      // cambió «esperando al rival»: mostrar/ocultar flechas
    }

    private class Sig { val col = IntArray(64 * 25); val ok = BooleanArray(64 * 25) }

    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var enabled = false
    @Volatile private var poll = true
    @Volatile private var gen = 0
    @Volatile private var captures = 0
    @Volatile private var lastGrabMs = 0L
    private var startedAt = 0L
    private var lastStatusAt = 0L
    private var lastWaiting = false
    private var ref: Sig? = null
    private var prev: Sig? = null
    private var tol: Set<Int> = emptySet()
    private val pending = ArrayList<String>()
    private var pendingSq: Set<Int> = emptySet()
    private var pendingSince = 0L

    fun start() {
        if (enabled) return
        enabled = true; ref = null; prev = null; pending.clear(); pendingSq = emptySet()
        captures = 0; startedAt = SystemClock.elapsedRealtime(); lastWaiting = false
        tol = squares(host.lastMove())
        updatePoll()
        val my = ++gen
        Thread { loop(my) }.also { it.isDaemon = true; it.name = "clawd-track" }.start()
    }

    fun stop() { enabled = false; gen++; if (lastWaiting) { lastWaiting = false; handler.post { host.pollChanged() } } }

    /** La posición cambió por otro camino (partida nueva, FF, perfil…): la próxima pantalla estable es la nueva referencia. */
    fun resync(lastUci: String?) {
        ref = null; prev = null; pending.clear(); pendingSq = emptySet(); tol = squares(lastUci); updatePoll()
    }

    /** Jugada hecha por el usuario en el tablero real (leída del táctil): se espera verla reflejada en pantalla. */
    fun addPending(uci: String, canonBefore: Array<CharArray>) {
        pending += uci; pendingSq = pendingSq + affected(uci, canonBefore); pendingSince = SystemClock.elapsedRealtime()
        updatePoll()
    }

    /** ¿Estamos vigilando una jugada (del rival o la tuya pendiente de confirmar)? */
    fun waiting(): Boolean = enabled && (ref == null || pending.isNotEmpty() || host.sideToMove() != host.mySide())

    fun updatePoll() {
        val w = waiting()
        poll = enabled && (w || !host.mirrorOn())
        if (w != lastWaiting) { lastWaiting = w; handler.post { host.pollChanged() } }
    }

    private fun idx(s: String) = (s[0] - 'a') + 8 * (s[1] - '1')
    private fun sqName(i: Int) = "${'a' + i % 8}${'1' + i / 8}"
    private fun squares(uci: String?): Set<Int> = if (uci == null || uci.length < 4) emptySet() else setOf(idx(uci.substring(0, 2)), idx(uci.substring(2, 4)))

    private fun status(t: String, force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastStatusAt < 350) return
        lastStatusAt = now
        val secs = max(1L, now - startedAt) / 1000.0
        host.status("👁 $t · ${String.format(java.util.Locale.US, "%.1f", captures / secs)}/s · ${lastGrabMs} ms")
    }

    /** Casillas que cambian al jugar [uci]: origen, destino y, si aplica, torre del enroque o peón capturado al paso. */
    private fun affected(uci: String, c: Array<CharArray>): Set<Int> {
        val ff = uci[0] - 'a'; val fr = uci[1] - '1'; val tf = uci[2] - 'a'; val tr = uci[3] - '1'
        val s = mutableSetOf(fr * 8 + ff, tr * 8 + tf)
        val p = c[fr][ff].uppercaseChar()
        if (p == 'K' && abs(tf - ff) == 2) { if (tf > ff) { s += fr * 8 + 7; s += fr * 8 + 5 } else { s += fr * 8; s += fr * 8 + 3 } }
        if (p == 'P' && ff != tf && c[tr][tf] == '.') s += fr * 8 + tf
        return s
    }

    // ------------------------------------------------------------------ hilo de captura
    private fun loop(my: Int) {
        var fails = 0
        while (enabled && my == gen) {
            if (!poll) { try { Thread.sleep(150) } catch (_: InterruptedException) {}; continue }
            val rect = host.boardRect()
            if (rect == null) { Thread.sleep(300); continue }
            val t0 = SystemClock.elapsedRealtime()
            try {
                val wb = host.whiteBottom(); val blocked = host.blockedRects(); val screen = host.screenSize()
                val arrows = host.arrowsPx()
                val sig = ScreenGrabber.use { frame -> signature(frame, rect, wb, blocked, arrows, screen) }
                lastGrabMs = SystemClock.elapsedRealtime() - t0; captures++
                fails = 0
                if (my == gen) handler.post { evaluate(sig) }
            } catch (e: Exception) {
                if (++fails >= 3) {
                    enabled = false
                    handler.post { host.message("Rastreo ❌ no pude capturar la pantalla (${e.message?.take(110)}). Sigue con el tablero pequeño.") }
                    return
                }
            }
            val dt = SystemClock.elapsedRealtime() - t0
            if (dt < 100) Thread.sleep(100 - dt)
        }
    }

    private fun hitArrow(x: Float, y: Float, a: Arrow): Boolean {
        val dx = a.x2 - a.x1; val dy = a.y2 - a.y1; val len = hypot(dx, dy)
        if (len < 1f) return false
        val ux = dx / len; val uy = dy / len
        val m = a.sq * 0.08f; val headLen = a.sq * 0.5f; val w = a.sq * 0.1f + m
        val t = (x - a.x1) * ux + (y - a.y1) * uy
        val dist = abs(-(x - a.x1) * uy + (y - a.y1) * ux)
        if (t >= -w && t <= len - headLen + m && dist <= w) return true
        val th = t - (len - headLen)
        if (th >= -m && th <= headLen + m) {
            val hw = (a.sq * 0.3f) * (1f - th.coerceIn(0f, headLen) / headLen) + m
            if (dist <= hw) return true
        }
        return false
    }

    private fun signature(fr: ScreenGrabber.Frame, rect: RectF, wb: Boolean, blocked: List<RectF>, arrows: List<Arrow>, screen: Pair<Int, Int>): Sig {
        val sig = Sig()
        val sq = rect.width() / 8f
        val sx = fr.w.toFloat() / screen.first; val sy = fr.h.toFloat() / screen.second
        for (s in 0 until 64) {
            val file = s % 8; val rank = s / 8
            val col = if (wb) file else 7 - file; val row = if (wb) 7 - rank else rank
            val x0 = rect.left + col * sq; val y0 = rect.top + row * sq
            for (k in 0 until 25) {
                // puntos concentrados en el centro de la casilla, donde está la pieza
                val px = x0 + (0.25f + 0.125f * (k % 5)) * sq
                val py = y0 + (0.25f + 0.125f * (k / 5)) * sq
                val masked = blocked.any { px >= it.left - 6 && px <= it.right + 6 && py >= it.top - 6 && py <= it.bottom + 6 } ||
                    arrows.any { hitArrow(px, py, it) }
                val ix = (px * sx).toInt().coerceIn(0, fr.w - 1); val iy = (py * sy).toInt().coerceIn(0, fr.h - 1)
                sig.col[s * 25 + k] = ScreenGrabber.rgb(fr, ix, iy)
                sig.ok[s * 25 + k] = !masked
            }
        }
        return sig
    }

    /** (casillas cambiadas, casillas dudosas por estar tapadas). */
    private fun changed(a: Sig, b: Sig): Pair<Set<Int>, Set<Int>> {
        val ch = HashSet<Int>(); val unk = HashSet<Int>()
        for (s in 0 until 64) {
            var valid = 0; var diff = 0
            for (k in 0 until 25) {
                val i = s * 25 + k
                if (!a.ok[i] || !b.ok[i]) continue
                valid++
                val x = a.col[i]; val y = b.col[i]
                val d = max(abs(((x shr 16) and 255) - ((y shr 16) and 255)), max(abs(((x shr 8) and 255) - ((y shr 8) and 255)), abs((x and 255) - (y and 255))))
                if (d > 28) diff++
            }
            if (valid < 8) unk += s else if (diff * 100 >= valid * 16) ch += s
        }
        return ch to unk
    }

    // ------------------------------------------------------------------ decidir qué pasó (hilo principal)
    private fun evaluate(s: Sig) {
        if (!enabled) return
        val p = prev; prev = s
        if (p == null) { status("preparando…"); return }
        if (changed(p, s).first.isNotEmpty()) { status("hay movimiento en el tablero…"); return }   // animación en curso
        val r = ref
        if (r == null) { ref = s; status("referencia tomada ✓", true); updatePoll(); return }

        val (d, unk) = changed(r, s)
        if (d.size > 14) {                                                // otra pantalla / el tablero cambió entero
            ref = s; pending.clear(); pendingSq = emptySet(); tol = emptySet()
            status("la pantalla cambió: referencia nueva", true); updatePoll(); return
        }
        val wild = d + unk
        if (pending.isNotEmpty() && !wild.containsAll(pendingSq)) {
            status("esperando ver tu jugada…")
            if (SystemClock.elapsedRealtime() - pendingSince > 8000) {
                host.message("No vi tu jugada reflejada en el tablero 😿 Si el juego no la aceptó, corrígela con FF.")
                resync(host.lastMove())
            }
            return
        }
        val rem = d - pendingSq - tol
        if (rem.isEmpty()) {
            if (pending.isNotEmpty()) {
                ref = s; tol = squares(pending.last()); pending.clear(); pendingSq = emptySet()
                status("tu jugada confirmada ✓", true); updatePoll()
            } else status("vigilando · sin cambios")
            return
        }

        // ¿qué jugada legal explica lo que cambió? (se tolera algún cambio extra, p. ej. resaltados del juego)
        val canon = host.canon()
        var best: String? = null; var bestScore = Int.MIN_VALUE
        for (m in host.legalMoves()) {
            val af = affected(m, canon)
            if (!wild.containsAll(af)) continue
            val real = af.count { it in d }
            if (real == 0) continue
            val extra = (rem - af).size
            if (extra > 2) continue
            val score = real * 10 - extra * 4 + (if (m.length == 4 || m.endsWith("q")) 1 else 0)   // coronación: dama
            if (score > bestScore) { bestScore = score; best = m }
        }
        if (best != null) {
            ref = s; tol = affected(best, canon); pending.clear(); pendingSq = emptySet()
            status("detectada $best ✅", true)
            host.detected(best)
            updatePoll()
        } else {
            status("cambio sin explicar: ${rem.sorted().joinToString(" ") { sqName(it) }}")
        }
    }
}
