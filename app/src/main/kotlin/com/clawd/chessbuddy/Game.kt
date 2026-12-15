package com.clawd.chessbuddy

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Partida en curso. Stockfish valida las jugadas; aquí solo se lleva la selección y la lista de jugadas. */
class Game(private val engine: StockfishEngine) {
    companion object { const val START_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1" }

    val moves = ArrayList<String>()
    var fen = START_FEN
        private set
    var legal: Set<String> = emptySet()
        private set
    var selected = -1                         // casilla seleccionada: columna + 8 * fila
    var lastMove: String? = null
        private set
    private val lock = Mutex()

    val placement: String get() = fen.substringBefore(" ")
    val sideToMove: Char get() = fen.split(" ")[1][0]

    private fun name(sq: Int) = "${'a' + sq % 8}${'1' + sq / 8}"
    private fun idx(n: String) = (n[0] - 'a') + 8 * (n[1] - '1')

    suspend fun refresh() = lock.withLock { reload() }
    private suspend fun reload() {
        val s = engine.state(moves)
        fen = s.first; legal = s.second
        lastMove = moves.lastOrNull()
    }

    fun targetsFor(sq: Int): Set<Int> = legal.filter { it.startsWith(name(sq)) }.map { idx(it.substring(2, 4)) }.toSet()

    /** Toque en una casilla. Devuelve true si se jugó una jugada. */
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
        moves += chosen
        reload()
        true
    }

    suspend fun undo() = lock.withLock {
        if (moves.isNotEmpty()) moves.removeAt(moves.lastIndex)
        selected = -1; reload()
    }

    suspend fun reset() = lock.withLock {
        moves.clear(); selected = -1; reload()
    }
}
