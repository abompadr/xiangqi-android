package com.xiangqi.app.engine

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class EngineResult(
    val move: String,
    val pv: String,       // full principal variation as space-separated UCI moves
    val scoreCp: Int?,    // centipawn score from Red's perspective, null if mate score
    val mateIn: Int?,     // non-null when score is mate
)

class PikafishEngine(context: Context) {

    companion object {
        init {
            System.loadLibrary("pikafish")
        }
    }

    private val nnuePath: String = run {
        val dest = java.io.File(context.filesDir, "pikafish.nnue")
        if (!dest.exists()) {
            context.assets.open("pikafish.nnue").use { it.copyTo(dest.outputStream()) }
        }
        dest.absolutePath
    }

    private external fun nativeStart(nnuePath: String)
    private external fun nativeSend(cmd: String)
    private external fun nativeReadLine(): String
    private external fun nativeStop()
    private external fun nativeIsAlive(): Boolean

    suspend fun start() = withContext(Dispatchers.IO) {
        nativeStart(nnuePath)
        send("uci")
        waitFor("uciok")
        send("setoption name EvalFile value $nnuePath")
        send("isready")
        waitFor("readyok")
    }

    fun setSkillLevel(level: Int) {
        send("setoption name Skill Level value $level")
    }

    fun setPosition(fen: String, moves: List<String> = emptyList()) {
        val movePart = if (moves.isEmpty()) "" else " moves ${moves.joinToString(" ")}"
        send("position fen $fen$movePart")
    }

    suspend fun getBestMove(timeLimitMs: Int = 2000): String =
        getBestMoveResult(timeLimitMs).move

    suspend fun syncReady() = withContext(Dispatchers.IO) {
        send("isready")
        waitFor("readyok")
    }

    suspend fun getBestMoveResult(timeLimitMs: Int = 2000): EngineResult = withContext(Dispatchers.IO) {
        send("go movetime $timeLimitMs")
        var bestMove = ""
        var lastPv = ""
        var lastScoreCp: Int? = null
        var lastMateIn: Int? = null
        while (true) {
            val line = nativeReadLine()
            if (line.startsWith("ERROR:")) throw RuntimeException(line)
            if (line.startsWith("info") && line.contains("pv")) {
                // Parse score
                val cpMatch  = Regex("score cp (-?\\d+)").find(line)
                val mateMatch = Regex("score mate (-?\\d+)").find(line)
                lastScoreCp = cpMatch?.groupValues?.get(1)?.toIntOrNull()
                lastMateIn  = mateMatch?.groupValues?.get(1)?.toIntOrNull()
                // Parse pv
                val pvIdx = line.indexOf(" pv ")
                if (pvIdx >= 0) lastPv = line.substring(pvIdx + 4).trim()
            }
            if (line.startsWith("bestmove")) {
                val parts = line.split(" ")
                bestMove = if (parts.size >= 2) parts[1] else ""
                break
            }
        }
        EngineResult(move = bestMove, pv = lastPv, scoreCp = lastScoreCp, mateIn = lastMateIn)
    }

    fun stop() {
        try { nativeStop() } catch (_: Exception) {}
    }

    private fun send(cmd: String) {
        if (!nativeIsAlive()) throw RuntimeException("engine_not_alive")
        nativeSend(cmd)
    }

    private fun waitFor(token: String) {
        while (true) {
            val line = nativeReadLine()
            if (line.startsWith("ERROR:")) throw RuntimeException(line)
            if (line.contains(token)) break
        }
    }
}
