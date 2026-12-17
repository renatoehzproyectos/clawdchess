package com.clawd.chessbuddy

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Partida en curso. Stockfish valida las jugadas; aquí se lleva la selección, la posición base y las jugadas. */
class Game(private val engine: StockfishEngine) {
    companion object { const val START_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1" }

    val moves = ArrayList<String>()
    var baseFen = START_FEN                    // posición de partida; las jugadas de [moves] se aplican encima
        private set
    var fen = START_FEN
        private set
    var legal: Set<String> = emptySet()
        private set
    var selected = -1                          // casilla seleccionada: columna + 8 * fila
    var lastMove: String? = null
        private set
    var fenBeforeLast = START_FEN              // posición justo antes de la última jugada (para comentarla)
        private set
    var beforeReload: (() -> Unit)? = null     // se avisa antes de consultar a Stockfish (para cortar búsquedas en curso)
    private val lock = Mutex()

    val placement: String get() = fen.substringBefore(" ")
    val sideToMove: Char get() = fen.split(" ")[1][0]

    private fun name(sq: Int) = "${'a' + sq % 8}${'1' + sq / 8}"
    private fun idx(n: String) = (n[0] - 'a') + 8 * (n[1] - '1')

    suspend fun refresh() = lock.withLock { reload() }
    private suspend fun reload() {
        beforeReload?.invoke()
        val s = engine.state(baseFen, moves)
        fen = s.first; legal = s.second
        lastMove = moves.lastOrNull()
    }

    fun clearSelection() { selected = -1 }

    fun targetsFor(sq: Int): Set<Int> = legal.filter { it.startsWith(name(sq)) }.map { idx(it.substring(2, 4)) }.toSet()

    /** Toque en una casilla (modo normal, solo jugadas legales). Devuelve true si se jugó una jugada. */
    suspend fun tap(file: Int, rank: Int): Boolean = lock.withLock {
        val sq = file + 8 * rank
        val piece = Chess.fromFen(placement)[rank][file]
        val mine = piece != '.' && piece.isUpperCase() == (sideToMove == 'w')
        if (selected < 0) { if (mine) selected = sq; return@withLock false }
        if (sq == selected) { selected = -1; return@withLock false }
        if (mine) { selected = sq; return@withLock false }
        val uci = name(selected) + name(sq)
        val chosen = when {
            uci in legal -> uci
            "${uci}q" in legal -> "${uci}q"          // coronación: dama por defecto
            else -> null
        }
        selected = -1
        if (chosen == null) return@withLock false
        fenBeforeLast = fen
        moves += chosen
        reload()
        true
    }

    /** Aplica una jugada ya conocida (p. ej. detectada en pantalla). Devuelve true si era legal. */
    suspend fun applyMove(uci: String): Boolean = lock.withLock {
        if (uci !in legal) return@withLock false
        selected = -1
        fenBeforeLast = fen
        moves += uci
        reload()
        true
    }

    /** Aplica varias jugadas seguidas (reconstrucción). Si alguna no es legal, no se aplica ninguna. */
    suspend fun applySequence(seq: List<String>): Boolean = lock.withLock {
        val start = moves.size
        selected = -1
        for (u in seq) {
            if (u !in legal) {
                while (moves.size > start) moves.removeAt(moves.lastIndex)
                reload()
                return@withLock false
            }
            fenBeforeLast = fen
            moves += u
            reload()
        }
        true
    }

    // ---------------- FF (free fix): mover cualquier pieza a cualquier casilla ----------------
    /** Devuelve un mensaje de error, o null si todo salió bien. */
    suspend fun freeTap(file: Int, rank: Int): String? = lock.withLock {
        val sq = file + 8 * rank
        val canon = Chess.fromFen(placement)
        if (selected < 0) { if (canon[rank][file] != '.') selected = sq; return@withLock null }
        if (sq == selected) { selected = -1; return@withLock null }
        val sf = selected % 8; val sr = selected / 8
        var piece = canon[sr][sf]
        selected = -1
        if (piece == '.') return@withLock null
        if (piece == 'P' && rank == 7) piece = 'Q'          // coronación automática
        if (piece == 'p' && rank == 0) piece = 'q'
        canon[sr][sf] = '.'
        canon[rank][file] = piece
        rebuild(canon, sideToMove, name(sr * 8 + sf) + name(sq))
    }

    /** Cambia a quién le toca. Devuelve un mensaje de error, o null. */
    suspend fun flipTurn(): String? = lock.withLock {
        selected = -1
        val canon = Chess.fromFen(placement)
        val nt = if (sideToMove == 'w') 'b' else 'w'
        if (Chess.kingAttacked(canon, white = nt == 'b')) return@withLock "No se puede cambiar el turno: ese rey estaría en jaque 🙅"
        rebuild(canon, nt, null)
    }

    suspend fun reset() = lock.withLock {
        baseFen = START_FEN; moves.clear(); selected = -1; reload()
    }

    private fun castlingFor(c: Array<CharArray>, old: String): String {
        var s = ""
        if ('K' in old && c[0][4] == 'K' && c[0][7] == 'R') s += 'K'
        if ('Q' in old && c[0][4] == 'K' && c[0][0] == 'R') s += 'Q'
        if ('k' in old && c[7][4] == 'k' && c[7][7] == 'r') s += 'k'
        if ('q' in old && c[7][4] == 'k' && c[7][0] == 'r') s += 'q'
        return s.ifEmpty { "-" }
    }

    /** Convierte la posición editada en la nueva posición base. */
    private suspend fun rebuild(canon: Array<CharArray>, stm: Char, mark: String?): String? {
        if (!Chess.kingsOk(canon)) return "Cada bando necesita exactamente un rey 👑"
        if (!Chess.plausible(canon)) return "Ese peón no puede estar ahí 🙅"
        var turn = stm
        // el bando que NO mueve no puede tener su rey en jaque: si ocurre, le tiene que tocar al otro
        if (Chess.kingAttacked(canon, white = turn == 'b')) turn = if (turn == 'w') 'b' else 'w'
        if (Chess.kingAttacked(canon, white = turn == 'b')) return "Posición imposible: los dos reyes en jaque 🙅"
        val old = fen.split(" ")
        baseFen = "${Chess.placement(canon)} $turn ${castlingFor(canon, old[2])} - 0 ${old.getOrElse(5) { "1" }}"
        moves.clear()
        reload()
        lastMove = mark
        return null
    }
}
