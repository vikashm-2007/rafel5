package com.example.tools

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class WhiteboardStep(
    val stepNumber: Int,
    val heading: String,
    val detail: String,
    val highlight: String = ""
)

data class WhiteboardContent(
    val title: String = "Rafel Study Whiteboard",
    val topic: String = "Ready for visual step-by-step notes",
    val steps: List<WhiteboardStep> = listOf(
        WhiteboardStep(
            stepNumber = 1,
            heading = "Ask Rafel to explain any topic",
            detail = "Say 'Whiteboard par Pythagoras theorem samjhao' or tap any chat explanation to visualize it here.",
            highlight = "a² + b² = c²"
        ),
        WhiteboardStep(
            stepNumber = 2,
            heading = "Sketch & Annotate",
            detail = "Draw diagrams or underline key formulas directly on the gold-grid canvas.",
            highlight = "Freehand + Step Cards"
        ),
        WhiteboardStep(
            stepNumber = 3,
            heading = "Save to Gallery",
            detail = "Export your visual study sheet as a crisp PNG directly into Pictures/Rafel.",
            highlight = "1-Tap PNG Export"
        )
    ),
    val summaryFormula: String = "",
    val updatedAt: Long = System.currentTimeMillis()
)

object WhiteboardManager {
    private val _content = MutableStateFlow(WhiteboardContent())
    val contentFlow: StateFlow<WhiteboardContent> = _content.asStateFlow()

    fun updateFromRawExplanation(topic: String, explanation: String, formula: String = "") {
        val cleanTopic = topic.trim().ifBlank { "Study Notes" }
        val lines = explanation
            .split(Regex("\\r?\\n"))
            .map { it.trim().removePrefix("-").removePrefix("*").removePrefix("•").trim() }
            .filter { it.isNotBlank() }

        val steps = if (lines.isEmpty()) {
            listOf(
                WhiteboardStep(
                    stepNumber = 1,
                    heading = cleanTopic,
                    detail = explanation.trim().ifBlank { "No details provided yet." },
                    highlight = formula.trim()
                )
            )
        } else {
            lines.take(8).mapIndexed { idx, line ->
                val colonIdx = line.indexOf(':')
                if (colonIdx in 3..45) {
                    WhiteboardStep(
                        stepNumber = idx + 1,
                        heading = line.substring(0, colonIdx).trim(),
                        detail = line.substring(colonIdx + 1).trim()
                    )
                } else {
                    WhiteboardStep(
                        stepNumber = idx + 1,
                        heading = "Step ${idx + 1}",
                        detail = line
                    )
                }
            }
        }

        _content.value = WhiteboardContent(
            title = cleanTopic,
            topic = "Visual Study Sheet",
            steps = steps,
            summaryFormula = formula.trim(),
            updatedAt = System.currentTimeMillis()
        )
    }

    fun setStructuredContent(content: WhiteboardContent) {
        _content.value = content.copy(updatedAt = System.currentTimeMillis())
    }
}
