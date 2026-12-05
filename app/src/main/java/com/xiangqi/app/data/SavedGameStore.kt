package com.xiangqi.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object SavedGameStore {

    private const val PREFS = "saved_games"
    private const val KEY   = "games_json"

    fun loadAll(ctx: Context): List<SavedGame> {
        val json = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, "[]") ?: "[]"
        return try {
            val arr = JSONArray(json)
            (0 until arr.length()).map { arr.getJSONObject(it).toSavedGame() }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun save(ctx: Context, game: SavedGame) {
        val existing = loadAll(ctx)
        val updated  = listOf(game) + existing
        persist(ctx, updated)
    }

    fun delete(ctx: Context, id: Long) {
        val updated = loadAll(ctx).filter { it.id != id }
        persist(ctx, updated)
    }

    private fun persist(ctx: Context, games: List<SavedGame>) {
        val arr = JSONArray()
        games.forEach { arr.put(it.toJson()) }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, arr.toString()).apply()
    }

    private fun SavedGame.toJson(): JSONObject {
        val movesArr = JSONArray().also { a -> moves.forEach { a.put(it) } }
        val reviewsObj = JSONObject()
        moveReviews.forEach { (k, v) ->
            reviewsObj.put(k.toString(), JSONObject().apply {
                put("playedMove",       v.playedMove)
                put("bestMove",         v.bestMove ?: JSONObject.NULL)
                put("cpLoss",           v.cpLoss)
                put("bestMoveNatural",  v.bestMoveNatural ?: JSONObject.NULL)
                put("scoreAfter",       v.scoreAfter)
                put("isMate",           v.isMate)
            })
        }
        return JSONObject().apply {
            put("id",           id)
            put("moves",        movesArr)
            put("result",       result)
            put("moveCount",    moveCount)
            put("playerWasRed", playerWasRed)
            put("skillLevel",   skillLevel)
            put("savedAt",      savedAt)
            put("moveReviews",  reviewsObj)
        }
    }

    private fun JSONObject.toSavedGame(): SavedGame {
        val movesArr = getJSONArray("moves")
        val moves = (0 until movesArr.length()).map { movesArr.getString(it) }
        val reviewsObj = optJSONObject("moveReviews") ?: JSONObject()
        val reviews = mutableMapOf<Int, SavedMoveReview>()
        reviewsObj.keys().forEach { k ->
            val v = reviewsObj.getJSONObject(k)
            reviews[k.toInt()] = SavedMoveReview(
                playedMove      = v.getString("playedMove"),
                bestMove        = v.optString("bestMove").takeIf { it.isNotEmpty() },
                cpLoss          = v.getInt("cpLoss"),
                bestMoveNatural = v.optString("bestMoveNatural").takeIf { it.isNotEmpty() },
                scoreAfter      = v.getInt("scoreAfter"),
                isMate          = v.getBoolean("isMate"),
            )
        }
        return SavedGame(
            id           = getLong("id"),
            moves        = moves,
            result       = getString("result"),
            moveCount    = getInt("moveCount"),
            playerWasRed = getBoolean("playerWasRed"),
            skillLevel   = getInt("skillLevel"),
            savedAt      = getLong("savedAt"),
            moveReviews  = reviews,
        )
    }
}
