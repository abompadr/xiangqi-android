package com.xiangqi.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xiangqi.app.data.SavedGame
import com.xiangqi.app.data.SavedGameStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val BG   = Color(0xFF1A1A2E)
private val CARD = Color(0xFF252540)
private val GOLD = Color(0xFFE8B84B)

@Composable
fun SavedGamesScreen(
    onGame: (SavedGame) -> Unit,
    onBack: () -> Unit,
) {
    val ctx = LocalContext.current
    var games by remember { mutableStateOf(SavedGameStore.loadAll(ctx)) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BG)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onBack) { Text("← Back", color = Color(0xFF8888AA)) }
            Spacer(Modifier.weight(1f))
            Text("Saved Games", color = GOLD, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Spacer(Modifier.weight(1f))
        }

        if (games.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No saved games yet", color = Color(0xFF8888AA), fontSize = 16.sp)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(games, key = { it.id }) { game ->
                    SavedGameCard(
                        game = game,
                        onClick = { onGame(game) },
                        onDelete = {
                            SavedGameStore.delete(ctx, game.id)
                            games = SavedGameStore.loadAll(ctx)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun SavedGameCard(game: SavedGame, onClick: () -> Unit, onDelete: () -> Unit) {
    val resultColor = when {
        game.result.startsWith("Red")   -> Color(0xFFCC2222)
        game.result.startsWith("Black") -> Color(0xFF666688)
        else                            -> Color(0xFF4A7A4A)
    }
    val dateStr = remember(game.savedAt) {
        SimpleDateFormat("MMM d yyyy", Locale.US).format(Date(game.savedAt))
    }
    val analysed = game.moveReviews.isNotEmpty()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(CARD, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .background(resultColor, RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            Text(game.result, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "${game.moveCount} moves · $dateStr",
                color = Color.White,
                fontSize = 14.sp,
            )
            if (analysed) {
                Text("Analysed", color = GOLD, fontSize = 11.sp)
            }
        }
        IconButton(onClick = onDelete) {
            Text("🗑", fontSize = 18.sp)
        }
    }
}
