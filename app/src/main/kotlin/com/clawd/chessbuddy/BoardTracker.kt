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
import kotlin.math.min
import kotlin.math.sqrt

/** Captura la pantalla con `screencap` (permisos de shell vía Shizuku, sin diálogos). */
object ScreenGrabber {
    class Frame(val w: Int, val h: Int, val fmt: Int, val data: ByteArray, val off: Int, val rows: Int)
    private var buf = ByteArray(0)
    private var headerSize = 0          // se aprende en la primera captura completa

    /** Captura un cuadro y ejecuta [block] con él mientras nadie más puede reutilizar el búfer. */
    @Synchronized
    fun <T> use(maxY: Int = Int.MAX_VALUE, block: (Frame) -> T): T = block(grab(maxY))

    /**
     * screencap crudo: cabecera (ancho, alto, formato, espacio de color) + píxeles RGBA por filas.
     * Con [maxY] se deja de leer en cuanto llegan las filas necesarias (el tablero suele estar en la mitad de arriba):
     * la captura es bastante más rápida.
     */
    @Synchronized
    fun grab(maxY: Int = Int.MAX_VALUE): Frame {
        val p = ShizukuHelper.newProcess("screencap")
        try {
            val ins = p.inputStream
            var n = 0
            var need = Int.MAX_VALUE
            while (n < need) {
                if (n == buf.size) buf = buf.copyOf(max(buf.size * 2, 16_000_000))
                val r = ins.read(buf, n, buf.size - n)
                if (r < 0) break
                n += r
                if (need == Int.MAX_VALUE && n >= 12 && headerSize > 0 && maxY != Int.MAX_VALUE) {
                    val b = ByteBuffer.wrap(buf, 0, 12).order(ByteOrder.LITTLE_ENDIAN)
                    need = headerSize + min(b.getInt(4), maxY + 1) * b.getInt(0) * 4
                }
            }
            if (n < 64) {
                val err = try { p.errorStream.bufferedReader().readText().take(120) } catch (_: Exception) { "" }
                throw IllegalStateException("screencap no devolvió datos $err")
            }
            val bb = ByteBuffer.wrap(buf, 0, 12).order(ByteOrder.LITTLE_ENDIAN)
            val w = bb.getInt(0); val h = bb.getInt(4); val f = bb.getInt(8)
            if (f == 22) throw IllegalStateException("formato de captura no soportado ($f)")
            val off: Int
            if (need == Int.MAX_VALUE) {                                   // captura completa: se mide la cabecera
                off = n - w * h * 4
                if (off < 12 || off > 64) throw IllegalStateException("cabecera de captura rara ($off)")
                headerSize = off
            } else off = headerSize
            val rows = min(h, (n - off) / (w * 4))
            return Frame(w, h, f, buf, off, rows)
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
 * Seguimiento automático de piezas. Cada casilla lleva 49 puntos de muestra invisibles; se compara la pantalla
 * con la última posición confirmada, se ve qué casillas cambiaron y se busca QUÉ jugada legal explica ese cambio.
 *
 * Los juegos con botones animados encima del tablero (monedas, coronas, destellos…) harían que "siempre haya
 * movimiento": por eso se aprende qué casillas cambian solas y se ignoran (se tratan como dudosas).
 * Mientras espera al rival, las flechas de Clawd en el tablero real se ocultan.
 *
 * Con el modo reflejo activo, TUS jugadas las lee el reflejo (toques); aquí solo se vigila al rival. En tu turno
 * solo hay un latido lento que comprueba que la pantalla y la partida coincidan; si no coinciden (se perdió alguna
 * jugada), se reconstruye qué pasó mirando qué casillas están ocupadas y buscando la secuencia de jugadas legales que lo explica.
 */
class BoardTracker(private val host: Host) {

    companion object {
        const val G = 7                       // rejilla de muestras por casilla (7x7)
        const val N = G * G
        fun pos(i: Int) = 0.15f + 0.7f * i / (G - 1)
    }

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
        fun detectedSequence(moves: List<String>)   // jugadas reconstruidas (se perdió alguna)
        fun fen(): String
        fun message(msg: String)
        fun status(text: String)               // estado del rastreo, para mostrarlo en pantalla
        fun pollChanged()                      // cambió «esperando al rival»: mostrar/ocultar flechas
    }

    private class Sig {
        val col = IntArray(64 * N); val ok = BooleanArray(64 * N)
        val std = FloatArray(64); val stdOk = BooleanArray(64)      // cuánta textura hay en la casilla (vacía = plana)
        val cnt = IntArray(64); val nd = IntArray(64); val feat = BooleanArray(64)   // ocupación absoluta y puntos oscuros (color de pieza)
    }

    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var enabled = false
    @Volatile private var waitingFlag = false
    @Volatile private var gen = 0
    @Volatile private var captures = 0
    @Volatile private var lastGrabMs = 0L
    private var startedAt = 0L
    private var lastStatusAt = 0L
    private var lastWaiting = false
    private var ref: Sig? = null
    private var prev: Sig? = null
    private val noise = FloatArray(64)            // 0 = casilla quieta, 1 = cambia en cada captura (animación del juego)
    private var pairs = 0
    private var tol: Set<Int> = emptySet()
    private val pending = ArrayList<String>()
    private var pendingSq: Set<Int> = emptySet()
    private var pendingSince = 0L
    private var cand: String? = null
    private var candN = 0
    private var unexplained = 0
    private var deepBusy = false
    private var idleSig = ""
    private var idleHits = 0
    private var idleBackoff = 0L
    private var certainPending = false
    private var ovl: Set<Int> = emptySet()                      // casillas con algo fijo encima (botones del juego)
    private val tmpl = Array(6) { FloatArray(2) { -1f } }       // puntos oscuros típicos de cada pieza [tipo][blanca/negra]

    fun start() {
        if (enabled) return
        enabled = true; ref = null; prev = null; pending.clear(); pendingSq = emptySet()
        noise.fill(0f); pairs = 0; unexplained = 0; deepBusy = false; idleSig = ""; idleHits = 0; certainPending = false
        captures = 0; startedAt = SystemClock.elapsedRealtime(); lastWaiting = false
        tol = squares(host.lastMove())
        updatePoll()
        val my = ++gen
        Thread { loop(my) }.also { it.isDaemon = true; it.name = "clawd-track" }.start()
    }

    fun stop() { enabled = false; gen++; if (lastWaiting) { lastWaiting = false; handler.post { host.pollChanged() } } }

    /** La posición cambió por otro camino (partida nueva, FF, perfil…): la próxima pantalla estable es la nueva referencia. */
    fun resync(lastUci: String?, certain: Boolean = true) {
        ref = null; prev = null; pending.clear(); pendingSq = emptySet(); tol = squares(lastUci)
        unexplained = 0; certainPending = certain; updatePoll()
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
        waitingFlag = w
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

    /** Casillas que se vacían al jugar [m]: origen, torre del enroque o peón capturado al paso. */
    private fun leaving(m: String, c: Array<CharArray>): List<Int> {
        val ff = m[0] - 'a'; val fr = m[1] - '1'; val tf = m[2] - 'a'; val tr = m[3] - '1'
        val out = arrayListOf(fr * 8 + ff)
        val p = c[fr][ff].uppercaseChar()
        if (p == 'K' && abs(tf - ff) == 2) out += if (tf > ff) fr * 8 + 7 else fr * 8
        if (p == 'P' && ff != tf && c[tr][tf] == '.') out += fr * 8 + tf
        return out
    }

    /** Distingue MOVER una pieza de solo SELECCIONARLA: al mover, la casilla de origen queda plana (vacía). */
    private fun vacated(m: String, c: Array<CharArray>, r: Sig, s: Sig, nz: Set<Int>): Boolean {
        for (q in leaving(m, c)) {
            if (q in nz || !r.stdOk[q] || !s.stdOk[q]) continue
            if (s.std[q] >= 0.45f * r.std[q] + 3f) return false
        }
        return true
    }

    // ------------------------------------------------------------------ hilo de captura
    private fun loop(my: Int) {
        var fails = 0
        while (enabled && my == gen) {
            val rect = host.boardRect()
            if (rect == null) { Thread.sleep(300); continue }
            val t0 = SystemClock.elapsedRealtime()
            try {
                val wb = host.whiteBottom(); val blocked = host.blockedRects(); val screen = host.screenSize()
                val arrows = host.arrowsPx()
                val maxY = min(screen.second - 1, rect.bottom.toInt() + 8)          // solo se leen las filas hasta el borde del tablero
                val sig = ScreenGrabber.use(maxY) { frame -> signature(frame, rect, wb, blocked, arrows, screen) }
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
            // esperando al rival: lo más rápido posible; en tu turno (con reflejo) solo un latido lento de comprobación
            val minGap = if (waitingFlag) 60L else if (host.mirrorOn()) 1500L else 350L
            val dt = SystemClock.elapsedRealtime() - t0
            if (dt < minGap) Thread.sleep(minGap - dt)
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
            var cnt = 0; var sum = 0.0; var sum2 = 0.0
            for (k in 0 until N) {
                val px = x0 + pos(k % G) * sq
                val py = y0 + pos(k / G) * sq
                var masked = blocked.any { px >= it.left - 6 && px <= it.right + 6 && py >= it.top - 6 && py <= it.bottom + 6 } ||
                    arrows.any { hitArrow(px, py, it) }
                val ix = (px * sx).toInt().coerceIn(0, fr.w - 1); val iy = (py * sy).toInt().coerceIn(0, fr.h - 1)
                if (iy >= fr.rows) masked = true                      // fila que no se llegó a leer
                val c = if (masked) 0 else ScreenGrabber.rgb(fr, ix, iy)
                sig.col[s * N + k] = c
                sig.ok[s * N + k] = !masked
                if (!masked) {
                    val l = ((c shr 16) and 255) * 0.30 + ((c shr 8) and 255) * 0.59 + (c and 255) * 0.11
                    cnt++; sum += l; sum2 += l * l
                }
            }
            if (cnt >= 12) {
                val m = sum / cnt
                sig.std[s] = sqrt(max(0.0, sum2 / cnt - m * m)).toFloat(); sig.stdOk[s] = true
            }
            features(sig, s)
        }
        return sig
    }

    /** Ocupación absoluta de la casilla: puntos que difieren del fondo (bordes) y puntos oscuros (color de la pieza). */
    private fun features(sig: Sig, s: Int) {
        val base = s * N
        fun at(i: Int, j: Int) = base + j * G + i
        val border = intArrayOf(at(0, 0), at(G - 1, 0), at(0, G - 1), at(G - 1, G - 1), at(3, 0), at(0, 3), at(G - 1, 3), at(3, G - 1))
        if (border.any { !sig.ok[it] }) return
        fun med(sh: Int): Int { val v = border.map { (sig.col[it] shr sh) and 255 }.sorted(); return (v[3] + v[4]) / 2 }
        val br = med(16); val bg = med(8); val bb = med(0)
        var okIn = 0; var diff = 0; var dark = 0
        for (j in 1..G - 2) for (i in 1..G - 2) {
            val k = at(i, j)
            if (!sig.ok[k]) continue
            okIn++
            val c = sig.col[k]; val r = (c shr 16) and 255; val g = (c shr 8) and 255; val b = c and 255
            if (max(abs(r - br), max(abs(g - bg), abs(b - bb))) > 28) diff++
            if (r * 0.30 + g * 0.59 + b * 0.11 < 100) dark++
        }
        if (okIn < 18) return
        sig.cnt[s] = diff * 25 / okIn; sig.nd[s] = dark * 25 / okIn; sig.feat[s] = true
    }

    private fun typeIdx(ch: Char) = "PNBRQK".indexOf(ch.uppercaseChar())

    /** Aprende cuántos puntos oscuros da cada pieza en este juego (peón, torre… blancas y negras) con la posición ya sabida. */
    private fun calibrate(sig: Sig, canon: Array<CharArray>) {
        val acc = Array(6) { Array(2) { ArrayList<Int>() } }
        for (r in 0..7) for (f in 0..7) {
            val ch = canon[r][f]; if (ch == '.') continue
            val q = r * 8 + f
            if (!sig.feat[q] || sig.cnt[q] < 5) continue
            acc[typeIdx(ch)][if (ch.isUpperCase()) 0 else 1] += sig.nd[q]
        }
        for (t in 0..5) for (c in 0..1) if (acc[t][c].isNotEmpty()) tmpl[t][c] = acc[t][c].average().toFloat()
    }

    private fun colorMis(sig: Sig, t: Array<FloatArray>, q: Int, ch: Char): Int {
        if (!sig.feat[q]) return 0
        val ti = typeIdx(ch); val c = if (ch.isUpperCase()) 0 else 1
        val mine = t[ti][c]; val other = t[ti][1 - c]; val v = sig.nd[q].toFloat()
        return if (mine >= 0f && other >= 0f) (if (abs(v - mine) <= abs(v - other)) 0 else 1)
        else if (c == 0) (if (v >= 12f) 1 else 0) else (if (v <= 9f) 1 else 0)     // sin plantillas: valores típicos
    }

    private fun occArray(sig: Sig, nz: Set<Int>) = IntArray(64) { q ->
        if (q in ovl || q in nz || !sig.feat[q]) -1 else if (sig.cnt[q] >= 5) 1 else 0
    }

    private fun mismatches(canon: Array<CharArray>, occ: IntArray): List<Int> =
        (0 until 64).filter { q -> occ[q] >= 0 && (occ[q] == 1) != (canon[q / 8][q % 8] != '.') }

    /** Tras fijar una referencia: se aprenden las plantillas y qué casillas tienen botones fijos encima. */
    private fun afterRef(s: Sig, nz: Set<Int>) {
        val canon = host.canon()
        if (certainPending) {
            calibrate(s, canon)
            val o = IntArray(64) { q -> if (!s.feat[q] || q in nz) -1 else if (s.cnt[q] >= 5) 1 else 0 }
            ovl = (0 until 64).filter { q -> o[q] >= 0 && (o[q] == 1) != (canon[q / 8][q % 8] != '.') }.toSet()
            certainPending = false
        } else if (mismatches(canon, occArray(s, nz)).isEmpty()) calibrate(s, canon)
    }

    /** Reconstruye qué jugadas pasaron (en otro hilo) y, si cuadra, las aplica. */
    private fun deep(s: Sig, nz: Set<Int>, quiet: Boolean) {
        if (deepBusy) return
        deepBusy = true
        val fen = host.fen()
        val occ = occArray(s, nz)
        val tm = Array(6) { tmpl[it].clone() }
        val my = gen
        Thread {
            val res = try { Recon.solve(fen, occ, { q, ch -> colorMis(s, tm, q, ch) }, 4) } catch (e: Exception) { null }
            handler.post {
                deepBusy = false
                if (!enabled || my != gen) return@post
                if (res != null && host.fen() == fen) {
                    ref = s; tol = squares(res.last()); pending.clear(); pendingSq = emptySet(); unexplained = 0; idleHits = 0
                    status("reconstruí ${res.size} jugada(s): ${res.joinToString(" ")} ✅", true)
                    host.detectedSequence(res)
                    updatePoll()
                } else if (!quiet) status("no logré explicar el cambio (¿animación o pieza tapada?)", true)
            }
        }.also { it.isDaemon = true; it.name = "clawd-recon" }.start()
    }

    private fun idleCheck(s: Sig, nz: Set<Int>, ign: String) {
        val canon = host.canon()
        val bad = mismatches(canon, occArray(s, nz))
        if (bad.size < 2) { idleHits = 0; idleSig = ""; status("tu turno · el reflejo sigue tus jugadas ✓$ign"); return }
        val key = bad.sorted().joinToString(",")
        if (key == idleSig) idleHits++ else { idleSig = key; idleHits = 1 }
        status("tu turno · la pantalla no coincide (${bad.size} casillas)…")
        if (idleHits >= 2 && SystemClock.elapsedRealtime() > idleBackoff) {
            idleBackoff = SystemClock.elapsedRealtime() + 8000
            deep(s, nz, true)
        }
    }

    /**
     * (casillas cambiadas, casillas dudosas). Las de [skip] (animadas por el juego) y las tapadas cuentan como dudosas.
     * Con píxeles crudos, una casilla quieta da exactamente los mismos colores, así que basta una diferencia pequeña.
     */
    private fun changed(a: Sig, b: Sig, skip: Set<Int>): Pair<Set<Int>, Set<Int>> {
        val ch = HashSet<Int>(); val unk = HashSet<Int>()
        for (s in 0 until 64) {
            if (s in skip) { unk += s; continue }
            var valid = 0; var diff = 0
            for (k in 0 until N) {
                val i = s * N + k
                if (!a.ok[i] || !b.ok[i]) continue
                valid++
                val x = a.col[i]; val y = b.col[i]
                val d = max(abs(((x shr 16) and 255) - ((y shr 16) and 255)), max(abs(((x shr 8) and 255) - ((y shr 8) and 255)), abs((x and 255) - (y and 255))))
                if (d > 12) diff++
            }
            if (valid < 12) unk += s else if (diff >= 2 && diff * 100 >= valid * 8) ch += s
        }
        return ch to unk
    }

    // ------------------------------------------------------------------ decidir qué pasó (hilo principal)
    private fun evaluate(s: Sig) {
        if (!enabled) return
        val p = prev; prev = s
        if (p == null) { status("preparando…"); return }

        val idle = ref != null && pending.isEmpty() && host.sideToMove() == host.mySide() && host.mirrorOn()
        // aprender qué casillas cambian solas (animaciones del juego) para ignorarlas
        val mv = changed(p, s, emptySet()).first
        if (!idle) { for (q in 0 until 64) noise[q] = noise[q] * 0.8f + (if (q in mv) 0.2f else 0f); pairs++ }
        val nz = (0 until 64).filter { noise[it] >= 0.3f }.toSet()
        if (pairs < 8) { status("aprendiendo qué casillas se mueven solas ($pairs/8)…"); return }
        val moving = mv - nz
        if (moving.isNotEmpty()) { status("hay movimiento en el tablero (${moving.size} casillas)…"); return }   // animación de una pieza
        val ign = if (nz.isEmpty()) "" else " · ${nz.size} casillas animadas ignoradas"

        val r = ref
        if (r == null) { ref = s; afterRef(s, nz); status("referencia tomada ✓$ign", true); updatePoll(); return }
        if (idle) { idleCheck(s, nz, ign); return }                       // tu turno: lo vigila el reflejo

        val (d, unk) = changed(r, s, nz)
        if (d.size > 14) {                                                // otra pantalla / el tablero cambió entero
            ref = s; pending.clear(); pendingSq = emptySet(); tol = emptySet(); unexplained = 0
            afterRef(s, nz)
            status("la pantalla cambió: referencia nueva", true); updatePoll(); return
        }
        val wild = d + unk
        if (pending.isNotEmpty() && !wild.containsAll(pendingSq)) {
            status("esperando ver tu jugada…$ign")
            if (SystemClock.elapsedRealtime() - pendingSince > 8000) {
                host.message("No vi tu jugada reflejada en el tablero 😿 Si el juego no la aceptó, corrígela con FF.")
                resync(host.lastMove())
            }
            return
        }
        val rem = d - pendingSq - tol
        if (rem.isEmpty()) {
            cand = null; candN = 0; unexplained = 0
            if (pending.isNotEmpty()) {
                ref = s; tol = squares(pending.last()); pending.clear(); pendingSq = emptySet()
                afterRef(s, nz)
                status("tu jugada confirmada ✓", true); updatePoll()
            } else status("vigilando · sin cambios$ign")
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
            if (!vacated(m, canon, r, s, nz)) continue
            val extra = (rem - af).size
            if (extra > 2) continue
            val score = real * 10 - extra * 4 + (if (m.length == 4 || m.endsWith("q")) 1 else 0)   // coronación: dama
            if (score > bestScore) { bestScore = score; best = m }
        }
        if (best != null) {
            if (best == cand) candN++ else { cand = best; candN = 1 }
            if (candN < 2) { status("posible jugada $best…"); return }          // se confirma en dos capturas seguidas
            cand = null; candN = 0; unexplained = 0
            ref = s; tol = affected(best, canon); pending.clear(); pendingSq = emptySet()
            afterRef(s, nz)
            status("detectada $best ✅", true)
            host.detected(best)
            updatePoll()
        } else {
            cand = null; candN = 0
            unexplained++
            status("cambio sin explicar: ${rem.sorted().joinToString(" ") { sqName(it) }}")
            if (unexplained >= 3) { unexplained = 0; deep(s, nz, false) }      // se perdió alguna jugada: reconstruirla
        }
    }
}
