package com.clawd.chessbuddy

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot

private class MaxHeightScroll(c: Context, private val maxH: Int) : ScrollView(c) {
    override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST))
}

class ClawdUi(private val svc: Context) {

    private class Spec(val from: String, val to: String, val color: Int)
    private class Pick(val side: Char, val an: StockfishEngine.Analysis, val piece: Char)

    private val wm = svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())
    private val engine = StockfishEngine(svc)
    private val game = Game(engine)

    private var shown = false
    private var board: RectF? = Prefs.board(svc)
    private var whiteBottom = Prefs.whiteBottom(svc)
    private var mirror = true
    private var screenW = 0
    private var screenH = 0
    private var arrows: List<Spec> = emptyList()
    private var job: Job? = null
    private var listener: ShellTouchListener? = null

    private var arrowsView: ArrowsView? = null
    private var mini: LinearLayout? = null
    private var miniLp: WindowManager.LayoutParams? = null
    private var miniBoard: MiniBoardView? = null
    private var panel: LinearLayout? = null
    private var panelLp: WindowManager.LayoutParams? = null
    private var calib: FrameLayout? = null
    private lateinit var bubbleScroll: ScrollView
    private lateinit var bubble: TextView
    private lateinit var footer: TextView
    private lateinit var menuRow: LinearLayout
    private lateinit var chipSide: Button
    private lateinit var chipMirror: Button

    private fun dp(v: Int) = (v * svc.resources.displayMetrics.density).toInt()

    private val FULL = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

    private fun params(w: Int, h: Int, flags: Int) = WindowManager.LayoutParams(
        w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, flags, PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }

    // ------------------------------------------------------------------ ciclo de vida
    fun show() {
        if (shown) return
        shown = true
        val b = wm.maximumWindowMetrics.bounds
        screenW = b.width(); screenH = b.height()

        val av = ArrowsView(svc)
        wm.addView(av, params(screenW, screenH, FULL or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE).apply { x = 0; y = 0; alpha = 0.8f })
        arrowsView = av
        buildMini()
        buildPanel()
        if (board == null) startCalibration() else startListening()

        scope.launch {
            try { game.refresh() } catch (e: Exception) { say("Stockfish ❌ ${e.message?.take(200)}") }
            render()
            if (board != null) say("¡Hola! Soy Clawd 🦀 Juega normal: leo tus toques con Shizuku. Los movimientos del rival tócalos en el tablero pequeño.")
        }
    }

    fun hide() {
        if (!shown) return
        job?.cancel()
        stopListening()
        listOf(calib, panel, mini, arrowsView).forEach { v -> v?.let { try { wm.removeView(it) } catch (_: Exception) {} } }
        calib = null; panel = null; mini = null; arrowsView = null
        shown = false
    }

    fun destroy() { hide(); scope.cancel(); engine.close() }

    // ------------------------------------------------------------------ tablero flotante
    private fun buildMini() {
        val mb = MiniBoardView(svc).apply { onSquare = { f, r -> onTapSquare(f, r) } }
        miniBoard = mb
        val handle = TextView(svc).apply {
            text = "✥ mover"; textSize = 11f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setBackgroundColor(0xCC2B1A14.toInt()); setPadding(0, dp(3), 0, dp(3))
        }
        val box = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            addView(handle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(mb, LinearLayout.LayoutParams(dp(148), dp(148)))
        }
        val lp = params(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, FULL)
        lp.x = screenW - dp(148) - dp(8); lp.y = dp(120)
        makeDraggable(handle, box, lp, bottomAnchored = false, onTap = null)
        wm.addView(box, lp)
        mini = box; miniLp = lp
    }

    private fun buildPanel() {
        bubble = TextView(svc).apply { setTextColor(Color.parseColor("#2B1A14")); textSize = 14f }
        footer = TextView(svc).apply { setTextColor(Color.parseColor("#7A6A63")); textSize = 10f; visibility = View.GONE }
        val inner = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(8)); addView(bubble); addView(footer)
        }
        bubbleScroll = MaxHeightScroll(svc, dp(170)).apply {
            background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(16).toFloat(); setStroke(dp(2), Color.parseColor("#D97757")) }
            addView(inner); visibility = View.GONE
        }

        val mascot = ClawdView(svc)
        ObjectAnimator.ofFloat(mascot, "translationY", 0f, -dp(3).toFloat()).apply {
            duration = 700; repeatCount = ValueAnimator.INFINITE; repeatMode = ValueAnimator.REVERSE; start()
        }

        val btnAnalyze = pill("Analizar", "#D97757") { analyze() }
        val btnUndo = pill("↶", "#8D6E63") { scope.launch { try { game.undo(); arrows = emptyList(); render(); analyze() } catch (e: Exception) { say("Ups 😿 ${e.message?.take(120)}") } } }
        val btnClose = pill("✕", "#99000000") { hide(); (svc as? android.app.Service)?.stopSelf() }

        val row = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(mascot, LinearLayout.LayoutParams(dp(56), dp(56)))
            addView(btnAnalyze, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply { leftMargin = dp(6) })
            addView(btnUndo, LinearLayout.LayoutParams(dp(44), dp(38)).apply { leftMargin = dp(6) })
            addView(btnClose, LinearLayout.LayoutParams(dp(44), dp(38)).apply { leftMargin = dp(6) })
        }

        chipSide = chip("") { whiteBottom = !whiteBottom; Prefs.setWhiteBottom(svc, whiteBottom); refreshChips(); render() }
        chipMirror = chip("") { mirror = !mirror; if (mirror) startListening() else stopListening(); refreshChips() }
        menuRow = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL; visibility = View.GONE
            addView(chip("Nueva") { scope.launch { try { game.reset(); arrows = emptyList(); render(); say("Partida nueva ♟️") } catch (e: Exception) { say("Ups 😿 ${e.message?.take(120)}") } } })
            addView(chip("Calibrar") { startCalibration() })
            addView(chipSide)
            addView(chipMirror)
            addView(chip("Tablero") { miniBoard?.let { _ -> mini?.visibility = if (mini?.visibility == View.VISIBLE) View.GONE else View.VISIBLE } })
        }
        refreshChips()

        val p = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            addView(bubbleScroll, LinearLayout.LayoutParams(dp(300), ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(menuRow)
            addView(row)
        }
        val lp = params(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            .apply { gravity = Gravity.BOTTOM or Gravity.START; x = dp(8); y = dp(36) }
        makeDraggable(mascot, p, lp, bottomAnchored = true) {
            menuRow.visibility = if (menuRow.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        wm.addView(p, lp)
        panel = p; panelLp = lp
    }

    private fun refreshChips() {
        chipSide.text = if (whiteBottom) "Abajo: blancas" else "Abajo: negras"
        chipMirror.text = if (mirror) "Espejo: sí" else "Espejo: no"
    }

    private fun pill(label: String, color: String, onClick: () -> Unit) = Button(svc).apply {
        text = label; isAllCaps = false; setTextColor(Color.WHITE); textSize = 13f
        background = GradientDrawable().apply { setColor(Color.parseColor(color)); cornerRadius = dp(20).toFloat() }
        setPadding(dp(12), 0, dp(12), 0)
        setOnClickListener { onClick() }
    }

    private fun chip(label: String, onClick: () -> Unit) = Button(svc).apply {
        text = label; isAllCaps = false; setTextColor(Color.WHITE); textSize = 11f
        background = GradientDrawable().apply { setColor(0xCC2B1A14.toInt()); cornerRadius = dp(14).toFloat() }
        setPadding(dp(8), 0, dp(8), 0); minHeight = 0; minimumHeight = 0
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(30)).apply { rightMargin = dp(4); bottomMargin = dp(4) }
        setOnClickListener { onClick() }
    }

    private fun makeDraggable(handle: View, target: View, lp: WindowManager.LayoutParams, bottomAnchored: Boolean, onTap: (() -> Unit)?) {
        handle.setOnTouchListener(object : View.OnTouchListener {
            var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var moved = false
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y; moved = false }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (e.rawX - sx).toInt(); val dy = (e.rawY - sy).toInt()
                        if (abs(dx) > 12 || abs(dy) > 12) moved = true
                        if (moved) {
                            lp.x = (ox + dx).coerceAtLeast(0)
                            lp.y = (if (bottomAnchored) oy - dy else oy + dy).coerceAtLeast(0)
                            try { wm.updateViewLayout(target, lp) } catch (_: Exception) {}
                        }
                    }
                    MotionEvent.ACTION_UP -> if (!moved) onTap?.invoke()
                }
                return true
            }
        })
    }

    private fun say(text: String, foot: String = "") {
        if (!::bubble.isInitialized) return
        bubble.text = text
        footer.text = foot
        footer.visibility = if (foot.isEmpty()) View.GONE else View.VISIBLE
        bubbleScroll.visibility = View.VISIBLE
    }

    // ------------------------------------------------------------------ toques reales (Shizuku)
    private fun startListening() {
        stopListening()
        if (board == null || !mirror) return
        if (!ShizukuHelper.granted()) {
            say("Shizuku no está listo 😿 Ábrelo, dale permiso a Clawd y reinicia Clawd. Mientras, usa el tablero pequeño.")
            return
        }
        val l = ShellTouchListener(screenW, screenH,
            { x1, y1, x2, y2 -> handler.post { onRawGesture(x1, y1, x2, y2) } },
            { msg -> handler.post { say("Toques ❌ $msg") } })
        l.start()
        listener = l
    }

    private fun stopListening() { listener?.stop(); listener = null }

    private fun overOurWindows(x: Float, y: Float): Boolean {
        for (v in listOf<View?>(mini, panel)) {
            if (v == null || v.visibility != View.VISIBLE) continue
            val loc = IntArray(2); v.getLocationOnScreen(loc)
            if (x >= loc[0] && x <= loc[0] + v.width && y >= loc[1] && y <= loc[1] + v.height) return true
        }
        return false
    }

    private fun onRawGesture(x1: Float, y1: Float, x2: Float, y2: Float) {
        if (calib != null) return
        val b = board ?: return
        if (!b.contains(x2, y2) || overOurWindows(x2, y2)) return
        val moved = hypot(x2 - x1, y2 - y1) > dp(12)
        if (moved && (!b.contains(x1, y1) || overOurWindows(x1, y1))) return
        onRealGesture(x1, y1, x2, y2, moved)
    }

    private fun squareAt(x: Float, y: Float): Pair<Int, Int> {
        val b = board ?: return 0 to 0
        val col = ((x - b.left) / (b.width() / 8f)).toInt().coerceIn(0, 7)
        val row = ((y - b.top) / (b.height() / 8f)).toInt().coerceIn(0, 7)
        return (if (whiteBottom) col else 7 - col) to (if (whiteBottom) 7 - row else row)
    }

    private fun onRealGesture(x1: Float, y1: Float, x2: Float, y2: Float, moved: Boolean) {
        val a = squareAt(x1, y1); val b = squareAt(x2, y2)
        scope.launch {
            try {
                if (moved) game.tap(a.first, a.second)
                val mv = game.tap(b.first, b.second)
                render()
                if (mv) analyze()
            } catch (e: Exception) { say("Stockfish ❌ ${e.message?.take(200)}") }
        }
    }

    private fun onTapSquare(file: Int, rank: Int) {
        scope.launch {
            try {
                val mv = game.tap(file, rank)
                render()
                if (mv) analyze()
            } catch (e: Exception) { say("Stockfish ❌ ${e.message?.take(200)}") }
        }
    }

    // ------------------------------------------------------------------ dibujo
    private fun squareRect(sq: Int): RectF? {
        val b = board ?: return null
        val file = sq % 8; val rank = sq / 8
        val col = if (whiteBottom) file else 7 - file; val row = if (whiteBottom) 7 - rank else rank
        val s = b.width() / 8f
        return RectF(b.left + col * s, b.top + row * s, b.left + (col + 1) * s, b.top + (row + 1) * s)
    }

    private fun arrowPx(): List<Arrow> {
        val b = board ?: return emptyList()
        val sq = b.width() / 8f
        return arrows.map { s ->
            val p1 = Chess.center(s.from[0] - 'a', s.from[1] - '1', whiteBottom, b.left, b.top, b.right, b.bottom)
            val p2 = Chess.center(s.to[0] - 'a', s.to[1] - '1', whiteBottom, b.left, b.top, b.right, b.bottom)
            Arrow(p1.x, p1.y, p2.x, p2.y, sq, s.color)
        }
    }

    private fun render() {
        val sel = game.selected
        miniBoard?.let { m ->
            m.placement = game.placement; m.whiteBottom = whiteBottom; m.selected = sel
            m.targets = if (sel >= 0) game.targetsFor(sel) else emptySet()
            m.lastMove = game.lastMove
            m.arrows = arrows.map { (it.from + it.to) to it.color }
            m.invalidate()
        }
        arrowsView?.let { a -> a.set(arrowPx()); a.setSelected(if (sel >= 0) squareRect(sel) else null) }
    }

    // ------------------------------------------------------------------ análisis con Stockfish
    private fun analyze() {
        job?.cancel()
        job = scope.launch {
            try {
                val fen = game.fen
                val parts = fen.split(" ")
                val stm = parts[1][0]
                val canon = Chess.fromFen(parts[0])
                if (game.legal.isEmpty()) {
                    val inCheck = Chess.kingAttacked(canon, white = stm == 'w')
                    arrows = emptyList(); render()
                    say(if (inCheck) "¡Jaque mate! Ganan las ${if (stm == 'w') "negras" else "blancas"} 🏁" else "Tablas por ahogado 🤝")
                    return@launch
                }
                say("Pensando… 🤔")
                val picks = ArrayList<Pick>()
                val notes = HashMap<Char, String>()
                for (side in listOf(stm, if (stm == 'w') 'b' else 'w')) {
                    val f = if (side == stm) fen else {
                        if (Chess.kingAttacked(canon, white = side == 'b')) { notes[side] = "no aplica (rey en jaque)"; continue }
                        "${parts[0]} $side ${parts[2]} - 0 1"
                    }
                    val an = engine.analyze(f, 450)
                    if (an == null) { notes[side] = "sin jugadas legales"; continue }
                    picks += Pick(side, an, canon[an.best[1] - '1'][an.best[0] - 'a'])
                }

                fun line(side: Char): String {
                    val label = if (side == 'w') "🔵 Blancas" else "🔴 Negras"
                    val mark = if (side == stm) "▶ " else ""
                    val p = picks.firstOrNull { it.side == side } ?: return "$mark$label: ${notes[side] ?: "—"}"
                    val a = p.an.best
                    val from = a.substring(0, 2); val to = a.substring(2, 4)
                    var s = if (p.piece.uppercaseChar() == 'K' && abs(from[0] - to[0]) == 2)
                        "enroque ${if (to[0] > from[0]) "corto" else "largo"}"
                    else "${Chess.pieceName(p.piece)} de $from a $to"
                    if (a.length > 4) s += " y corona a ${Chess.pieceName(a[4])}"
                    val m = p.an.mate
                    if (m != null && m > 0) s += " · mate en $m"
                    return "$mark$label: $s"
                }

                arrows = picks.map { Spec(it.an.best.substring(0, 2), it.an.best.substring(2, 4), if (it.side == 'w') Colors.BLUE else Colors.RED) }
                render()
                val nodes = picks.sumOf { it.an.nodes }
                val depth = picks.maxOfOrNull { it.an.depth } ?: 0
                val nodesTxt = if (nodes >= 1_000_000) String.format(Locale.US, "%.1fM", nodes / 1e6) else "${nodes / 1000}k"
                say(line('w') + "\n" + line('b'), "⚙ ${engine.engineName} · prof. $depth · $nodesTxt nodos · ${game.moves.size} jugadas")
            } catch (e: Exception) {
                say("Stockfish ❌ ${e.message?.take(200)}")
            }
        }
    }

    // ------------------------------------------------------------------ calibración: 4 puntos
    private fun startCalibration() {
        calib?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        stopListening()
        val pts = ArrayList<PointF>()
        val corners = listOf("SUPERIOR IZQUIERDA", "SUPERIOR DERECHA", "INFERIOR DERECHA", "INFERIOR IZQUIERDA")
        val root = FrameLayout(svc)

        fun rectFrom(): RectF {
            val l = pts.minOf { it.x }; val r = pts.maxOf { it.x }; val t = pts.minOf { it.y }; val b = pts.maxOf { it.y }
            val s = ((r - l) + (b - t)) / 2f; val cx = (l + r) / 2f; val cy = (t + b) / 2f
            return RectF(cx - s / 2, cy - s / 2, cx + s / 2, cy + s / 2)
        }

        val buttons = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL; visibility = View.GONE; gravity = Gravity.CENTER
        }
        val draw = object : View(svc) {
            val dim = Paint().apply { color = 0x88000000.toInt() }
            val pt = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFFFF5252.toInt(); strokeWidth = dp(3).toFloat() }
            val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xAAFFFFFF.toInt(); strokeWidth = dp(1).toFloat() }
            val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = dp(17).toFloat(); textAlign = Paint.Align.CENTER }
            override fun onDraw(c: Canvas) {
                c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dim)
                for (p in pts) { c.drawCircle(p.x, p.y, dp(10).toFloat(), pt); c.drawLine(p.x - dp(18), p.y, p.x + dp(18), p.y, pt); c.drawLine(p.x, p.y - dp(18), p.x, p.y + dp(18), pt) }
                if (pts.size == 4) {
                    val r = rectFrom(); val s = r.width() / 8f
                    for (k in 0..8) { c.drawLine(r.left + k * s, r.top, r.left + k * s, r.bottom, grid); c.drawLine(r.left, r.top + k * s, r.right, r.top + k * s, grid) }
                    c.drawText("¿La cuadrícula coincide con el tablero? Elige tu lado:", width / 2f, dp(90).toFloat(), txt)
                } else {
                    c.drawText("Calibrar tablero (${pts.size + 1}/4)", width / 2f, dp(80).toFloat(), txt)
                    c.drawText("Toca la esquina ${corners[pts.size]}", width / 2f, dp(106).toFloat(), txt)
                }
            }
        }
        draw.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_UP && pts.size < 4) {
                pts += PointF(e.rawX, e.rawY)
                if (pts.size == 4) buttons.visibility = View.VISIBLE
                draw.invalidate()
            }
            true
        }

        fun finish(wb: Boolean) {
            val r = rectFrom()
            if (r.width() < screenW * 0.3f) { say("Ese tablero salió muy pequeño 😿 Repite la calibración."); pts.clear(); buttons.visibility = View.GONE; draw.invalidate(); return }
            board = r; whiteBottom = wb
            Prefs.saveBoard(svc, r, wb)
            try { wm.removeView(root) } catch (_: Exception) {}
            calib = null
            if (mirror) startListening()
            refreshChips(); render()
            say("¡Listo! Tablero calibrado ✅ Haz tu jugada en el juego.")
        }
        buttons.addView(pill("Blancas abajo", "#D97757") { finish(true) })
        buttons.addView(pill("Negras abajo", "#5D4037") { finish(false) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8) })
        buttons.addView(pill("Repetir", "#616161") { pts.clear(); buttons.visibility = View.GONE; draw.invalidate() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8) })

        root.addView(draw, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(buttons, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply { bottomMargin = dp(140) })
        wm.addView(root, params(screenW, screenH, FULL).apply { x = 0; y = 0 })
        calib = root
    }
}
