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
            if (n < 64) throw IllegalStateException("screencap no devolvió datos")
            val bb = ByteBuffer.wrap(buf, 0, 12).order(ByteOrder.LITTLE_ENDIAN)
            val w = bb.getInt(0); val h = bb.getInt(4); val f = bb.getInt(8)
            val off = n - w * h * 4
            if (f == 22 || off < 12 || off > 64) throw IllegalStateException("formato de captura no soportado ($f)")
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
 * con la última posición confirmada, se ve qué casillas cambiaron y se busca QUÉ jugada legal explica exactamente
 * ese cambio. Así se detectan las jugadas del rival (enroque, captura al paso y capturas incluidos) sin copiarlas a mano.
 */
class BoardTracker(private val host: Host) {

    interface Host {
        fun boardRect(): RectF?
        fun whiteBottom(): Boolean
        fun screenSize(): Pair<Int, Int>
        fun blockedRects(): List<RectF>        // ventanas propias que tapan el tablero
        fun arrowsPx(): List<Arrow>            // flechas que dibujamos encima (se ignoran)
        fun canon(): Array<CharArray>
        fun legalMoves(): Set<String>
        fun sideToMove(): Char
        fun mySide(): Char
        fun mirrorOn(): Boolean
        fun lastMove(): String?
        fun detected(uci: String)
        fun message(msg: String)
    }

    private class Sig { val col = IntArray(64 * 25); val ok = BooleanArray(64 * 25) }

    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var enabled = false
    @Volatile private var gen = 0
    @Volatile private var poll = true
    private var ref: Sig? = null
    private var prev: Sig? = null
    private var tol: Set<Int> = emptySet()
    private val pending = ArrayList<String>()
    private var pendingSq: Set<Int> = emptySet()
    private var pendingSince = 0L

    fun start() {
        if (enabled) return
        enabled = true; ref = null; prev = null; pending.clear(); pendingSq = emptySet()
        tol = squares(host.lastMove())
        updatePoll()
        val my = ++gen
        Thread { loop(my) }.also { it.isDaemon = true; it.name = "clawd-track" }.start()
    }

    fun stop() { enabled = false; gen++ }

    /** La posición cambió por otro camino (partida nueva, FF, perfil…): la próxima pantalla estable es la nueva referencia. */
    fun resync(lastUci: String?) {
        ref = null; prev = null; pending.clear(); pendingSq = emptySet(); tol = squares(lastUci); updatePoll()
    }

    /** Jugada hecha por el usuario en el tablero real (leída del táctil): se espera verla reflejada en pantalla. */
    fun addPending(uci: String, canonBefore: Array<CharArray>) {
        pending += uci; pendingSq = pendingSq + affected(uci, canonBefore); pendingSince = SystemClock.elapsedRealtime()
        updatePoll()
    }

    fun updatePoll() {
        poll = enabled && (ref == null || pending.isNotEmpty() || host.sideToMove() != host.mySide() || !host.mirrorOn())
    }

    private fun idx(s: String) = (s[0] - 'a') + 8 * (s[1] - '1')
    private fun squares(uci: String?): Set<Int> = if (uci == null || uci.length < 4) emptySet() else setOf(idx(uci.substring(0, 2)), idx(uci.substring(2, 4)))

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
                val frame = ScreenGrabber.grab()
                val sig = signature(frame, rect, host.whiteBottom(), host.blockedRects(), host.arrowsPx(), host.screenSize())
                fails = 0
                if (my == gen) handler.post { evaluate(sig) }
            } catch (e: Exception) {
                if (++fails >= 3) {
                    enabled = false
                    handler.post { host.message("Rastreo ❌ no pude capturar la pantalla (${e.message?.take(100)}). Sigue con el tablero pequeño.") }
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
                val px = x0 + (0.2f + 0.15f * (k % 5)) * sq
                val py = y0 + (0.2f + 0.15f * (k / 5)) * sq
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
        if (p == null || changed(p, s).first.isNotEmpty()) return         // aún hay movimiento (animación)
        val r = ref
        if (r == null) { ref = s; updatePoll(); return }
        val (d, unk) = changed(r, s)
        if (d.size > 14) return                                           // la pantalla cambió demasiado (otra pantalla, diálogo…)
        val wild = d + unk

        if (pending.isNotEmpty() && !wild.containsAll(pendingSq)) {
            if (SystemClock.elapsedRealtime() - pendingSince > 8000) {
                host.message("No vi tu jugada reflejada en el tablero 😿 Si el juego no la aceptó, corrígela con FF.")
                resync(host.lastMove())
            }
            return
        }
        val rem = d - pendingSq - tol
        if (rem.isEmpty()) {
            if (pending.isNotEmpty()) { ref = s; tol = squares(pending.last()); pending.clear(); pendingSq = emptySet(); updatePoll() }
            return
        }
        // ¿qué jugada legal explica exactamente lo que cambió?
        val canon = host.canon()
        var best: String? = null; var bestN = -1
        for (m in host.legalMoves()) {
            val af = affected(m, canon)
            if (!wild.containsAll(af)) continue
            if ((rem - af).isNotEmpty()) continue
            val n = af.size * 2 + (if (m.length == 4 || m.endsWith("q")) 1 else 0)   // coronación: dama por defecto
            if (n > bestN) { bestN = n; best = m }
        }
        if (best != null) {
            ref = s; tol = affected(best, canon); pending.clear(); pendingSq = emptySet()
            host.detected(best)
            updatePoll()
        }
    }
}
