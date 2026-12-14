package com.example.ui.components

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.tools.MusicVibe
import com.example.tools.MusicVibesManager
import com.example.voice.VoiceConfig

private val SheetBg = Color(0xFF0E0A16)
private val VibeCardBg = Color(0xFF171222)
private val VibeGold = Color(0xFFFFB300)
private val VibeAmber = Color(0xFFFFD54F)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MusicVibesSheet(
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val vibesManager = remember { MusicVibesManager(context) }
    val preferredApp = remember { VoiceConfig.getPreferredMusicApp(context) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = SheetBg,
        dragHandle = { BottomSheetDefaults.DragHandle(color = VibeGold.copy(alpha = 0.55f)) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 8.dp)
                .testTag("music_vibes_sheet")
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "MUSIC VIBES",
                        color = VibeGold,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.5.sp
                    )
                    Text(
                        text = "Pick a mood • Launches via $preferredApp",
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 12.5.sp
                    )
                }
                Icon(
                    imageVector = Icons.Default.MusicNote,
                    contentDescription = null,
                    tint = VibeAmber,
                    modifier = Modifier.size(24.dp)
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
            ) {
                items(MusicVibe.entries, key = { it.id }) { vibe ->
                    Surface(
                        onClick = {
                            val res = vibesManager.playVibe(vibe.id)
                            Toast.makeText(
                                context,
                                res.removePrefix("SUCCESS: ").take(90),
                                Toast.LENGTH_SHORT
                            ).show()
                            onDismiss()
                        },
                        color = VibeCardBg,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, VibeGold.copy(alpha = 0.28f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 78.dp)
                            .testTag("music_vibe_${vibe.id}")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(VibeGold.copy(alpha = 0.16f))
                                    .border(1.dp, VibeGold.copy(alpha = 0.4f), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = vibeIcon(vibe),
                                    contentDescription = vibe.displayName,
                                    tint = VibeAmber,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = vibe.displayName,
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = vibe.subtitle,
                                    color = Color.White.copy(alpha = 0.60f),
                                    fontSize = 10.5.sp,
                                    lineHeight = 13.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

private fun vibeIcon(vibe: MusicVibe): ImageVector = when (vibe) {
    MusicVibe.CHILL -> Icons.Default.NightlightRound
    MusicVibe.GYM -> Icons.Default.FitnessCenter
    MusicVibe.PARTY -> Icons.Default.Celebration
    MusicVibe.ROMANTIC -> Icons.Default.Favorite
    MusicVibe.SAD -> Icons.Default.Cloud
    MusicVibe.STUDY_BEATS -> Icons.Default.MenuBook
    MusicVibe.FAVOURITE -> Icons.Default.Star
}
