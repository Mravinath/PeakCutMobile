package com.peakcut.mobile

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Contrast
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.effect.TextOverlay
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object FastVideoClipper {

    fun cutFastStreamCopy(
        context: Context,
        sourceUri: Uri,
        startMs: Long,
        endMs: Long,
        outFile: File
    ) {
        val extractor = MediaExtractor()
        extractor.setDataSource(context, sourceUri, null)

        val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val trackIndexMap = HashMap<Int, Int>()
        var maxBufferSize = 1024 * 1024

        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
            if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                extractor.selectTrack(i)
                val dstIdx = muxer.addTrack(format)
                trackIndexMap[i] = dstIdx
                if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                    maxBufferSize = maxOf(maxBufferSize, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                }
            }
        }

        val startUs = startMs * 1000L
        val endUs = endMs * 1000L
        extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

        val buffer = ByteBuffer.allocate(maxBufferSize)
        val bufferInfo = MediaCodec.BufferInfo()
        var firstPtsUs = -1L

        muxer.start()
        try {
            while (true) {
                val trackIdx = extractor.sampleTrackIndex
                if (trackIdx < 0) break

                val sampleTimeUs = extractor.sampleTime
                if (sampleTimeUs > endUs) break

                val sampleSize = extractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break

                val dstTrack = trackIndexMap[trackIdx]
                if (dstTrack != null) {
                    if (firstPtsUs < 0) firstPtsUs = sampleTimeUs
                    bufferInfo.offset = 0
                    bufferInfo.size = sampleSize
                    bufferInfo.presentationTimeUs = (sampleTimeUs - firstPtsUs).coerceAtLeast(0L)
                    bufferInfo.flags = extractor.sampleFlags
                    muxer.writeSampleData(dstTrack, buffer, bufferInfo)
                }
                extractor.advance()
            }
        } finally {
            muxer.stop()
            muxer.release()
            extractor.release()
        }
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    fun cutWithFrameAndEffects(
        context: Context,
        sourceUri: Uri,
        startMs: Long,
        endMs: Long,
        frameMode: FrameMode,
        mirrorFlip: Boolean,
        colorBoost: Boolean,
        muteAudio: Boolean,
        hookText: String,
        outFile: File
    ) {
        val mediaItem = MediaItem.Builder()
            .setUri(sourceUri)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(startMs)
                    .setEndPositionMs(endMs)
                    .build()
            )
            .build()

        val videoEffects = mutableListOf<Effect>()

        val ratio = when (frameMode) {
            FrameMode.VERTICAL_9_16 -> 9f / 16f
            FrameMode.PORTRAIT_4_5 -> 4f / 5f
            FrameMode.SQUARE_1_1 -> 1f
            FrameMode.ORIGINAL_FAST -> 16f / 9f
        }
        videoEffects.add(
            Presentation.createForAspectRatio(
                ratio,
                Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
            )
        )

        if (mirrorFlip) {
            videoEffects.add(
                ScaleAndRotateTransformation.Builder()
                    .setScale(-1f, 1f)
                    .build()
            )
        }

        if (colorBoost) {
            videoEffects.add(Contrast(0.12f))
        }

        if (hookText.isNotBlank()) {
            val spannable = SpannableString(hookText)
            spannable.setSpan(
                ForegroundColorSpan(android.graphics.Color.WHITE),
                0,
                spannable.length,
                0
            )
            val overlays = com.google.common.collect.ImmutableList.of<TextureOverlay>(
                TextOverlay.createStaticTextOverlay(spannable)
            )
            videoEffects.add(OverlayEffect(overlays))
        }

        val editedMediaItem = EditedMediaItem.Builder(mediaItem)
            .setRemoveAudio(muteAudio)
            .setEffects(androidx.media3.transformer.Effects(emptyList(), videoEffects))
            .build()

        val latch = CountDownLatch(1)
        var exportError: Throwable? = null

        Handler(Looper.getMainLooper()).post {
            val transformer = Transformer.Builder(context)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        latch.countDown()
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        exportError = exportException
                        latch.countDown()
                    }
                })
                .build()

            transformer.start(editedMediaItem, outFile.absolutePath)
        }

        latch.await(10, TimeUnit.MINUTES)
        exportError?.let { throw it }
    }

    fun saveToGallery(context: Context, tempFile: File, displayName: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(
                    MediaStore.Video.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_MOVIES + "/PeakCutMobile"
                )
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }

        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Could not create MediaStore entry")

        resolver.openOutputStream(uri)?.use { out ->
            tempFile.inputStream().use { input ->
                input.copyTo(out, bufferSize = 64 * 1024)
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
        return uri
    }
}
