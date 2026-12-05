package com.xiangqi.app.data

data class SavedMoveReview(
    val playedMove: String,
    val bestMove: String?,
    val cpLoss: Int,
    val bestMoveNatural: String?,
    val scoreAfter: Int,
    val isMate: Boolean,
)

data class SavedGame(
    val id: Long,
    val moves: List<String>,
    val result: String,
    val moveCount: Int,
    val playerWasRed: Boolean,
    val skillLevel: Int,
    val savedAt: Long,
    val moveReviews: Map<Int, SavedMoveReview> = emptyMap(),
)
