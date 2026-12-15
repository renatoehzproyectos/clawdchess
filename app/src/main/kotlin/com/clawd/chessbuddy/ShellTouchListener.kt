package com.clawd.chessbuddy

import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Escucha los toques REALES de la pantalla táctil leyendo /dev/input/eventN con permisos de shell (Shizuku).
 * Es pasivo: el juego recibe los toques con normalidad. Entrega (x1,y1) = donde se puso el dedo y
 * (x2,y2) = donde se levantó, ya en píxeles de pantalla.
 */
class ShellTouchListener(
    private val screenW: Int,
    private val screenH: Int,
    private val onGesture: (Float, Float, Float, Float) -> Unit,
    private val onError: (String) -> Unit
) {
    @Volatile private var running = false
    private var proc: Process? = null

    private class Dev(val path: String, val minX: Int, val maxX: Int, val minY: Int, val maxY: Int)

    fun start() {
        if (running) return
        running = true
        Thread { try { loop() } catch (e: Exception) { if (running) onError(e.message ?: e.javaClass.simpleName) } }
            .also { it.isDaemon = true; it.name = "clawd-touch" }.start()
    }

    fun stop() {
        running = false
        try { proc?.destroy() } catch (_: Exception) {}
        proc = null
    }

    /** Busca la pantalla táctil con `getevent -lp` (el dispositivo con ABS_MT_POSITION_X/Y y BTN_TOUCH). */
    private fun findTouchscreen(): Dev? {
        val text = ShizukuHelper.exec("getevent -lp")
        val reX = Regex("ABS_MT_POSITION_X\\s*:.*min (-?\\d+), max (-?\\d+)")
        val reY = Regex("ABS_MT_POSITION_Y\\s*:.*min (-?\\d+), max (-?\\d+)")
        val blocks = text.split(Regex("(?m)^add device \\d+: "))
        var best: Dev? = null
        var bestScore = -1
        for (b in blocks) {
            val path = Regex("^(/dev/input/event\\d+)").find(b)?.groupValues?.get(1) ?: continue
            val x = reX.find(b) ?: continue
            val y = reY.find(b) ?: continue
            if ("BTN_TOUCH" !in b) continue
            val name = Regex("name:\\s*\"([^\"]*)\"").find(b)?.groupValues?.get(1)?.lowercase() ?: ""
            var score = 0
            if ("INPUT_PROP_DIRECT" in b) score += 2
            if ("touch" in name || "ts" in name || "fts" in name || "goodix" in name || "synaptics" in name) score += 1
            if (score > bestScore) {
                bestScore = score
                best = Dev(path, x.groupValues[1].toInt(), x.groupValues[2].toInt(), y.groupValues[1].toInt(), y.groupValues[2].toInt())
            }
        }
        return best
    }

    private fun loop() {
        val dev = findTouchscreen()
        if (dev == null) { onError("No encontré la pantalla táctil con getevent."); return }
        // `cat` copia los eventos en bruto sin buffer: struct input_event = 16 bytes de tiempo + tipo + código + valor
        val p = ShizukuHelper.newProcess("cat", dev.path)
        proc = p
        val inp = DataInputStream(p.inputStream.buffered())
        val buf = ByteArray(24)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)

        var slot = 0
        var x = -1; var y = -1
        var active = false; var started = false
        var dx = 0f; var dy = 0f
        fun px(raw: Int) = (raw - dev.minX).toFloat() * (screenW - 1) / (dev.maxX - dev.minX).coerceAtLeast(1)
        fun py(raw: Int) = (raw - dev.minY).toFloat() * (screenH - 1) / (dev.maxY - dev.minY).coerceAtLeast(1)
        fun finish() {
            if (active && started && x >= 0 && y >= 0) onGesture(dx, dy, px(x), py(y))
            active = false; started = false
        }

        while (running) {
            inp.readFully(buf)
            val type = bb.getShort(16).toInt() and 0xFFFF
            val code = bb.getShort(18).toInt() and 0xFFFF
            val value = bb.getInt(20)
            if (type == 3) {                                   // EV_ABS
                when (code) {
                    0x2f -> slot = value                       // ABS_MT_SLOT
                    0x39 -> if (slot == 0) {                   // ABS_MT_TRACKING_ID
                        if (value == -1) finish() else { active = true; started = false }
                    }
                    0x35 -> if (slot == 0) x = value           // ABS_MT_POSITION_X
                    0x36 -> if (slot == 0) y = value           // ABS_MT_POSITION_Y
                }
            } else if (type == 1 && code == 0x14a && value == 0) {   // BTN_TOUCH soltado
                finish()
            } else if (type == 0 && code == 0) {               // SYN_REPORT
                if (active && !started && x >= 0 && y >= 0) { dx = px(x); dy = py(y); started = true }
            }
        }
    }
}
