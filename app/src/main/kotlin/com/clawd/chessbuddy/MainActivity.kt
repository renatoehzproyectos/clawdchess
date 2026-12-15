package com.clawd.chessbuddy

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import java.io.File

class MainActivity : ComponentActivity() {

    private lateinit var keyField: EditText
    private lateinit var status: TextView

    private val captureLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val data = res.data
        if (res.resultCode == RESULT_OK && data != null) {
            ContextCompat.startForegroundService(
                this,
                Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_START)
                    .putExtra("code", res.resultCode).putExtra("data", data)
            )
            Toast.makeText(this, "¡Clawd está listo! Abre tu partida 🦀", Toast.LENGTH_LONG).show()
            Handler(Looper.getMainLooper()).postDelayed({ moveTaskToBack(true) }, 500)
        } else Toast.makeText(this, "Necesito el permiso de captura de pantalla", Toast.LENGTH_LONG).show()
    }

    private val notifLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { askCapture() }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; setTextColor(Color.WHITE)
        background = GradientDrawable().apply { setColor(Color.parseColor("#D97757")); cornerRadius = dp(14).toFloat() }
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(10) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(40), dp(20), dp(20)) }
        col.addView(TextView(this).apply { text = "🦀 Clawd Chess"; textSize = 26f; setTextColor(Color.parseColor("#2B1A14")) })
        status = TextView(this).apply { textSize = 13f; setPadding(0, dp(8), 0, dp(12)) }
        col.addView(status)

        col.addView(TextView(this).apply { text = "API key de Gemini (se guarda cifrada)" })
        keyField = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(Prefs.apiKey(this@MainActivity)); hint = "AQ.…"
        }
        col.addView(keyField)
        col.addView(button("Guardar ajustes") { save(); Toast.makeText(this, "Guardado ✅", Toast.LENGTH_SHORT).show() })
        col.addView(button("1. Permitir mostrar sobre otras apps") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        col.addView(button("2. Iniciar Clawd") { start() })
        col.addView(button("Probar Stockfish") { testEngine() })
        col.addView(button("Probar modelos de Gemini") { testModels() })
        col.addView(button("Restablecer modelos") { ModelManager.reset(this); onResume() })
        col.addView(button("Detener Clawd") {
            startService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_STOP))
        })
        col.addView(TextView(this).apply {
            textSize = 12f; setPadding(0, dp(16), 0, 0)
            text = "Al iniciar, Android te pregunta qué compartir: elige «Toda la pantalla». " +
                "Luego abre tu juego, toca «Analizar pantalla» y arrastra a Clawd donde quieras. " +
                "Un toque a Clawd oculta/muestra la burbuja y las flechas."
        })
        setContentView(ScrollView(this).apply { addView(col) })
    }

    override fun onResume() {
        super.onResume()
        val sf = File(applicationInfo.nativeLibraryDir, "libstockfish.so").exists()
        val ov = Settings.canDrawOverlays(this)
        status.text = "Stockfish: ${if (sf) "✅" else "❌ falta libstockfish.so"}   ·   Superposición: ${if (ov) "✅" else "❌ pendiente"}\n" + try { ModelManager.summary(this) } catch (e: Exception) { "" }
    }

    private fun testModels() {
        save()
        val key = Prefs.apiKey(this)
        if (key.isBlank()) { Toast.makeText(this, "Pega tu API key primero", Toast.LENGTH_LONG).show(); return }
        status.text = "Probando modelos de Gemini… (unos segundos)"
        Thread {
            val lines = try { ModelManager.benchmark(this, key, 10) } catch (e: Exception) { listOf("❌ ${e.message}") }
            runOnUiThread { status.text = lines.joinToString("\n") + "\n" + ModelManager.summary(this) }
        }.start()
    }

    private fun testEngine() {
        status.text = "Probando Stockfish…"
        Thread {
            val eng = StockfishEngine(this)
            val msg = try {
                val r = kotlinx.coroutines.runBlocking {
                    eng.analyze("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w - - 0 1", 300)
                }
                "Stockfish OK ✅ ${eng.engineName} · mejor jugada inicial: ${r?.best} · prof. ${r?.depth} · ${r?.nodes} nodos"
            } catch (e: Exception) { "Stockfish ❌ ${e.message}" } finally { eng.close() }
            runOnUiThread { status.text = msg }
        }.start()
    }

    private fun save() = Prefs.saveKey(this, keyField.text.toString())

    private fun start() {
        save()
        if (!Settings.canDrawOverlays(this)) { Toast.makeText(this, "Primero el paso 1 (superposición)", Toast.LENGTH_LONG).show(); return }
        if (Prefs.apiKey(this).isBlank()) { Toast.makeText(this, "Pega tu API key de Gemini", Toast.LENGTH_LONG).show(); return }
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        else askCapture()
    }

    private fun askCapture() {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        captureLauncher.launch(mpm.createScreenCaptureIntent())
    }
}
