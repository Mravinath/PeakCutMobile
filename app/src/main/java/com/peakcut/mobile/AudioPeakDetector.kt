package com.peakcut.mobile

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlin.math.sqrt

/**
 * Streams ONLY the audio track of a 2-3 GB+ video file in tiny chunks (<20MB RAM)
 * to compute per-second RMS loudness energy and find top non-overlapping peak moments.
 */
object AudioPeakDetector {

    fun detectPeaks(
        context: Context,
        videoUri: Uri,
        clipCount: Int,
        clipDurationSec: Int,
        onProgress: (Int) -> Unit
    ): Pair<Long, List<PeakWindow>> {
        val extractor = MediaExtractor()
        extractor.setDataSource(context, videoUri, null)

        var audioTrackIndex = -1
        var audioFormat: MediaFormat? = null
        var totalDurationUs = 0L

        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
            if (format.containsKey(MediaFormat.KEY_DURATION)) {
                totalDurationUs = maxOf(totalDurationUs, format.getLong(MediaFormat.KEY_DURATION))
            }
            if (mime.startsWith("audio/") && audioTrackIndex == -1) {
                audioTrackIndex = i
                audioFormat = format
            }
        }

        val totalDurationMs = totalDurationUs / 1000L
        if (audioTrackIndex == -1 || audioFormat == null || totalDurationMs <= 0L) {
            extractor.release()
            return totalDurationMs to fallbackEvenWindows(totalDurationMs, clipCount, clipDurationSec)
        }

        extractor.selectTrack(audioTrackIndex)
        val mime = audioFormat.getString(MediaFormat.KEY_MIME)!!
        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(audioFormat, null, null, 0)
        codec.start()

        val totalSeconds = ((totalDurationMs / 1000L).toInt()).coerceAtLeast(1)
        val energySum = DoubleArray(totalSeconds)
        val sampleCounts = LongArray(totalSeconds)

        val bufferInfo = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        var lastReportedPct = -1

        try {
            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(
                                inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputDone = true
                        } else {
                            val pts = extractor.sampleTime
                            codec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                            extractor.advance()

                            if (totalDurationUs > 0) {
                                val pct = ((pts * 100) / totalDurationUs).toInt().coerceIn(0, 99)
                                if (pct != lastReportedPct) {
                                    lastReportedPct = pct
                                    onProgress(pct)
                                }
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000)
                if (outIdx >= 0) {
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true
                    }
                    val outBuf = codec.getOutputBuffer(outIdx)
                    if (outBuf != null && bufferInfo.size > 0) {
                        val sec = (bufferInfo.presentationTimeUs / 1_000_000L)
                            .toInt()
                            .coerceIn(0, totalSeconds - 1)
                        outBuf.position(bufferInfo.offset)
                        outBuf.limit(bufferInfo.offset + bufferInfo.size)

                        var sqSum = 0.0
                        var count = 0L
                        while (outBuf.remaining() >= 2) {
                            val lo = outBuf.get().toInt() and 0xFF
                            val hi = outBuf.get().toInt()
                            val sample = ((hi shl 8) or lo).toDouble()
                            sqSum += sample * sample
                            count++
                        }
                        energySum[sec] += sqSum
                        sampleCounts[sec] += count
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                }
            }
        } finally {
            codec.stop()
            codec.release()
            extractor.release()
        }

        onProgress(100)

        // Compute RMS per second
        val rms = DoubleArray(totalSeconds) { i ->
            if (sampleCounts[i] > 0) sqrt(energySum[i] / sampleCounts[i]) else 0.0
        }

        // Sliding window scoring over clipDurationSec
        val winSec = clipDurationSec.coerceAtMost(totalSeconds)
        val candidates = mutableListOf<Pair<Int, Double>>()
        for (startSec in 0..(totalSeconds - winSec)) {
            var sum = 0.0
            var peak = 0.0
            for (j in startSec until (startSec + winSec)) {
                sum += rms[j]
                if (rms[j] > peak) peak = rms[j]
            }
            val score = (sum / winSec) * 0.6 + peak * 0.4
            candidates.add(startSec to score)
        }

        candidates.sortByDescending { it.second }

        val selected = mutableListOf<PeakWindow>()
        val minGapSec = (winSec * 0.8).toInt().coerceAtLeast(10)

        for ((startSec, score) in candidates) {
            if (selected.size >= clipCount) break
            val overlaps = selected.any { existing ->
                val existingSec = (existing.startMs / 1000L).toInt()
                kotlin.math.abs(existingSec - startSec) < minGapSec
            }
            if (!overlaps) {
                val startMs = startSec * 1000L
                val endMs = ((startSec + winSec) * 1000L).coerceAtMost(totalDurationMs)
                selected.add(
                    PeakWindow(
                        index = selected.size + 1,
                        startMs = startMs,
                        endMs = endMs,
                        score = score
                    )
                )
            }
        }

        if (selected.isEmpty()) {
            return totalDurationMs to fallbackEvenWindows(totalDurationMs, clipCount, clipDurationSec)
        }

        selected.sortBy { it.startMs }
        return totalDurationMs to selected.mapIndexed { idx, w -> w.copy(index = idx + 1) }
    }

    private fun fallbackEvenWindows(
        totalDurationMs: Long,
        clipCount: Int,
        clipDurationSec: Int
    ): List<PeakWindow> {
        if (totalDurationMs <= 0L) return emptyList()
        val durMs = (clipDurationSec * 1000L).coerceAtMost(totalDurationMs)
        val step = ((totalDurationMs - durMs) / clipCount.coerceAtLeast(1)).coerceAtLeast(durMs)
        val list = mutableListOf<PeakWindow>()
        var cur = 0L
        var idx = 1
        while (idx <= clipCount && cur < totalDurationMs) {
            list.add(PeakWindow(idx, cur, (cur + durMs).coerceAtMost(totalDurationMs), 1.0))
            cur += step
            idx++
        }
        return list
    }
}
