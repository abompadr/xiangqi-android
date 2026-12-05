package com.xiangqi.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xiangqi.app.data.SavedGame
import com.xiangqi.app.engine.XiangqiBoard
import com.xiangqi.app.engine.XqSquare

private val BG   = Color(0xFF1A1A2E)
private val GOLD = Color(0xFFE8B84B)

@Composable
fun SavedGameReplayScreen(
    game: SavedGame,
    onBack: () -> Unit,
) {
    val totalMoves = game.moves.size
    var stepIndex by remember(game) { mutableIntStateOf(0) }

    val board = remember(game, stepIndex) {
        XiangqiBoard().also { b ->
            for (i in 0 until stepIndex) b.applyUci(game.moves[i])
        }
    }

    val lastMove: Pair<XqSquare, XqSquare>? = if (stepIndex > 0) {
        val uci = game.moves[stepIndex - 1]
        XqSquare.fromAlg(uci.substring(0, 2)) to XqSquare.fromAlg(uci.substring(2, 4))
    } else null

    // Retrieve analysis for the current move index (1-based, same convention as GameViewModel)
    val review = game.moveReviews[stepIndex]

    val flipped = !game.playerWasRed

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BG)
            .statusBarsPadding()
            .navigationBarsPadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onBack) { Text("← Back", color = Color(0xFF8888AA)) }
            Spacer(Modifier.weight(1f))
            Text("Saved Game", color = GOLD, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
        }

        // Result pill
        val resultColor = when {
            game.result.startsWith("Red")   -> Color(0xFF6B1A1A)
            game.result.startsWith("Black") -> Color(0xFF1A1A1A)
            else                            -> Color(0xFF2A3A2A)
        }
        Box(
            modifier = Modifier
                .background(resultColor, RoundedCornerShape(8.dp))
                .padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
            Text(
                text = if (stepIndex == totalMoves) game.result
                       else "Move $stepIndex / $totalMoves",
                color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp,
            )
        }
        Spacer(Modifier.height(4.dp))

        // Board
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(4.dp),
            contentAlignment = Alignment.Center,
        ) {
            val boardAspect = 9f / 10f
            val availW = maxWidth.value
            val availH = maxHeight.value
            val boardW: Dp
            val boardH: Dp
            if (availW / availH < boardAspect) {
                boardW = maxWidth
                boardH = (availW / boardAspect).dp
            } else {
                boardH = maxHeight
                boardW = (availH * boardAspect).dp
            }
            val padH = boardW / 16
            val padV = boardH / 18

            val boardState = GameState(board = board, lastMove = lastMove)
            XiangqiBoardViewPublic(
                state    = boardState,
                flipped  = flipped,
                modifier = Modifier.size(boardW + padH * 2, boardH + padV * 2),
                onSquare = {},
            )
        }

        // Analysis bar (only when analysis is available for this move)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
                .padding(horizontal = 12.dp, vertical = 2.dp),
        ) {
            if (review != null) {
                val evalText = when {
                    review.isMate && review.scoreAfter >= 10000  -> "Mate for Red"
                    review.isMate && review.scoreAfter <= -10000 -> "Mate for Black"
                    else -> {
                        val pawns = kotlin.math.abs(review.scoreAfter) / 100.0
                        val side  = if (review.scoreAfter >= 0) "Red" else "Black"
                        "Eval: +%.1f %s".format(pawns, side)
                    }
                }
                val suggestionText = review.bestMoveNatural?.let { best ->
                    val lossStr = "%.1f".format(review.cpLoss / 100.0)
                    "  · Better: $best (−${lossStr})"
                } ?: ""
                val hasSuggestion = review.bestMoveNatural != null
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            if (hasSuggestion) Color(0xFF3A2010) else Color(0xFF1E2A1E),
                            RoundedCornerShape(8.dp)
                        )
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = evalText + suggestionText,
                        color = if (hasSuggestion) GOLD else Color(0xFF88CC88),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }

        // Navigation controls
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = { stepIndex = 0 }, enabled = stepIndex > 0) {
                Text("|◀ Start", color = if (stepIndex > 0) Color(0xFF8888AA) else Color(0xFF444466))
            }
            TextButton(onClick = { if (stepIndex > 0) stepIndex-- }, enabled = stepIndex > 0) {
                Text("◀ Prev", color = if (stepIndex > 0) Color(0xFF4A90D9) else Color(0xFF444466))
            }
            TextButton(onClick = { if (stepIndex < totalMoves) stepIndex++ }, enabled = stepIndex < totalMoves) {
                Text("Next ▶", color = if (stepIndex < totalMoves) GOLD else Color(0xFF444466))
            }
            TextButton(onClick = { stepIndex = totalMoves }, enabled = stepIndex < totalMoves) {
                Text("End ▶|", color = if (stepIndex < totalMoves) Color(0xFF8888AA) else Color(0xFF444466))
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}
