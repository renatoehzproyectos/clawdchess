package com.clawd.chessbuddy

import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import kotlinx.coroutines.runBlocking
import rikka.shizuku.Shizuku
import java.io.File

class MainActivity : ComponentActivity() {

    private lateinit var status: TextView

    private val permListener = Shizuku.OnRequestPermissionResultListener { _, result ->
        if (result == PackageManager.PERMISSION_GRANTED) grantWithShizuku()
        else toast("Sin el permiso de Shizuku no puedo leer tus toques")
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; setTextColor(Color.WHITE)
        background = GradientDrawable().apply { setColor(Color.parseColor("#D97757")); cornerRadius = dp(14).toFloat() }
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(10) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try { Shizuku.addRequestPermissionResultListener(permListener) } catch (_: Throwable) {}

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(40), dp(20), dp(20)) }
        col.addView(TextView(this).apply { text = "🦀 Clawd Chess"; textSize = 26f; setTextColor(Color.parseColor("#2B1A14")) })
        status = TextView(this).apply { textSize = 13f; setPadding(0, dp(8), 0, dp(12)) }
        col.addView(status)

        col.addView(button("1. Dar permisos con Shizuku") { step1() })
        col.addView(button("2. Iniciar Clawd") { start() })
        col.addView(button("Mis calibraciones") { manageProfiles() })
        col.addView(button("Probar Stockfish") { testEngine() })
        col.addView(button("Detener Clawd") {
            startService(Intent(this, ClawdService::class.java).setAction(ClawdService.ACTION_STOP))
        })
        col.addView(TextView(this).apply {
            textSize = 12f; setPadding(0, dp(16), 0, 0)
            text = "Cómo se usa\n" +
                "• Con Shizuku en marcha, toca el paso 1: pide el permiso y concede solo la superposición y las notificaciones.\n" +
                "• Toca «Iniciar Clawd», abre tu partida y toca las 4 esquinas del tablero cuando te lo pida (una sola vez).\n" +
                "• Juega normal: Clawd lee tus toques del táctil y los copia en el tablero pequeño.\n" +
                "• El rival: Clawd lo ve solo en pantalla (Rastreo). Si falla, tócalo en el tablero pequeño.\n" +
                "• Para que el rastreo parta bien, toca «Nueva» al empezar la partida con las piezas en su sitio.\n" +
                "• Clawd comenta cada jugada: qué significó, si fue buena y por qué te recomienda la siguiente.\n" +
                "• Clawd te dice la mejor jugada para blancas y negras, con flechas. Toca a Clawd para ver su menú.\n" +
                "• FF (free fix): mueve cualquier pieza a cualquier casilla del tablero pequeño para corregir un error.\n" +
                "Todo funciona sin internet."
        })
        setContentView(ScrollView(this).apply { addView(col) })
    }

    override fun onDestroy() {
        try { Shizuku.removeRequestPermissionResultListener(permListener) } catch (_: Throwable) {}
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        val sf = File(applicationInfo.nativeLibraryDir, "libstockfish.so").exists()
        val shz = when {
            !ShizukuHelper.available() -> "❌ no está en marcha"
            !ShizukuHelper.granted() -> "⚠ falta permiso"
            else -> "✅"
        }
        status.text = "Stockfish: ${if (sf) "✅" else "❌ falta libstockfish.so"}\n" +
            "Shizuku: $shz\n" +
            "Superposición: ${if (Settings.canDrawOverlays(this)) "✅" else "❌ pendiente"}"
    }

    private fun step1() {
        if (!ShizukuHelper.available()) { toast("Abre Shizuku y arráncalo primero"); return }
        if (!ShizukuHelper.granted()) { Shizuku.requestPermission(100); return }
        grantWithShizuku()
    }

    private fun grantWithShizuku() {
        Thread {
            val out = try { ShizukuHelper.grantPermissions(packageName) } catch (e: Exception) { "Error: ${e.message}" }
            runOnUiThread {
                onResume()
                if (!Settings.canDrawOverlays(this)) {
                    toast("No pude conceder la superposición (${out.take(80)}). Actívala a mano.")
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                } else toast("Permisos listos ✅")
            }
        }.start()
    }

    private fun start() {
        if (!Settings.canDrawOverlays(this)) { toast("Primero el paso 1 (permisos)"); return }
        ContextCompat.startForegroundService(this, Intent(this, ClawdService::class.java).setAction(ClawdService.ACTION_START))
        Handler(Looper.getMainLooper()).postDelayed({ moveTaskToBack(true) }, 400)
    }

    private fun manageProfiles() {
        val list = Prefs.profiles(this)
        if (list.isEmpty()) { toast("Aún no tienes calibraciones. Se guardan solas al calibrar."); return }
        AlertDialog.Builder(this).setTitle("Mis calibraciones")
            .setItems(list.map { "${it.name} · ${if (it.whiteBottom) "blancas" else "negras"} abajo" }.toTypedArray()) { _, i -> editProfile(i) }
            .setNegativeButton("Cerrar", null).show()
    }

    private fun editProfile(i: Int) {
        val p = Prefs.profiles(this).getOrNull(i) ?: return
        val et = EditText(this).apply { setText(p.name); setSingleLine() }
        AlertDialog.Builder(this).setTitle("Calibración").setView(et)
            .setPositiveButton("Renombrar") { _, _ -> Prefs.renameProfile(this, i, et.text.toString()); toast("Guardado ✅") }
            .setNegativeButton("Eliminar") { _, _ -> Prefs.deleteProfile(this, i); toast("Eliminada") }
            .setNeutralButton("Cancelar", null).show()
    }

    private fun testEngine() {
        status.text = "Probando Stockfish…"
        Thread {
            val eng = StockfishEngine(this)
            val msg = try {
                val st = runBlocking { eng.state(Game.START_FEN, listOf("e2e4", "e7e5")) }
                val r = runBlocking { eng.analyze(st.first, 300) }
                "Stockfish OK ✅ ${eng.engineName} · ${st.second.size} jugadas legales tras 1.e4 e5 · mejor: ${r?.best} · prof. ${r?.depth} · ${r?.nodes} nodos"
            } catch (e: Exception) { "Stockfish ❌ ${e.message}" } finally { eng.close() }
            runOnUiThread { status.text = msg }
        }.start()
    }
}
