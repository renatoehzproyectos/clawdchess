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
import android.os.SystemClock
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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
    private val engine = StockfishEngine(svc)          // posición de la partida + bando al que le toca
    private val engineB = StockfishEngine(svc)         // el otro bando, en paralelo
    private val game = Game(engine).also { it.beforeReload = { cancelSearch() } }
    private val cache = object : LinkedHashMap<String, StockfishEngine.Analysis>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, StockfishEngine.Analysis>?) = size > 200
    }

    private var shown = false
    private var board: RectF? = Prefs.board(svc)
    private var whiteBottom = Prefs.whiteBottom(svc)
    private var mirror = true
    private var freeMode = false
    private var screenW = 0
    private var screenH = 0
    private var arrows: List<Spec> = emptyList()
    private var job: Job? = null
    private var analysisId = 0
    private var listener: ShellTouchListener? = null
    private var trackingOn = true
    @Volatile private var arrowsHidden = false
    private lateinit var trackStatus: TextView
    private var commentOn = true
    private var lastCtx: Commentary.Ctx? = null
    @Volatile private var blocked: List<RectF> = emptyList()
    private var panelLp: WindowManager.LayoutParams? = null
    private lateinit var chipTrack: Button
    private lateinit var chipComment: Button
    private val tracker = BoardTracker(object : BoardTracker.Host {
        override fun boardRect() = board
        override fun whiteBottom() = this@ClawdUi.whiteBottom
        override fun screenSize() = screenW to screenH
        override fun blockedRects() = blocked
        override fun arrowsPx() = if (arrowsHidden) emptyList() else arrowPx()
        override fun canon() = Chess.fromFen(game.placement)
        override fun legalMoves() = game.legal
        override fun sideToMove() = game.sideToMove
        override fun mySide() = if (this@ClawdUi.whiteBottom) 'w' else 'b'
        override fun mirrorOn() = mirror && listener != null
        override fun lastMove() = game.lastMove
        override fun detected(uci: String) { applyDetected(uci) }
        override fun detectedSequence(moves: List<String>) { applyDetectedSeq(moves) }
        override fun fen() = game.fen
        override fun message(msg: String) { say(msg) }
        override fun status(text: String) { setTrackStatus(text) }
        override fun pollChanged() { updateArrowsVisibility() }
    })

    private var arrowsView: ArrowsView? = null
    private var mini: LinearLayout? = null
    private var miniLp: WindowManager.LayoutParams? = null
    private var miniBoard: MiniBoardView? = null
    private var panel: LinearLayout? = null
    private var calib: FrameLayout? = null
    private var profilesWin: FrameLayout? = null
    private lateinit var bubbleScroll: ScrollView
    private lateinit var bubble: TextView
    private lateinit var footer: TextView
    private lateinit var menuRow: LinearLayout
    private lateinit var btnFF: Button
    private lateinit var chipSide: Button
    private lateinit var chipMirror: Button
    private lateinit var chipTurn: Button

    private fun dp(v: Int) = (v * svc.resources.displayMetrics.density).toInt()
    private val DARK = Color.parseColor("#2B1A14")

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
        if (board == null) startCalibration() else { startListening(); startTracking() }

        // calienta el segundo motor para que el primer análisis sea instantáneo
        scope.launch(Dispatchers.IO) { try { engineB.analyze(Game.START_FEN, 30) } catch (_: Exception) {} }
        scope.launch {
            try { game.refresh() } catch (e: Exception) { say("Stockfish ❌ ${e.message?.take(200)}") }
            render()
            if (board != null) say("¡Hola! Soy Clawd 🦀 Juega normal: leo tus toques con Shizuku. Los movimientos del rival tócalos en el tablero pequeño.")
        }
    }

    fun hide() {
        if (!shown) return
        cancelSearch()
        stopListening()
        stopTracking()
        closeProfiles()
        listOf(calib, panel, mini, arrowsView).forEach { v -> v?.let { try { wm.removeView(it) } catch (_: Exception) {} } }
        calib = null; panel = null; mini = null; arrowsView = null
        shown = false
    }

    fun destroy() { hide(); tracker.stop(); scope.cancel(); engine.close(); engineB.close() }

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
        box.post {                                           // si quedó parcialmente fuera de la pantalla, se mete
            val maxX = screenW - box.width
            if (lp.x > maxX) { lp.x = maxOf(0, maxX); try { wm.updateViewLayout(box, lp) } catch (_: Exception) {} }
            updateBlocked()
        }
    }

    private fun buildPanel() {
        bubble = TextView(svc).apply { setTextColor(DARK); textSize = 14f }
        footer = TextView(svc).apply { setTextColor(Color.parseColor("#7A6A63")); textSize = 10f; visibility = View.GONE }
        val inner = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(8)); addView(bubble); addView(footer)
        }
        bubbleScroll = MaxHeightScroll(svc, dp(230)).apply {
            background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(16).toFloat(); setStroke(dp(2), Color.parseColor("#D97757")) }
            addView(inner); visibility = View.GONE
        }

        trackStatus = TextView(svc).apply {
            textSize = 10f; setTextColor(Color.WHITE); visibility = View.GONE
            background = GradientDrawable().apply { setColor(0xCC2B1A14.toInt()); cornerRadius = dp(8).toFloat() }
            setPadding(dp(8), dp(2), dp(8), dp(2))
        }
        val mascot = ClawdView(svc)
        ObjectAnimator.ofFloat(mascot, "translationY", 0f, -dp(3).toFloat()).apply {
            duration = 700; repeatCount = ValueAnimator.INFINITE; repeatMode = ValueAnimator.REVERSE; start()
        }

        val btnAnalyze = pill("Analizar", "#D97757") { analyze() }
        btnFF = pill("FF", "#8D6E63") { toggleFree() }
        val btnClose = pill("✕", "#99000000") { hide(); (svc as? android.app.Service)?.stopSelf() }

        val row = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(mascot, LinearLayout.LayoutParams(dp(56), dp(56)))
            addView(btnAnalyze, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply { leftMargin = dp(6) })
            addView(btnFF, LinearLayout.LayoutParams(dp(48), dp(38)).apply { leftMargin = dp(6) })
            addView(btnClose, LinearLayout.LayoutParams(dp(44), dp(38)).apply { leftMargin = dp(6) })
        }

        chipSide = chip("") { whiteBottom = !whiteBottom; Prefs.setWhiteBottom(svc, whiteBottom); refreshChips(); render() }
        chipMirror = chip("") { mirror = !mirror; if (mirror) startListening() else stopListening(); refreshChips() }
        chipTurn = chip("") {
            scope.launch {
                try {
                    val err = game.flipTurn()
                    if (err != null) say(err) else { lastCtx = null; tracker.resync(game.lastMove); arrows = emptyList(); render(); analyze() }
                } catch (e: Exception) { say("Ups 😿 ${e.message?.take(120)}") }
            }
        }
        chipTrack = chip("") { trackingOn = !trackingOn; if (trackingOn) startTracking() else stopTracking(); refreshChips() }
        chipComment = chip("") { commentOn = !commentOn; refreshChips(); analyze() }
        fun chipsRow(vararg v: View) = LinearLayout(svc).apply { orientation = LinearLayout.HORIZONTAL; v.forEach { addView(it) } }
        menuRow = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            addView(chipsRow(chip("Nueva") { newGame() }, chip("Calibrar") { startCalibration() }, chip("Perfiles") { showProfiles() }))
            addView(chipsRow(chipTurn, chipSide, chipMirror))
            addView(chipsRow(chipTrack, chipComment,
                chip("Tablero") { mini?.visibility = if (mini?.visibility == View.VISIBLE) View.GONE else View.VISIBLE; handler.post { updateBlocked() } }))
        }
        refreshChips()

        val p = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            addView(bubbleScroll, LinearLayout.LayoutParams(dp(300), ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(trackStatus, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3); bottomMargin = dp(3) })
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
        chipTurn.text = if (game.sideToMove == 'w') "Turno: blancas" else "Turno: negras"
        chipTrack.text = if (trackingOn) "Rastreo: sí" else "Rastreo: no"
        chipComment.text = if (commentOn) "Comentario: sí" else "Comentario: no"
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
                            lp.x = (ox + dx).coerceIn(0, maxOf(0, screenW - target.width))
                            lp.y = (if (bottomAnchored) oy - dy else oy + dy).coerceIn(0, maxOf(0, screenH - target.height))
                            try { wm.updateViewLayout(target, lp) } catch (_: Exception) {}
                        }
                    }
                    MotionEvent.ACTION_UP -> { if (!moved) onTap?.invoke(); handler.postDelayed({ updateBlocked() }, 120) }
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
        bubbleScroll.post { updateBlocked() }
    }

    /** Zonas de pantalla ocupadas por nuestras propias ventanas (el rastreo las ignora). */
    private fun updateBlocked() {
        val out = ArrayList<RectF>()
        for (v in listOf<View?>(mini, panel)) {
            if (v == null || v.visibility != View.VISIBLE || v.width == 0) continue
            val loc = IntArray(2); v.getLocationOnScreen(loc)
            out += RectF(loc[0].toFloat(), loc[1].toFloat(), (loc[0] + v.width).toFloat(), (loc[1] + v.height).toFloat())
        }
        blocked = out
    }

    // ------------------------------------------------------------------ seguimiento automático de piezas
    private fun startTracking() {
        if (!trackingOn || board == null || calib != null) return
        if (!ShizukuHelper.granted()) {
            say("Rastreo: Shizuku no está listo 😿 Ábrelo, dale permiso a Clawd y reinicia Clawd.")
            return
        }
        updateBlocked()
        trackStatus.visibility = View.VISIBLE
        setTrackStatus("👁 iniciando…")
        tracker.start()
    }

    private fun stopTracking() {
        tracker.stop()
        if (::trackStatus.isInitialized) trackStatus.visibility = View.GONE
        arrowsHidden = false
        arrowsView?.visibility = View.VISIBLE
    }

    private fun setTrackStatus(t: String) {
        if (!::trackStatus.isInitialized) return
        trackStatus.text = t
        trackStatus.visibility = View.VISIBLE
        trackStatus.post { updateBlocked() }
    }

    /** Mientras se vigila la pantalla, las flechas del tablero real se ocultan (se ven en el tablero pequeño). */
    private fun updateArrowsVisibility() {
        val hide = tracker.waiting()
        arrowsHidden = hide
        arrowsView?.visibility = if (hide) View.INVISIBLE else View.VISIBLE
    }

    private fun makeCtx(): Commentary.Ctx? {
        val u = game.moves.lastOrNull() ?: return null
        return Commentary.Ctx(game.fenBeforeLast, u, game.fen, game.legal.isEmpty(), Openings.name(game))
    }

    /** El seguimiento vio una jugada del rival en pantalla: se aplica a la partida y se analiza. */
    private fun applyDetected(uci: String) {
        scope.launch {
            try {
                if (game.applyMove(uci)) {
                    lastCtx = makeCtx()
                    render()
                    analyze()
                }
            } catch (e: Exception) { say("Stockfish ❌ ${e.message?.take(200)}") }
        }
    }

    /** El rastreo reconstruyó varias jugadas (se perdió alguna): se aplican todas y se analiza. */
    private fun applyDetectedSeq(seq: List<String>) {
        scope.launch {
            try {
                if (game.applySequence(seq)) {
                    lastCtx = makeCtx()
                    render()
                    say("Me perdí ${seq.size} jugada(s) y las reconstruí viendo el tablero: ${seq.joinToString(" ")} ✅")
                    analyze()
                } else {
                    say("No pude validar la reconstrucción (${seq.joinToString(" ")}) 😿 Corrige con FF y sigo.")
                    tracker.resync(game.lastMove, false)
                }
            } catch (e: Exception) { say("Stockfish ❌ ${e.message?.take(200)}") }
        }
    }

    // ------------------------------------------------------------------ FF (free fix) y partida nueva
    private fun toggleFree() {
        freeMode = !freeMode
        (btnFF.background as? GradientDrawable)?.setColor(if (freeMode) 0xFFF9A825.toInt() else Color.parseColor("#8D6E63"))
        btnFF.setTextColor(if (freeMode) Color.BLACK else Color.WHITE)
        game.clearSelection()
        if (freeMode) {
            menuRow.visibility = View.VISIBLE
            say("🔧 FF activo: en el tablero pequeño mueve cualquier pieza a cualquier casilla (también capturando). " +
                "Usa «Turno» si hace falta. Toca FF otra vez para terminar.")
        } else {
            say("FF terminado ✅")
            lastCtx = null; tracker.resync(game.lastMove)
            analyze()
        }
        render()
    }

    private fun newGame() {
        scope.launch {
            try {
                game.reset()
                lastCtx = null; tracker.resync(null)
                engine.newGame(); engineB.newGame()
                synchronized(cache) { cache.clear() }
                arrows = emptyList(); render()
                say("Partida nueva ♟️")
                analyze()
            } catch (e: Exception) { say("Ups 😿 ${e.message?.take(120)}") }
        }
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
        for (v in listOf<View?>(mini, panel, calib, profilesWin)) {
            if (v == null || v.visibility != View.VISIBLE) continue
            val loc = IntArray(2); v.getLocationOnScreen(loc)
            if (x >= loc[0] && x <= loc[0] + v.width && y >= loc[1] && y <= loc[1] + v.height) return true
        }
        return false
    }

    private fun onRawGesture(x1: Float, y1: Float, x2: Float, y2: Float) {
        if (calib != null || freeMode) return
        val b = board ?: return
        if (!b.contains(x2, y2) || overOurWindows(x2, y2)) return
        val moved = hypot(x2 - x1, y2 - y1) > dp(12)
        if (moved && (!b.contains(x1, y1) || overOurWindows(x1, y1))) return
        val a = squareAt(x1, y1); val c = squareAt(x2, y2)
        scope.launch {
            try {
                if (moved) game.tap(a.first, a.second)
                val mv = game.tap(c.first, c.second)
                render()
                if (mv) {
                    lastCtx = makeCtx()
                    tracker.addPending(game.moves.last(), Chess.fromFen(game.fenBeforeLast.substringBefore(" ")))
                    analyze()
                }
            } catch (e: Exception) { say("Stockfish ❌ ${e.message?.take(200)}") }
        }
    }

    private fun squareAt(x: Float, y: Float): Pair<Int, Int> {
        val b = board ?: return 0 to 0
        val col = ((x - b.left) / (b.width() / 8f)).toInt().coerceIn(0, 7)
        val row = ((y - b.top) / (b.height() / 8f)).toInt().coerceIn(0, 7)
        return (if (whiteBottom) col else 7 - col) to (if (whiteBottom) 7 - row else row)
    }

    private fun onTapSquare(file: Int, rank: Int) {
        scope.launch {
            try {
                if (freeMode) {
                    val err = game.freeTap(file, rank)
                    render()
                    if (err != null) say(err)
                } else {
                    val mv = game.tap(file, rank)
                    render()
                    if (mv) { lastCtx = makeCtx(); tracker.resync(game.lastMove); analyze() }
                }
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
            m.targets = if (sel >= 0 && !freeMode) game.targetsFor(sel) else emptySet()
            m.lastMove = game.lastMove
            m.arrows = arrows.map { (it.from + it.to) to it.color }
            m.invalidate()
        }
        arrowsView?.let { a -> a.set(arrowPx()); a.setSelected(if (sel >= 0) squareRect(sel) else null) }
        if (::chipTurn.isInitialized) refreshChips()
        tracker.updatePoll()
        updateArrowsVisibility()
    }

    // ------------------------------------------------------------------ análisis con Stockfish (rápido, mismo resultado)
    private fun cancelSearch() {
        job?.cancel()
        engine.interrupt(); engineB.interrupt()      // corta la búsqueda en curso al instante
    }

    private fun analyze() {
        cancelSearch()
        val token = ++analysisId
        val fen = game.fen
        val legal = game.legal
        job = scope.launch {
            try {
                val t0 = SystemClock.elapsedRealtime()
                val parts = fen.split(" ")
                val stm = parts[1][0]
                val other = if (stm == 'w') 'b' else 'w'
                val canon = Chess.fromFen(parts[0])
                if (legal.isEmpty()) {
                    val inCheck = Chess.kingAttacked(canon, white = stm == 'w')
                    arrows = emptyList(); render()
                    val end = if (inCheck) "¡Jaque mate! Ganan las ${if (stm == 'w') "negras" else "blancas"} 🏁" else "Tablas por ahogado 🤝"
                    val extra = if (commentOn && lastCtx != null) "\n\n" + Commentary.build(lastCtx, null, null, fen, if (whiteBottom) 'w' else 'b').substringBefore("\n\n💡") else ""
                    say(end + extra)
                    return@launch
                }
                val notes = HashMap<Char, String>()
                val fens = LinkedHashMap<Char, String>()
                fens[stm] = fen
                if (Chess.kingAttacked(canon, white = other == 'b')) notes[other] = "no aplica (rey en jaque)"
                else fens[other] = "${parts[0]} $other ${parts[2]} - 0 1"

                val picks = HashMap<Char, Pick>()
                val done = HashSet<Char>()
                var commentText = ""
                fun pickOf(side: Char, an: StockfishEngine.Analysis) = Pick(side, an, canon[an.best[1] - '1'][an.best[0] - 'a'])

                fun line(side: Char): String {
                    val label = if (side == 'w') "🔵 Blancas" else "🔴 Negras"
                    val mark = if (side == stm) "▶ " else ""
                    val p = picks[side] ?: return "$mark$label: ${notes[side] ?: "buscando…"}"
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

                fun publish(isFinal: Boolean) {
                    arrows = picks.values.map { Spec(it.an.best.substring(0, 2), it.an.best.substring(2, 4), if (it.side == 'w') Colors.BLUE else Colors.RED) }
                    render()
                    val depth = picks.values.maxOfOrNull { it.an.depth } ?: 0
                    val nodes = picks.values.sumOf { it.an.nodes }
                    val nodesTxt = if (nodes >= 1_000_000) String.format(Locale.US, "%.1fM", nodes / 1e6) else "${nodes / 1000}k"
                    val secs = (SystemClock.elapsedRealtime() - t0) / 1000.0
                    val foot = if (isFinal) "⚙ ${engine.engineName} · prof. $depth · $nodesTxt nodos · ${String.format(Locale.US, "%.2f", secs)}s"
                    else "⚙ ${engine.engineName} · afinando… prof. $depth"
                    say(line('w') + "\n" + line('b') + (if (commentText.isNotEmpty()) "\n\n$commentText" else ""), foot)
                }

                // los dos bandos se analizan A LA VEZ (cada uno con su motor) y se muestra la jugada provisional al instante
                val tasks = fens.map { (side, f) ->
                    async(Dispatchers.IO) {
                        val cached = synchronized(cache) { cache[f] }
                        if (cached != null) return@async side to cached
                        if (side == stm && legal.size == 1) {                       // jugada forzada: no hace falta buscar
                            val m = legal.first()
                            return@async side to StockfishEngine.Analysis(m, null, null, m, 0, 0)
                        }
                        val eng = if (side == stm) engine else engineB
                        side to eng.analyze(f, 450) { part ->
                            handler.post {
                                if (token == analysisId && side !in done) {
                                    val old = picks[side]
                                    if (old == null || part.depth >= old.an.depth) { picks[side] = pickOf(side, part); publish(false) }
                                }
                            }
                        }
                    }
                }
                for ((side, an) in tasks.awaitAll()) {
                    done += side
                    if (an == null) { notes[side] = "sin jugadas legales"; picks.remove(side); continue }
                    picks[side] = pickOf(side, an)
                    synchronized(cache) { cache[fens[side]!!] = an }
                }
                publish(true)

                // comentario profesional: qué significó la última jugada y por qué se recomienda la siguiente
                if (commentOn && picks[stm] != null) {
                    val ctx = lastCtx
                    var an0: StockfishEngine.Analysis? = null
                    if (ctx != null) {
                        an0 = synchronized(cache) { cache[ctx.fenBefore] }
                        if (an0 == null) {
                            an0 = engineB.analyze(ctx.fenBefore, 250)
                            if (an0 != null) synchronized(cache) { cache[ctx.fenBefore] = an0 }
                        }
                    }
                    commentText = Commentary.build(ctx, an0, picks[stm]?.an, fen, if (whiteBottom) 'w' else 'b')
                    if (token == analysisId) publish(true)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Stockfish ❌ ${e.message?.take(200)}")
            }
        }
    }

    // ------------------------------------------------------------------ calibraciones guardadas
    private fun closeProfiles() {
        profilesWin?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        profilesWin = null
    }

    private fun loadProfile(p: Profile) {
        board = RectF(p.rect); whiteBottom = p.whiteBottom
        Prefs.saveBoard(svc, p.rect, p.whiteBottom)
        startListening(); startTracking(); lastCtx = null; tracker.resync(game.lastMove); render()
        say("Calibración «${p.name}» cargada ✅")
    }

    private fun showProfiles() {
        closeProfiles()
        val root = FrameLayout(svc).apply { setBackgroundColor(0x99000000.toInt()); setOnClickListener { closeProfiles() } }
        val card = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(12), dp(14), dp(12)); isClickable = true
            background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(18).toFloat() }
        }
        card.addView(TextView(svc).apply { text = "Mis calibraciones"; textSize = 17f; setTextColor(DARK) })
        val list = Prefs.profiles(svc)
        if (list.isEmpty()) card.addView(TextView(svc).apply {
            text = "Aún no hay ninguna. Se guardan solas cuando terminas de calibrar."
            textSize = 13f; setTextColor(DARK); setPadding(0, dp(8), 0, dp(8))
        })
        list.forEachIndexed { i, p ->
            val row = LinearLayout(svc).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6), 0, 0) }
            row.addView(pill("${p.name} · ${if (p.whiteBottom) "blancas" else "negras"} abajo", "#D97757") { loadProfile(p); closeProfiles() },
                LinearLayout.LayoutParams(0, dp(40), 1f))
            row.addView(pill("✕", "#9E9E9E") { Prefs.deleteProfile(svc, i); showProfiles() },
                LinearLayout.LayoutParams(dp(44), dp(40)).apply { leftMargin = dp(6) })
            card.addView(row)
        }
        card.addView(pill("Cerrar", "#616161") { closeProfiles() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)).apply { topMargin = dp(10) })
        root.addView(card, FrameLayout.LayoutParams(dp(310), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        wm.addView(root, params(screenW, screenH, FULL).apply { x = 0; y = 0 })
        profilesWin = root
    }

    // ------------------------------------------------------------------ calibración: 4 puntos arrastrables
    private fun startCalibration() {
        calib?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        closeProfiles()
        stopListening()
        stopTracking()
        val pts = ArrayList<PointF>()
        board?.let { b ->                                    // si ya hay una calibración, se parte de ella para ajustarla
            pts += PointF(b.left, b.top); pts += PointF(b.right, b.top)
            pts += PointF(b.right, b.bottom); pts += PointF(b.left, b.bottom)
        }
        val corners = listOf("SUPERIOR IZQUIERDA", "SUPERIOR DERECHA", "INFERIOR DERECHA", "INFERIOR IZQUIERDA")
        val root = FrameLayout(svc)

        fun rectFrom(): RectF {
            val l = pts.minOf { it.x }; val r = pts.maxOf { it.x }; val t = pts.minOf { it.y }; val b = pts.maxOf { it.y }
            val s = ((r - l) + (b - t)) / 2f; val cx = (l + r) / 2f; val cy = (t + b) / 2f
            return RectF(cx - s / 2, cy - s / 2, cx + s / 2, cy + s / 2)
        }

        val buttons = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            visibility = if (pts.size == 4) View.VISIBLE else View.GONE
        }
        val draw = object : View(svc) {
            val dim = Paint().apply { color = 0x88000000.toInt() }
            val pt = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFFFF5252.toInt(); strokeWidth = dp(3).toFloat() }
            val guide = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x66FF5252; strokeWidth = dp(1).toFloat() }
            val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xAAFFFFFF.toInt(); strokeWidth = dp(1).toFloat() }
            val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = dp(16).toFloat(); textAlign = Paint.Align.CENTER }
            override fun onDraw(c: Canvas) {
                c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dim)
                for (p in pts) {
                    c.drawLine(0f, p.y, width.toFloat(), p.y, guide)            // líneas guía: ayudan a alinear con el borde del tablero
                    c.drawLine(p.x, 0f, p.x, height.toFloat(), guide)
                    c.drawCircle(p.x, p.y, dp(10).toFloat(), pt)
                    c.drawLine(p.x - dp(18), p.y, p.x + dp(18), p.y, pt); c.drawLine(p.x, p.y - dp(18), p.x, p.y + dp(18), pt)
                }
                if (pts.size == 4) {
                    val r = rectFrom(); val s = r.width() / 8f
                    for (k in 0..8) { c.drawLine(r.left + k * s, r.top, r.left + k * s, r.bottom, grid); c.drawLine(r.left, r.top + k * s, r.right, r.top + k * s, grid) }
                    c.drawText("Desliza los puntos hasta ajustar la cuadrícula.", width / 2f, dp(80).toFloat(), txt)
                    c.drawText("Luego elige tu lado:", width / 2f, dp(104).toFloat(), txt)
                } else {
                    c.drawText("Calibrar tablero (${pts.size + 1}/4)", width / 2f, dp(80).toFloat(), txt)
                    c.drawText("Toca la esquina ${corners[pts.size]}", width / 2f, dp(104).toFloat(), txt)
                }
            }
        }
        var drag = -1; var gx = 0f; var gy = 0f
        draw.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    var best = -1; var bd = dp(56).toFloat()
                    pts.forEachIndexed { i, p -> val d = hypot(p.x - e.rawX, p.y - e.rawY); if (d < bd) { bd = d; best = i } }
                    if (best >= 0) { drag = best; gx = pts[best].x - e.rawX; gy = pts[best].y - e.rawY }   // se agarra sin saltar al dedo
                    else if (pts.size < 4) { pts += PointF(e.rawX, e.rawY); drag = pts.lastIndex; gx = 0f; gy = 0f }
                    draw.invalidate()
                }
                MotionEvent.ACTION_MOVE -> if (drag >= 0) { pts[drag].set(e.rawX + gx, e.rawY + gy); draw.invalidate() }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    drag = -1
                    if (pts.size == 4) buttons.visibility = View.VISIBLE
                    draw.invalidate()
                }
            }
            true
        }

        fun finish(wb: Boolean) {
            val r = rectFrom()
            if (r.width() < screenW * 0.3f) {
                say("Ese tablero salió muy pequeño 😿 Repite la calibración.")
                pts.clear(); buttons.visibility = View.GONE; draw.invalidate(); return
            }
            board = r; whiteBottom = wb
            Prefs.saveBoard(svc, r, wb)
            val name = Prefs.addProfile(svc, r, wb)           // además se guarda en «Mis calibraciones»
            try { wm.removeView(root) } catch (_: Exception) {}
            calib = null
            if (mirror) startListening()
            startTracking(); lastCtx = null; tracker.resync(game.lastMove)
            render()
            say("¡Listo! Calibración guardada como «$name» ✅ Haz tu jugada en el juego.")
        }
        buttons.addView(pill("Blancas abajo", "#D97757") { finish(true) })
        buttons.addView(pill("Negras abajo", "#5D4037") { finish(false) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8) })
        buttons.addView(pill("Repetir", "#616161") { pts.clear(); buttons.visibility = View.GONE; draw.invalidate() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8) })

        root.addView(draw, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(buttons, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply { bottomMargin = dp(140) })
        wm.addView(root, params(screenW, screenH, FULL).apply { x = 0; y = 0 })
        calib = root
    }
}
