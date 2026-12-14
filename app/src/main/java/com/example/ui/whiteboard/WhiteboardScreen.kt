package com.example.ui.whiteboard

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.tools.WhiteboardContent
import com.example.tools.WhiteboardManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val BoardBg = Color(0xFF07060A)
private val BoardCardBg = Color(0xFF130F1C)
private val BoardGold = Color(0xFFFFB300)
private val BoardAmber = Color(0xFFFFD54F)
private val BoardCyan = Color(0xFF00E5FF)

private data class SketchStroke(
    val color: Color,
    val points: List<Offset>
)

/**
 * Rafel Study Whiteboard Screen:
 * - Structured step-by-step explanation cards populated by Rafel (Voice/Chat/Manual)
 * - Interactive freehand sketch canvas with Gold/Cyan/White pen swatches, Undo & Clear
 * - Zero-permission MediaStore PNG export ("Save Image to Gallery") into Pictures/Rafel
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WhiteboardScreen(
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val content by WhiteboardManager.contentFlow.collectAsState()

    var strokes by remember { mutableStateOf<List<SketchStroke>>(emptyList()) }
    var activePoints by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var selectedPenColor by remember { mutableStateOf(BoardAmber) }
    var showEditTopicDialog by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = BoardBg,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Study Whiteboard",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp
                        )
                        Text(
                            text = content.title,
                            color = BoardAmber.copy(alpha = 0.85f),
                            fontSize = 11.5.sp,
                            maxLines = 1
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.testTag("whiteboard_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = Color.White
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { showEditTopicDialog = true },
                        modifier = Modifier.testTag("whiteboard_edit_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.EditNote,
                            contentDescription = "Edit Study Notes",
                            tint = BoardAmber
                        )
                    }
                    IconButton(
                        onClick = {
                            if (isSaving) return@IconButton
                            isSaving = true
                            scope.launch {
                                val savedPath = saveWhiteboardPngToGallery(context, content, strokes)
                                isSaving = false
                                if (savedPath != null) {
                                    Toast.makeText(context, "Saved to Gallery: $savedPath", Toast.LENGTH_LONG).show()
                                } else {
                                    Toast.makeText(context, "Could not save whiteboard image.", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        modifier = Modifier.testTag("whiteboard_save_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.SaveAlt,
                            contentDescription = "Save Image to Gallery",
                            tint = BoardGold
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = BoardBg)
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
                .testTag("whiteboard_screen"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Spacer(modifier = Modifier.height(2.dp))
                // Header Topic & Formula Highlight Card
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, BoardGold.copy(alpha = 0.35f), RoundedCornerShape(16.dp)),
                    colors = CardDefaults.cardColors(containerColor = BoardCardBg),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = content.topic.uppercase(),
                            color = BoardGold,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.2.sp
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = content.title,
                            color = Color.White,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold
                        )
                        if (content.summaryFormula.isNotBlank()) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Surface(
                                color = BoardGold.copy(alpha = 0.14f),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, BoardGold.copy(alpha = 0.4f))
                            ) {
                                Text(
                                    text = content.summaryFormula,
                                    color = BoardAmber,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Structured Step Cards
            items(content.steps, key = { "${it.stepNumber}_${it.heading}" }) { step ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(14.dp)),
                    colors = CardDefaults.cardColors(containerColor = BoardCardBg),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(BoardGold.copy(alpha = 0.18f))
                                .border(1.dp, BoardGold.copy(alpha = 0.5f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "${step.stepNumber}",
                                color = BoardAmber,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = step.heading,
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.5.sp
                            )
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = step.detail,
                                color = Color.White.copy(alpha = 0.80f),
                                fontSize = 13.sp,
                                lineHeight = 18.sp
                            )
                            if (step.highlight.isNotBlank()) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Surface(
                                    color = BoardCyan.copy(alpha = 0.12f),
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Text(
                                        text = step.highlight,
                                        color = BoardCyan,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Interactive Freehand Sketch Pad
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, BoardGold.copy(alpha = 0.3f), RoundedCornerShape(16.dp)),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF0B0812)),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "SKETCH & ANNOTATE",
                                color = BoardGold,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                listOf(BoardAmber, BoardCyan, Color.White).forEach { swatch ->
                                    Box(
                                        modifier = Modifier
                                            .size(24.dp)
                                            .clip(CircleShape)
                                            .background(swatch)
                                            .border(
                                                width = if (selectedPenColor == swatch) 2.5.dp else 1.dp,
                                                color = if (selectedPenColor == swatch) Color.White else Color.White.copy(alpha = 0.25f),
                                                shape = CircleShape
                                            )
                                            .clickable { selectedPenColor = swatch }
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        if (strokes.isNotEmpty()) strokes = strokes.dropLast(1)
                                    },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.Undo,
                                        contentDescription = "Undo Stroke",
                                        tint = Color.White.copy(alpha = 0.8f),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        strokes = emptyList()
                                        activePoints = emptyList()
                                    },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.DeleteSweep,
                                        contentDescription = "Clear Canvas",
                                        tint = Color(0xFFFF8A80),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(220.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFF06040A))
                                .border(1.dp, BoardGold.copy(alpha = 0.22f), RoundedCornerShape(12.dp))
                                .pointerInput(selectedPenColor) {
                                    detectDragGestures(
                                        onDragStart = { start ->
                                            activePoints = listOf(start)
                                        },
                                        onDrag = { change, _ ->
                                            change.consume()
                                            activePoints = activePoints + change.position
                                        },
                                        onDragEnd = {
                                            if (activePoints.size >= 2) {
                                                strokes = strokes + SketchStroke(selectedPenColor, activePoints)
                                            }
                                            activePoints = emptyList()
                                        },
                                        onDragCancel = {
                                            activePoints = emptyList()
                                        }
                                    )
                                }
                        ) {
                            // Subtle gold grid
                            val gridStep = 28.dp.toPx()
                            var x = gridStep
                            while (x < size.width) {
                                drawLine(
                                    color = BoardGold.copy(alpha = 0.08f),
                                    start = Offset(x, 0f),
                                    end = Offset(x, size.height),
                                    strokeWidth = 1f
                                )
                                x += gridStep
                            }
                            var y = gridStep
                            while (y < size.height) {
                                drawLine(
                                    color = BoardGold.copy(alpha = 0.08f),
                                    start = Offset(0f, y),
                                    end = Offset(size.width, y),
                                    strokeWidth = 1f
                                )
                                y += gridStep
                            }

                            fun drawStroke(points: List<Offset>, color: Color) {
                                if (points.size < 2) return
                                val path = Path().apply {
                                    moveTo(points.first().x, points.first().y)
                                    for (i in 1 until points.size) {
                                        lineTo(points[i].x, points[i].y)
                                    }
                                }
                                drawPath(
                                    path = path,
                                    color = color,
                                    style = Stroke(
                                        width = 5f,
                                        cap = StrokeCap.Round,
                                        join = StrokeJoin.Round
                                    )
                                )
                            }

                            strokes.forEach { drawStroke(it.points, it.color) }
                            if (activePoints.size >= 2) {
                                drawStroke(activePoints, selectedPenColor)
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Button(
                            onClick = {
                                if (isSaving) return@Button
                                isSaving = true
                                scope.launch {
                                    val savedPath = saveWhiteboardPngToGallery(context, content, strokes)
                                    isSaving = false
                                    if (savedPath != null) {
                                        Toast.makeText(context, "Saved Image to Gallery ($savedPath)", Toast.LENGTH_LONG).show()
                                    } else {
                                        Toast.makeText(context, "Could not export whiteboard PNG.", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            enabled = !isSaving,
                            colors = ButtonDefaults.buttonColors(containerColor = BoardGold, contentColor = Color.Black),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("whiteboard_save_gallery_button")
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (isSaving) "Saving PNG..." else "Save Image to Gallery",
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp
                            )
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(20.dp)) }
        }
    }

    if (showEditTopicDialog) {
        var topicText by remember { mutableStateOf(content.title) }
        var notesText by remember {
            mutableStateOf(content.steps.joinToString("\n") { "${it.heading}: ${it.detail}" })
        }
        var formulaText by remember { mutableStateOf(content.summaryFormula) }

        AlertDialog(
            onDismissRequest = { showEditTopicDialog = false },
            containerColor = BoardCardBg,
            shape = RoundedCornerShape(20.dp),
            title = { Text("Update Study Sheet", color = Color.White, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = topicText,
                        onValueChange = { topicText = it },
                        label = { Text("Topic Title", color = BoardAmber) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = BoardGold,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.25f),
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = formulaText,
                        onValueChange = { formulaText = it },
                        label = { Text("Key Formula / Summary (Optional)", color = BoardAmber) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = BoardGold,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.25f),
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = notesText,
                        onValueChange = { notesText = it },
                        label = { Text("Steps (one per line)", color = BoardAmber) },
                        minLines = 4,
                        maxLines = 6,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = BoardGold,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.25f),
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        WhiteboardManager.updateFromRawExplanation(topicText, notesText, formulaText)
                        showEditTopicDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BoardGold, contentColor = Color.Black)
                ) {
                    Text("Apply", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showEditTopicDialog = false }) {
                    Text("Cancel", color = Color.White.copy(alpha = 0.7f))
                }
            }
        )
    }
}

/**
 * Renders the structured Whiteboard steps + freehand sketch into a crisp 1080x1600 PNG
 * and inserts it into MediaStore Pictures/Rafel without requiring legacy storage permissions.
 */
private suspend fun saveWhiteboardPngToGallery(
    context: Context,
    content: WhiteboardContent,
    strokes: List<SketchStroke>
): String? = withContext(Dispatchers.IO) {
    try {
        val width = 1080
        val height = 1600
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        canvas.drawColor(android.graphics.Color.parseColor("#07060A"))

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.parseColor("#FFD54F")
            textSize = 48f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.parseColor("#FFB300")
            textSize = 26f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val headingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = 32f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.parseColor("#D8D2E5")
            textSize = 26f
        }
        val cardBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.parseColor("#130F1C")
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.parseColor("#55FFB300")
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }

        var y = 90f
        canvas.drawText("RAFEL STUDY WHITEBOARD", 56f, y, subtitlePaint)
        y += 56f
        canvas.drawText(content.title.take(36), 56f, y, titlePaint)
        y += 34f
        if (content.summaryFormula.isNotBlank()) {
            y += 14f
            canvas.drawText(content.summaryFormula.take(54), 56f, y, subtitlePaint)
            y += 30f
        }

        content.steps.take(6).forEach { step ->
            val top = y + 12f
            val bottom = top + 125f
            canvas.drawRoundRect(48f, top, width - 48f, bottom, 20f, 20f, cardBgPaint)
            canvas.drawRoundRect(48f, top, width - 48f, bottom, 20f, 20f, borderPaint)
            canvas.drawText("${step.stepNumber}. ${step.heading.take(44)}", 72f, top + 46f, headingPaint)
            canvas.drawText(step.detail.take(68), 72f, top + 90f, bodyPaint)
            y = bottom + 12f
        }

        // Render sketch strokes in bottom area
        val sketchTop = (y + 24f).coerceAtMost(height - 340f)
        canvas.drawRoundRect(48f, sketchTop, width - 48f, height - 48f, 20f, 20f, cardBgPaint)
        canvas.drawRoundRect(48f, sketchTop, width - 48f, height - 48f, 20f, 20f, borderPaint)

        strokes.forEach { stroke ->
            if (stroke.points.size >= 2) {
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = stroke.color.toArgb()
                    style = Paint.Style.STROKE
                    strokeWidth = 6f
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                }
                val path = android.graphics.Path()
                path.moveTo(64f + stroke.points.first().x, sketchTop + 16f + stroke.points.first().y)
                for (i in 1 until stroke.points.size) {
                    path.lineTo(64f + stroke.points[i].x, sketchTop + 16f + stroke.points[i].y)
                }
                canvas.drawPath(path, p)
            }
        }

        val filename = "Rafel_Whiteboard_${System.currentTimeMillis()}.png"
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, filename)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Rafel")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }

        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return@withContext null

        resolver.openOutputStream(uri)?.use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
        bitmap.recycle()
        "Pictures/Rafel/$filename"
    } catch (_: Exception) {
        null
    }
}
