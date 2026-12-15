package com.clawd.chessbuddy

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

class OverlayService : Service() {

    companion object {
        const val ACTION_START = "clawd.start"
        const val ACTION_STOP = "clawd.stop"
        private const val CHANNEL = "clawd"
    }

    private lateinit var wm: WindowManager
    private var projection: MediaProjection? = null
    private var vd: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var latest: Image? = null
    private val lock = Any()
    private lateinit var capThread: HandlerThread
    private lateinit var capHandler: Handler
    private var capW = 0
    private var capH = 0

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var engine: StockfishEngine

    private var arrowsView: ArrowsView? = null
    private var panel: LinearLayout? = null
    private lateinit var bubbleScroll: ScrollView
    private lateinit var bubble: TextView
    private lateinit var footer: TextView
    private lateinit var btn: Button
    private var hasResult = false
    private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        if (running) return START_NOT_STICKY
        val code = intent?.getIntExtra("code", 0) ?: 0
        val data = intent?.let { IntentCompat.getParcelableExtra(it, "data", Intent::class.java) }
        if (data == null) { stopSelf(); return START_NOT_STICKY }

        startAsForeground()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        engine = StockfishEngine(this)
        capThread = HandlerThread("clawd-capture").also { it.start() }
        capHandler = Handler(capThread.looper)

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = mpm.getMediaProjection(code, data)
        projection!!.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, capHandler)

        val b = wm.maximumWindowMetrics.bounds
        setupCapture(b.width(), b.height())
        buildOverlay(b.width(), b.height())
        running = true
        // Calienta el motor en segundo plano para que el primer análisis sea rápido
        scope.launch(Dispatchers.IO) {
            try { engine.analyze("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w - - 0 1", 50) } catch (_: Exception) {}
            try {
                val k = Prefs.apiKey(this@OverlayService)
                if (k.isNotBlank() && ModelManager.needsBenchmark(this@OverlayService)) ModelManager.benchmark(this@OverlayService, k, 8)
            } catch (_: Exception) {}
        }
        return START_NOT_STICKY
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Clawd", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(
            this, 0, Intent(this, OverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = Notification.Builder(this, CHANNEL)
            .setContentTitle("Clawd está contigo 🦀")
            .setContentText("Toca «Detener» para cerrarlo")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .addAction(Notification.Action.Builder(null, "Detener", stop).build())
            .setOngoing(true).build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
    }

    // ---------- Captura de pantalla ----------
    private fun setupCapture(w: Int, h: Int) {
        synchronized(lock) { latest?.close(); latest = null }
        val old = reader
        val dpi = resources.configuration.densityDpi
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        r.setOnImageAvailableListener({ rd ->
            try {
                val img = rd.acquireLatestImage() ?: return@setOnImageAvailableListener
                synchronized(lock) { latest?.close(); latest = img }
            } catch (_: Exception) {}
        }, capHandler)
        reader = r
        if (vd == null) {
            vd = projection!!.createVirtualDisplay(
                "clawd", w, h, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, capHandler
            )
        } else {
            vd!!.resize(w, h, dpi)
            vd!!.surface = r.surface
        }
        old?.close()
        capW = w; capH = h
    }

    private fun toBitmap(img: Image): Bitmap {
        val plane = img.planes[0]
        val pad = plane.rowStride - plane.pixelStride * img.width
        val full = Bitmap.createBitmap(img.width + pad / plane.pixelStride, img.height, Bitmap.Config.ARGB_8888)
        plane.buffer.rewind()
        full.copyPixelsFromBuffer(plane.buffer)
        return if (pad == 0) full else Bitmap.createBitmap(full, 0, 0, img.width, img.height)
    }

    private suspend fun capture(): Bitmap? {
        val b = wm.maximumWindowMetrics.bounds
        if (b.width() != capW || b.height() != capH) setupCapture(b.width(), b.height())
        repeat(30) {
            val bmp = synchronized(lock) { latest?.let { toBitmap(it) } }
            if (bmp != null) return bmp
            delay(100)
        }
        return null
    }

    // ---------- Interfaz flotante ----------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private class MaxHeightScroll(c: Context, private val maxH: Int) : ScrollView(c) {
        override fun onMeasure(w: Int, h: Int) =
            super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST))
    }

    private fun buildOverlay(screenW: Int, screenH: Int) {
        // Capa de flechas: pantalla completa, sin tocar nada
        val av = ArrowsView(this)
        val alp = WindowManager.LayoutParams(
            screenW, screenH, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START; x = 0; y = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        wm.addView(av, alp); arrowsView = av

        // Panel compacto: burbuja pequeña + mascota + botones
        bubble = TextView(this).apply { setTextColor(Color.parseColor("#2B1A14")); textSize = 14f }
        footer = TextView(this).apply { setTextColor(Color.parseColor("#7A6A63")); textSize = 10f; visibility = View.GONE }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            addView(bubble); addView(footer)
        }
        bubbleScroll = MaxHeightScroll(this, dp(170)).apply {
            background = GradientDrawable().apply {
                setColor(Color.WHITE); cornerRadius = dp(16).toFloat(); setStroke(dp(2), Color.parseColor("#D97757"))
            }
            addView(inner); visibility = View.GONE
        }

        val mascot = ClawdView(this)
        ObjectAnimator.ofFloat(mascot, "translationY", 0f, -dp(3).toFloat()).apply {
            duration = 700; repeatCount = ValueAnimator.INFINITE; repeatMode = ValueAnimator.REVERSE; start()
        }

        btn = Button(this).apply {
            text = "Analizar pantalla"; isAllCaps = false; setTextColor(Color.WHITE)
            background = GradientDrawable().apply { setColor(Color.parseColor("#D97757")); cornerRadius = dp(24).toFloat() }
            setPadding(dp(16), 0, dp(16), 0)
            setOnClickListener { onAnalyze() }
        }
        val close = Button(this).apply {
            text = "✕"; setTextColor(Color.WHITE)
            background = GradientDrawable().apply { setColor(Color.parseColor("#99000000")); shape = GradientDrawable.OVAL }
            setOnClickListener { stopSelf() }
        }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(mascot, LinearLayout.LayoutParams(dp(60), dp(60)))
            addView(btn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40)).apply { leftMargin = dp(6) })
            addView(close, LinearLayout.LayoutParams(dp(36), dp(36)).apply { leftMargin = dp(6) })
        }
        val p = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(bubbleScroll, LinearLayout.LayoutParams(dp(290), LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(row)
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.BOTTOM or Gravity.START; x = dp(8); y = dp(36) }
        wm.addView(p, lp); panel = p

        // Arrastrar con la mascota; un toque corto oculta/muestra burbuja y flechas
        mascot.setOnTouchListener(object : View.OnTouchListener {
            var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var moved = false
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y; moved = false }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (e.rawX - sx).toInt(); val dy = (e.rawY - sy).toInt()
                        if (abs(dx) > 12 || abs(dy) > 12) moved = true
                        if (moved) {
                            lp.x = (ox + dx).coerceAtLeast(0); lp.y = (oy - dy).coerceAtLeast(0)
                            wm.updateViewLayout(p, lp)
                        }
                    }
                    MotionEvent.ACTION_UP -> if (!moved && hasResult) {
                        val show = bubbleScroll.visibility != View.VISIBLE
                        bubbleScroll.visibility = if (show) View.VISIBLE else View.GONE
                        arrowsView?.visibility = if (show) View.VISIBLE else View.INVISIBLE
                    }
                }
                return true
            }
        })
        say("¡Hola! Soy Clawd 🦀 Toca «Analizar pantalla».")
    }

    private fun say(text: String, foot: String = "") {
        bubble.text = text
        footer.text = foot
        footer.visibility = if (foot.isEmpty()) View.GONE else View.VISIBLE
        bubbleScroll.visibility = View.VISIBLE
    }

    private fun onAnalyze() {
        val key = Prefs.apiKey(this)
        if (key.isBlank()) { say("Falta la API key de Gemini. Pégala en la app Clawd Chess."); return }
        btn.isEnabled = false; btn.text = "Pensando…"
        scope.launch {
            try {
                panel?.visibility = View.INVISIBLE      // para que mascota y flechas no salgan en la captura
                arrowsView?.visibility = View.INVISIBLE
                delay(350)
                val bmp = capture()
                panel?.visibility = View.VISIBLE
                if (bmp == null) { say("No pude capturar la pantalla 😿"); return@launch }
                say("Mirando… 👀")
                val res = Analyzer.run(this@OverlayService, bmp, key, engine)
                arrowsView?.set(res.arrows)
                hasResult = true
                say(res.text, res.footer)
            } catch (e: Exception) {
                say("Ups 😿 ${e.message?.take(200)}")
            } finally {
                panel?.visibility = View.VISIBLE
                arrowsView?.visibility = View.VISIBLE
                btn.isEnabled = true; btn.text = "Analizar pantalla"
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        try { panel?.let { wm.removeView(it) } } catch (_: Exception) {}
        try { arrowsView?.let { wm.removeView(it) } } catch (_: Exception) {}
        synchronized(lock) { latest?.close(); latest = null }
        vd?.release(); reader?.close()
        projection?.stop()
        if (::capThread.isInitialized) capThread.quitSafely()
        if (::engine.isInitialized) engine.close()
        running = false
        super.onDestroy()
    }
}
