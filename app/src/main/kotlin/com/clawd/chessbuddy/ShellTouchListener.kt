package com.clawd.chessbuddy

import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Escucha los toques de TODOS los dispositivos táctiles de entrada (/dev/input/eventN) con permisos de shell (Shizuku):
 * la pantalla física y también los dispositivos virtuales que cree otra app (cursores, mousepads por uinput…).
 * Cada pocos segundos busca dispositivos nuevos. Es pasivo: el juego recibe los toques con normalidad.
 * Entrega (x1,y1) = donde se puso el dedo y (x2,y2) = donde se levantó, en píxeles de pantalla.
 *
 * Los toques inyectados por software (accesibilidad, `input tap`) no pasan por /dev/input: esos los cubre
 * el rastreo de pantalla de [BoardTracker].
 */
class ShellTouchListener(
    private val screenW: Int,
    private val screenH: Int,
    private val onGesture: (Float, Float, Float, Float) -> Unit,
    private val onError: (String) -> Unit
) {
    @Volatile private var running = false
    private val active = HashSet<String>()
    private val procs = ArrayList<Process>()

    private class Dev(val path: String, val mt: Boolean, val minX: Int, val maxX: Int, val minY: Int, val maxY: Int)

    fun start() {
        if (running) return
        running = true
        Thread { scanLoop() }.also { it.isDaemon = true; it.name = "clawd-touch-scan" }.start()
    }

    fun stop() {
        running = false
        synchronized(procs) { procs.forEach { try { it.destroy() } catch (_: Exception) {} }; procs.clear() }
        synchronized(active) { active.clear() }
    }

    /** Dispositivos con coordenadas absolutas: multitáctil (ABS_MT_POSITION_X/Y) o de un solo toque (ABS_X/Y + BTN_TOUCH/BTN_LEFT). */
    private fun findDevices(): List<Dev> {
        val text = ShizukuHelper.exec("getevent -lp")
        val mtX = Regex("ABS_MT_POSITION_X\\s*:.*min (-?\\d+), max (-?\\d+)")
        val mtY = Regex("ABS_MT_POSITION_Y\\s*:.*min (-?\\d+), max (-?\\d+)")
        val stX = Regex("\\bABS_X\\s*:.*min (-?\\d+), max (-?\\d+)")
        val stY = Regex("\\bABS_Y\\s*:.*min (-?\\d+), max (-?\\d+)")
        val out = ArrayList<Dev>()
        for (b in text.split(Regex("(?m)^add device \\d+: "))) {
            val path = Regex("^(/dev/input/event\\d+)").find(b)?.groupValues?.get(1) ?: continue
            val mx = mtX.find(b); val my = mtY.find(b)
            if (mx != null && my != null) {
                out += Dev(path, true, mx.groupValues[1].toInt(), mx.groupValues[2].toInt(), my.groupValues[1].toInt(), my.groupValues[2].toInt())
                continue
            }
            val sx = stX.find(b); val sy = stY.find(b)
            if (sx != null && sy != null && ("BTN_TOUCH" in b || "BTN_LEFT" in b))
                out += Dev(path, false, sx.groupValues[1].toInt(), sx.groupValues[2].toInt(), sy.groupValues[1].toInt(), sy.groupValues[2].toInt())
        }
        return out
    }

    private fun scanLoop() {
        var first = true
        while (running) {
            try {
                val found = findDevices()
                if (first && found.isEmpty()) onError("No encontré ninguna pantalla táctil con getevent.")
                first = false
                for (d in found) {
                    val isNew = synchronized(active) { active.add(d.path) }
                    if (isNew) Thread { readDevice(d) }.also { it.isDaemon = true; it.name = "clawd-touch-${d.path.takeLast(6)}" }.start()
                }
            } catch (e: Exception) { if (running && first) { first = false; onError(e.message ?: e.javaClass.simpleName) } }
            var waited = 0
            while (running && waited < 3000) { Thread.sleep(250); waited += 250 }   // y vuelve a buscar dispositivos nuevos
        }
    }

    private fun readDevice(dev: Dev) {
        var proc: Process? = null
        try {
            // `cat` copia los eventos en bruto sin buffer: struct input_event = 16 bytes de tiempo + tipo + código + valor
            val p = ShizukuHelper.newProcess("cat", dev.path)
            proc = p
            synchronized(procs) { procs += p }
            val inp = DataInputStream(p.inputStream.buffered())
            val buf = ByteArray(24)
            val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)

            var slot = 0
            var x = -1; var y = -1
            var down = false; var started = false
            var dx = 0f; var dy = 0f
            fun px(raw: Int) = (raw - dev.minX).toFloat() * (screenW - 1) / (dev.maxX - dev.minX).coerceAtLeast(1)
            fun py(raw: Int) = (raw - dev.minY).toFloat() * (screenH - 1) / (dev.maxY - dev.minY).coerceAtLeast(1)
            fun finish() {
                if (down && started && x >= 0 && y >= 0) onGesture(dx, dy, px(x), py(y))
                down = false; started = false
            }

            while (running) {
                inp.readFully(buf)
                val type = bb.getShort(16).toInt() and 0xFFFF
                val code = bb.getShort(18).toInt() and 0xFFFF
                val value = bb.getInt(20)
                when (type) {
                    3 -> if (dev.mt) {                                   // EV_ABS multitáctil
                        when (code) {
                            0x2f -> slot = value                         // ABS_MT_SLOT
                            0x39 -> if (slot == 0) { if (value == -1) finish() else { down = true; started = false } }   // ABS_MT_TRACKING_ID
                            0x35 -> if (slot == 0) x = value             // ABS_MT_POSITION_X
                            0x36 -> if (slot == 0) y = value             // ABS_MT_POSITION_Y
                        }
                    } else when (code) {                                 // EV_ABS de un solo toque
                        0x00 -> x = value                                // ABS_X
                        0x01 -> y = value                                // ABS_Y
                    }
                    1 -> if (code == 0x14a || code == 0x110) {           // BTN_TOUCH / BTN_LEFT
                        if (value == 1) { if (!dev.mt) { down = true; started = false } }
                        else if (value == 0) finish()
                    }
                    0 -> if (code == 0 && down && !started && x >= 0 && y >= 0) { dx = px(x); dy = py(y); started = true }   // SYN_REPORT
                }
            }
        } catch (e: Exception) {
            // el dispositivo desapareció o se cerró: se vuelve a intentar en el siguiente escaneo
        } finally {
            try { proc?.destroy() } catch (_: Exception) {}
            synchronized(active) { active.remove(dev.path) }
        }
    }
}
