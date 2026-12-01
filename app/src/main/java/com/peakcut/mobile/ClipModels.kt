package com.peakcut.mobile

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class FrameMode(val label: String) {
    VERTICAL_9_16("9:16 Vertical (Reels / Shorts)"),
    PORTRAIT_4_5("4:5 Portrait (Instagram Feed)"),
    SQUARE_1_1("1:1 Square"),
    ORIGINAL_FAST("Original Frame (Ultra-Fast 2-4s Copy)")
}

data class PeakWindow(
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val score: Double
)

data class GeneratedClip(
    val title: String,
    val description: String,
    val hashtags: String,
    val startMs: Long,
    val endMs: Long,
    val uri: Uri,
    val fileName: String
)

data class ProcessingState(
    val isRunning: Boolean = false,
    val progress: Int = 0,
    val statusText: String = "Idle",
    val clips: List<GeneratedClip> = emptyList(),
    val error: String? = null
)

object ClipProgressBus {
    private val _state = MutableStateFlow(ProcessingState())
    val state = _state.asStateFlow()

    fun update(
        isRunning: Boolean? = null,
        progress: Int? = null,
        statusText: String? = null,
        clips: List<GeneratedClip>? = null,
        error: String? = null
    ) {
        val current = _state.value
        _state.value = current.copy(
            isRunning = isRunning ?: current.isRunning,
            progress = progress ?: current.progress,
            statusText = statusText ?: current.statusText,
            clips = clips ?: current.clips,
            error = error
        )
    }

    fun addClip(clip: GeneratedClip) {
        val current = _state.value
        _state.value = current.copy(clips = current.clips + clip)
    }

    fun reset() {
        _state.value = ProcessingState()
    }
}
