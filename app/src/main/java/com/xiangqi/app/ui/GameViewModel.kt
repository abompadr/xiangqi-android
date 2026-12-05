package com.xiangqi.app.ui

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.xiangqi.app.data.Profile
import com.xiangqi.app.data.SavedGame
import com.xiangqi.app.data.SavedGameStore
import com.xiangqi.app.data.SavedMoveReview
import com.xiangqi.app.engine.OpeningBook
import com.xiangqi.app.engine.PikafishEngine
import com.xiangqi.app.engine.XiangqiBoard
import com.xiangqi.app.engine.XqSquare
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class GameStatus { PLAYING, RED_WIN, BLACK_WIN, DRAW, ENGINE_ERROR }

data class AnimatingMove(val from: XqSquare, val to: XqSquare, val piece: Int)

data class MoveReview(
    val moveIndex: Int,
    val playedMove: String,
    val bestMove: String?,       // null if the player's move was best
    val cpLoss: Int,             // 0 if no loss
    val bestMoveNatural: String?, // null if no suggestion
    val scoreAfter: Int,         // position eval after the move, from Red's POV (centipawns)
    val isMate: Boolean,         // true when scoreAfter represents a mate score
)

data class GameState(
    val board: XiangqiBoard = XiangqiBoard(),
    val selected: XqSquare? = null,
    val redTimeMs: Long = 0,
    val blackTimeMs: Long = 0,
    val status: GameStatus = GameStatus.PLAYING,
    val engineThinking: Boolean = false,
    val lastMove: Pair<XqSquare, XqSquare>? = null,
    val errorMessage: String = "",
    val replayMode: Boolean = false,
    val replayIndex: Int = 0,
    val completedMoveHistory: List<String> = emptyList(),
    val openingName: String? = null,
    val playerIsRed: Boolean = true,
    val useWesternPieces: Boolean = false,
    val animatingMove: AnimatingMove? = null,
    // keyed by 1-based replayIndex of the player move
    val moveComments: Map<Int, MoveReview> = emptyMap(),
    val reviewInProgress: Boolean = false,
)

class GameViewModel(app: Application) : AndroidViewModel(app) {

    private val engine = PikafishEngine(app)
    private val _state = MutableStateFlow(GameState())
    val state: StateFlow<GameState> = _state

    init { OpeningBook.load(app) }

    // Single-threaded dispatcher: serializes all engine UCI I/O so live moves
    // and background analysis never interleave commands.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val engineDispatcher = Dispatchers.IO.limitedParallelism(1)

    private var timerJob: Job? = null
    private var bgAnalysisJob: Job? = null
    private var skillLevel: Int = 10
    private var playerIsRed: Boolean = true
    private var useWesternPieces: Boolean = false
    private var engineReady = false
    private var profileName: String = ""
    private var computerTimeMinutes: Int = 5
    private var playerTimeMinutes: Int = 0
    // Accumulates analysis results produced during the game; merged into state
    // incrementally so reviewGame() only needs to fill the gap.
    private val partialComments = mutableMapOf<Int, MoveReview>()

    private val exceptionHandler = CoroutineExceptionHandler { _, t ->
        _state.value = _state.value.copy(
            engineThinking = false,
            reviewInProgress = false,
            status = GameStatus.ENGINE_ERROR,
            errorMessage = "${t.javaClass.simpleName}: ${t.message}"
        )
    }

    fun startGame(p: Profile) {
        skillLevel = p.skillLevel
        playerIsRed = p.playAsRed
        useWesternPieces = p.useWesternPieces
        profileName = p.name
        computerTimeMinutes = p.computerTimeMinutes
        playerTimeMinutes = p.playerTimeMinutes
        val computerTimeMs = if (p.computerTimeMinutes == 0) Long.MAX_VALUE / 2
                             else p.computerTimeMinutes * 60_000L
        val playerTimeMs   = if (p.playerTimeMinutes == 0) Long.MAX_VALUE / 2
                             else p.playerTimeMinutes * 60_000L
        val redTimeMs   = if (p.playAsRed) playerTimeMs   else computerTimeMs
        val blackTimeMs = if (p.playAsRed) computerTimeMs else playerTimeMs
        val board = XiangqiBoard()
        bgAnalysisJob?.cancel()
        bgAnalysisJob = null
        partialComments.clear()
        _state.value = GameState(
            board = board,
            redTimeMs = redTimeMs,
            blackTimeMs = blackTimeMs,
            playerIsRed = p.playAsRed,
            useWesternPieces = p.useWesternPieces,
        )
        startTimer()
        viewModelScope.launch(exceptionHandler) {
            withContext(engineDispatcher) {
                engine.start()
                engine.setSkillLevel(skillLevel)
                engine.setPosition(XiangqiBoard.START_FEN)
            }
            engineReady = true
            if (board.redToMove != playerIsRed) engineMove()
        }
    }

    fun onSquareTapped(sq: XqSquare) {
        val s = _state.value
        if (s.status != GameStatus.PLAYING) return
        if (s.replayMode) return
        if (s.engineThinking) return
        if (s.board.redToMove != playerIsRed) return   // not player's turn

        val piece = s.board.get(sq)
        val isOwnPiece = if (playerIsRed) piece > 0 else piece < 0

        if (s.selected == null) {
            if (isOwnPiece) _state.value = s.copy(selected = sq)
        } else {
            when {
                s.selected == sq -> _state.value = s.copy(selected = null)
                isOwnPiece       -> _state.value = s.copy(selected = sq)
                else             -> {
                    val legal = s.board.legalMovesFrom(s.selected)
                    if (sq in legal) applyPlayerMove(s.selected, sq)
                    else if (piece < 0) _state.value = s.copy(selected = null)
                }
            }
        }
    }

    private fun applyPlayerMove(from: XqSquare, to: XqSquare) {
        val s = _state.value
        val uci = "${from}${to}"
        s.board.applyUci(uci)
        _state.value = s.copy(selected = null, lastMove = from to to,
            openingName = OpeningBook.lookup(s.board))
        checkGameOver()
        if (_state.value.status == GameStatus.PLAYING) {
            viewModelScope.launch(exceptionHandler) { engineMove() }
        }
    }

    private suspend fun engineMove() {
        if (!engineReady) return
        // Cancel any background analysis — it will restart after this move.
        bgAnalysisJob?.cancel()
        bgAnalysisJob = null
        _state.value = _state.value.copy(engineThinking = true)
        delay(600)
        val s = _state.value
        val result = withContext(engineDispatcher) {
            try {
                engine.setPosition(XiangqiBoard.START_FEN, s.board.moveHistory)
                val timeLimitMs = when {
                    skillLevel < 0   -> 50
                    skillLevel <= 3  -> 200
                    skillLevel <= 7  -> 500
                    skillLevel <= 12 -> 1000
                    skillLevel <= 17 -> 2000
                    else             -> 3000
                }
                engine.getBestMoveResult(timeLimitMs)
            } catch (t: Throwable) {
                null
            }
        }

        if (result == null) {
            _state.value = _state.value.copy(
                engineThinking = false,
                status = GameStatus.ENGINE_ERROR,
                errorMessage = "Engine error"
            )
            return
        }

        val uci = result.move
        if (uci.isEmpty() || uci == "(none)") {
            _state.value = _state.value.copy(
                engineThinking = false,
                status = GameStatus.RED_WIN
            )
            timerJob?.cancel()
            return
        }

        try {
            val from = XqSquare.fromAlg(uci.substring(0, 2))
            val to   = XqSquare.fromAlg(uci.substring(2, 4))
            val piece = _state.value.board.get(from)
            _state.value.board.applyUci(uci)
            _state.value = _state.value.copy(
                engineThinking = false,
                lastMove = from to to,
                openingName = OpeningBook.lookup(_state.value.board),
                animatingMove = AnimatingMove(from, to, piece),
            )
            checkGameOver()
            // After the engine replies and the game is still running, analyze the
            // player move that just completed (second-to-last in history) in the
            // background while waiting for the human's next move.
            if (_state.value.status == GameStatus.PLAYING) {
                launchBackgroundAnalysis()
            }
        } catch (t: Throwable) {
            _state.value = _state.value.copy(
                engineThinking = false,
                status = GameStatus.ENGINE_ERROR,
                errorMessage = "applyUci($uci): ${t.javaClass.simpleName}: ${t.message}"
            )
        }
    }

    // Analyzes the most-recently-completed player move (history[size-2]) in the
    // background using the idle time while waiting for the human's next input.
    private fun launchBackgroundAnalysis() {
        val history = _state.value.board.moveHistory.toList()
        // Player move is at history[size-2]; engine reply is at history[size-1].
        val playerMoveIndex = history.size - 2
        if (playerMoveIndex < 0) return
        val isPlayerMove = if (playerIsRed) playerMoveIndex % 2 == 0
                           else             playerMoveIndex % 2 == 1
        if (!isPlayerMove) return
        // Skip if already analyzed.
        val replayIdx = playerMoveIndex + 1
        if (partialComments.containsKey(replayIdx)) return

        bgAnalysisJob = viewModelScope.launch(exceptionHandler) {
            val review = analyzeSingleMove(history, playerMoveIndex, playerIsRed)
            if (review != null && isActive) {
                partialComments[replayIdx] = review
                Log.d("BgAnalysis", "pre-analyzed replayIdx=$replayIdx cpLoss=${review.cpLoss}")
            }
        }
    }

    private fun checkGameOver() {
        val s = _state.value
        // Check if either General has been captured
        var redGeneral = false; var blackGeneral = false
        for (r in 0..9) for (f in 0..8) {
            val p = s.board.get(r, f)
            if (p == com.xiangqi.app.engine.Piece.GENERAL) redGeneral = true
            if (p == -com.xiangqi.app.engine.Piece.GENERAL) blackGeneral = true
        }
        // Snapshot history when the game ends so startReplay() always has it
        val history = s.board.moveHistory.toList()
        when {
            !blackGeneral -> { _state.value = s.copy(status = GameStatus.RED_WIN,   completedMoveHistory = history); timerJob?.cancel(); return }
            !redGeneral   -> { _state.value = s.copy(status = GameStatus.BLACK_WIN, completedMoveHistory = history); timerJob?.cancel(); return }
        }
        // Checkmate: current side to move has no legal moves
        if (!s.board.hasAnyLegalMove()) {
            val winner = if (s.board.redToMove) GameStatus.BLACK_WIN else GameStatus.RED_WIN
            _state.value = s.copy(status = winner, completedMoveHistory = history)
            timerJob?.cancel()
        }
    }

    private fun startTimer() {
        timerJob?.cancel()
        timerJob = viewModelScope.launch {
            while (true) {
                delay(100)
                val s = _state.value
                if (s.status != GameStatus.PLAYING) break
                if (s.board.redToMove) {
                    val newTime = s.redTimeMs - 100
                    if (newTime <= 0) {
                        _state.value = s.copy(redTimeMs = 0, status = GameStatus.BLACK_WIN,
                            completedMoveHistory = s.board.moveHistory.toList())
                        break
                    }
                    _state.value = s.copy(redTimeMs = newTime)
                } else {
                    val newTime = s.blackTimeMs - 100
                    if (newTime <= 0) {
                        _state.value = s.copy(blackTimeMs = 0, status = GameStatus.RED_WIN,
                            completedMoveHistory = s.board.moveHistory.toList())
                        break
                    }
                    _state.value = s.copy(blackTimeMs = newTime)
                }
            }
        }
    }

    fun reviewGame() {
        val s = _state.value
        if (s.reviewInProgress) return
        bgAnalysisJob?.cancel()
        bgAnalysisJob = null
        val history = s.completedMoveHistory
        Log.d("ReviewGame", "reviewGame() called, history size=${history.size}, playerIsRed=$playerIsRed, preAnalyzed=${partialComments.size}")
        if (history.isEmpty()) {
            startReplayWithComments(emptyMap())
            return
        }
        _state.value = s.copy(reviewInProgress = true)
        viewModelScope.launch(exceptionHandler) {
            val comments = analyzePlayerMoves(history, playerIsRed)
            Log.d("ReviewGame", "analysis done, comments=${comments.size}: $comments")
            startReplayWithComments(comments)
        }
    }

    private suspend fun analyzePlayerMoves(history: List<String>, isRed: Boolean): Map<Int, MoveReview> {
        return withContext(engineDispatcher) {
            // Merge in any results already gathered during the game.
            val comments = mutableMapOf<Int, MoveReview>()
            comments.putAll(partialComments)

            engine.syncReady()
            engine.setSkillLevel(20)

            for (i in history.indices) {
                val isPlayerMove = if (isRed) i % 2 == 0 else i % 2 == 1
                if (!isPlayerMove) continue
                val replayIdx = i + 1
                // Skip moves already analyzed in the background.
                if (comments.containsKey(replayIdx)) continue

                val review = analyzeSingleMoveInner(history, i, isRed)
                if (review != null) comments[replayIdx] = review
            }

            engine.setSkillLevel(skillLevel)
            comments
        }
    }

    // Analyzes a single player move at history[moveIndex] for background use.
    // Sets skill 20, runs two evals, restores game skill. Returns null on error.
    private suspend fun analyzeSingleMove(history: List<String>, moveIndex: Int, isRed: Boolean): MoveReview? {
        return withContext(engineDispatcher) {
            engine.syncReady()
            engine.setSkillLevel(20)
            val result = analyzeSingleMoveInner(history, moveIndex, isRed)
            engine.setSkillLevel(skillLevel)
            result
        }
    }

    // Runs two engine evals for history[i]. Must be called inside engineDispatcher
    // with skill level already set to 20.
    private fun analyzeSingleMoveInner(history: List<String>, i: Int, isRed: Boolean): MoveReview? {
        engine.setPosition(XiangqiBoard.START_FEN, history.take(i))
        val evalBefore = try {
            engine.getBestMoveResult(2000)
        } catch (t: Throwable) {
            Log.e("ReviewGame", "evalBefore failed at i=$i", t)
            return null
        }

        val bestMove = evalBefore.move
        Log.d("ReviewGame", "i=$i playerMove=${history[i]} bestMove=$bestMove scoreCp=${evalBefore.scoreCp} mateIn=${evalBefore.mateIn}")
        if (bestMove.isEmpty() || bestMove == "(none)") return null
        val playerMove = history[i]

        engine.setPosition(XiangqiBoard.START_FEN, history.take(i + 1))
        val evalAfter = try {
            engine.getBestMoveResult(2000)
        } catch (t: Throwable) {
            Log.e("ReviewGame", "evalAfter failed at i=$i", t)
            return null
        }

        val scoreBefore = evalBefore.mateIn?.let { if (it > 0) 10000 else -10000 }
            ?: evalBefore.scoreCp ?: return null
        // evalAfter is from the opponent's POV (side to move flipped), so negate it.
        val scoreAfterRaw = evalAfter.mateIn?.let { if (it > 0) 10000 else -10000 }
            ?: evalAfter.scoreCp ?: return null
        val scoreAfter = -scoreAfterRaw
        val isMate = evalAfter.mateIn != null

        val cpLoss = if (isRed) scoreBefore - scoreAfter else scoreAfter - scoreBefore
        Log.d("ReviewGame", "  scoreBefore=$scoreBefore scoreAfter=$scoreAfter cpLoss=$cpLoss (isRed=$isRed)")

        val isBadMove = cpLoss >= 100 && playerMove != bestMove
        if (isBadMove) {
            Log.d("ReviewGame", "  -> BAD MOVE at replayIdx=${i + 1}, best=$bestMove natural=${toNaturalUci(bestMove)}")
        }
        return MoveReview(
            moveIndex = i,
            playedMove = playerMove,
            bestMove = if (isBadMove) bestMove else null,
            cpLoss = if (isBadMove) cpLoss else 0,
            bestMoveNatural = if (isBadMove) toNaturalUci(bestMove) else null,
            scoreAfter = scoreAfter,
            isMate = isMate,
        )
    }

    private fun startReplayWithComments(comments: Map<Int, MoveReview>) {
        val history = _state.value.completedMoveHistory
        val board = XiangqiBoard()
        _state.value = _state.value.copy(
            replayMode = true,
            replayIndex = 0,
            completedMoveHistory = history,
            board = board,
            lastMove = null,
            selected = null,
            moveComments = comments,
            reviewInProgress = false,
        )
    }

    // Pikafish ranks 0–9 where 0 = Red's back rank.
    // Natural Xiangqi notation uses ranks 1–10 where 1 = Red's back rank.
    private fun toNaturalUci(uci: String): String {
        if (uci.length < 4) return uci
        val fromFile = uci[0]
        val fromRank = uci[1].digitToIntOrNull() ?: return uci
        val toFile   = uci[2]
        val toRank   = uci[3].digitToIntOrNull() ?: return uci
        return "${fromFile}${fromRank + 1}${toFile}${toRank + 1}"
    }

    fun onAnimationDone() {
        _state.value = _state.value.copy(animatingMove = null)
    }

    fun playAgain() {
        val reversedProfile = com.xiangqi.app.data.Profile(
            skillLevel          = skillLevel,
            computerTimeMinutes = computerTimeMinutes,
            playerTimeMinutes   = playerTimeMinutes,
            playAsRed           = !playerIsRed,
            useWesternPieces    = useWesternPieces
        )
        startGame(reversedProfile)
    }

    fun takeBack() {
        val s = _state.value
        if (s.status != GameStatus.PLAYING) return
        if (s.engineThinking) return
        // Need at least 2 moves: the player's move and the engine's reply
        if (s.board.moveHistory.size < 2) return
        bgAnalysisJob?.cancel()
        bgAnalysisJob = null
        val history = s.board.moveHistory.dropLast(2)
        // Remove any pre-analyzed results for moves being taken back.
        val removedIdx = history.size + 1  // 1-based replayIdx of the undone player move
        partialComments.remove(removedIdx)
        val board = XiangqiBoard()
        history.forEach { board.applyUci(it) }
        val lastMove = if (history.size >= 2)
            XqSquare.fromAlg(history[history.size - 2].substring(0, 2)) to
            XqSquare.fromAlg(history[history.size - 2].substring(2, 4))
        else null
        _state.value = s.copy(board = board, selected = null, lastMove = lastMove)
        viewModelScope.launch(exceptionHandler) {
            withContext(engineDispatcher) {
                engine.setPosition(XiangqiBoard.START_FEN, board.moveHistory)
            }
        }
    }

    fun saveGame(ctx: android.content.Context) {
        val s = _state.value
        val history = s.board.moveHistory.toList()
        val result = when (s.status) {
            GameStatus.RED_WIN   -> "Red wins"
            GameStatus.BLACK_WIN -> "Black wins"
            else                 -> "Draw"
        }
        val reviews = s.moveComments.mapValues { (_, v) ->
            SavedMoveReview(
                playedMove      = v.playedMove,
                bestMove        = v.bestMove,
                cpLoss          = v.cpLoss,
                bestMoveNatural = v.bestMoveNatural,
                scoreAfter      = v.scoreAfter,
                isMate          = v.isMate,
            )
        }
        val now = System.currentTimeMillis()
        val game = SavedGame(
            id           = now,
            moves        = history,
            result       = result,
            moveCount    = history.size,
            playerWasRed = playerIsRed,
            skillLevel   = skillLevel,
            savedAt      = now,
            moveReviews  = reviews,
        )
        SavedGameStore.save(ctx, game)
    }

    fun resign() {
        val history = _state.value.board.moveHistory.toList()
        _state.value = _state.value.copy(
            status = GameStatus.BLACK_WIN,
            completedMoveHistory = history,
        )
        timerJob?.cancel()
    }

    fun startReplay() {
        val history = _state.value.completedMoveHistory
        val board = XiangqiBoard()
        _state.value = _state.value.copy(
            replayMode = true,
            replayIndex = 0,
            completedMoveHistory = history,
            board = board,
            lastMove = null,
            selected = null,
            moveComments = emptyMap(),
        )
    }

    fun replayNext() {
        val s = _state.value
        if (!s.replayMode || s.replayIndex >= s.completedMoveHistory.size) return
        val uci = s.completedMoveHistory[s.replayIndex]
        s.board.applyUci(uci)
        val from = XqSquare.fromAlg(uci.substring(0, 2))
        val to   = XqSquare.fromAlg(uci.substring(2, 4))
        _state.value = s.copy(replayIndex = s.replayIndex + 1, lastMove = from to to)
    }

    fun replayPrev() {
        val s = _state.value
        if (!s.replayMode || s.replayIndex <= 0) return
        val newIndex = s.replayIndex - 1
        val history = s.completedMoveHistory.take(newIndex)
        val board = XiangqiBoard()
        history.forEach { board.applyUci(it) }
        val lastMove = if (newIndex > 0) {
            val prev = s.completedMoveHistory[newIndex - 1]
            XqSquare.fromAlg(prev.substring(0, 2)) to XqSquare.fromAlg(prev.substring(2, 4))
        } else null
        _state.value = s.copy(board = board, replayIndex = newIndex, lastMove = lastMove)
    }

    override fun onCleared() {
        super.onCleared()
        timerJob?.cancel()
        engine.stop()
    }
}
