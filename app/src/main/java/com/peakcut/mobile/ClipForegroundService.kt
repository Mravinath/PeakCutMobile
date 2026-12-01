package com.peakcut.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class ClipForegroundService : Service() {

    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private var wakeLock: PowerManager.WakeLock? = null
    private val cancelled = AtomicBoolean(false)

    companion object {
        const val CHANNEL_ID = "peakcut_processing_channel"
        const val NOTIF_ID = 1001
        const val ACTION_STOP = "com.peakcut.mobile.ACTION_STOP"
        const val EXTRA_URI = "extra_uri"
        const val EXTRA_NAME = "extra_name"
        const val EXTRA_COUNT = "extra_count"
        const val EXTRA_DURATION = "extra_duration"
        const val EXTRA_FRAME_MODE = "extra_frame_mode"
        const val EXTRA_MIRROR = "extra_mirror"
        const val EXTRA_COLOR_BOOST = "extra_color_boost"
        const val EXTRA_MUTE_AUDIO = "extra_mute_audio"
        const val EXTRA_HOOK = "extra_hook"
        const val EXTRA_GEMINI_KEY = "extra_gemini_key"
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PeakCutMobile::ClipLock")
        wakeLock?.acquire(60 * 60 * 1000L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            cancelled.set(true)
            ClipProgressBus.update(isRunning = false, statusText = "Stopped by user")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val uriStr = intent?.getStringExtra(EXTRA_URI) ?: return START_NOT_STICKY
        cancelled.set(false)

        val videoUri = Uri.parse(uriStr)
        val movieName = intent.getStringExtra(EXTRA_NAME) ?: "Movie"
        val clipCount = intent.getIntExtra(EXTRA_COUNT, 5).coerceIn(1, 25)
        val clipDuration = intent.getIntExtra(EXTRA_DURATION, 30).coerceIn(5, 180)
        val frameName = intent.getStringExtra(EXTRA_FRAME_MODE) ?: FrameMode.VERTICAL_9_16.name
        val frameMode = FrameMode.valueOf(frameName)
        val mirrorFlip = intent.getBooleanExtra(EXTRA_MIRROR, false)
        val colorBoost = intent.getBooleanExtra(EXTRA_COLOR_BOOST, true)
        val muteAudio = intent.getBooleanExtra(EXTRA_MUTE_AUDIO, false)
        val customHook = intent.getStringExtra(EXTRA_HOOK) ?: ""
        val geminiKey = intent.getStringExtra(EXTRA_GEMINI_KEY) ?: ""

        startForeground(NOTIF_ID, buildNotification("Fast-scanning audio peaks...", 0))
        ClipProgressBus.reset()
        ClipProgressBus.update(isRunning = true, progress = 2, statusText = "Fast-scanning audio peaks...")

        scope.launch {
            try {
                val (_, peaks) = AudioPeakDetector.detectPeaks(
                    context = applicationContext,
                    videoUri = videoUri,
                    clipCount = clipCount,
                    clipDurationSec = clipDuration,
                    isCancelled = { cancelled.get() }
                ) { scanPct ->
                    val overall = (scanPct * 0.35).toInt()
                    val msg = "Fast-scanning peaks: $scanPct%"
                    ClipProgressBus.update(progress = overall, statusText = msg)
                    updateNotification(msg, overall)
                }

                if (cancelled.get()) return@launch

                val total = peaks.size.coerceAtLeast(1)
                peaks.forEachIndexed { idx, peak ->
                    if (cancelled.get()) return@launch

                    val stepMsg = "Creating clip ${idx + 1}/$total..."
                    val basePct = 35 + ((idx * 65) / total)
                    ClipProgressBus.update(progress = basePct, statusText = stepMsg)
                    updateNotification(stepMsg, basePct)

                    val meta = GeminiHookHelper.generateClipMetadata(
                        geminiKey,
                        movieName,
                        idx + 1,
                        peak.startMs / 1000L
                    )
                    val hookForOverlay = customHook.ifBlank { meta.hookTitle }

                    val tempOut = File(cacheDir, "peakcut_temp_${System.currentTimeMillis()}_${idx + 1}.mp4")
                    try {
                        if (frameMode == FrameMode.ORIGINAL_FAST && !mirrorFlip && !colorBoost && !muteAudio && customHook.isBlank()) {
                            FastVideoClipper.cutFastStreamCopy(
                                applicationContext,
                                videoUri,
                                peak.startMs,
                                peak.endMs,
                                tempOut
                            )
                        } else {
                            FastVideoClipper.cutWithFrameAndEffects(
                                context = applicationContext,
                                sourceUri = videoUri,
                                startMs = peak.startMs,
                                endMs = peak.endMs,
                                frameMode = frameMode,
                                mirrorFlip = mirrorFlip,
                                colorBoost = colorBoost,
                                muteAudio = muteAudio,
                                hookText = hookForOverlay,
                                outFile = tempOut
                            )
                        }

                        if (cancelled.get()) return@launch

                        val safeBase = movieName.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(24)
                        val finalName = "${safeBase}_clip_${idx + 1}.mp4"
                        val savedUri = FastVideoClipper.saveToGallery(applicationContext, tempOut, finalName)

                        ClipProgressBus.addClip(
                            GeneratedClip(
                                title = "Clip #${idx + 1}: $hookForOverlay",
                                description = meta.description,
                                hashtags = meta.hashtags,
                                startMs = peak.startMs,
                                endMs = peak.endMs,
                                uri = savedUri,
                                fileName = finalName
                            )
                        )
                    } finally {
                        tempOut.delete()
                    }
                }

                if (!cancelled.get()) {
                    ClipProgressBus.update(
                        isRunning = false,
                        progress = 100,
                        statusText = "Done! $total clips saved to Movies/PeakCutMobile"
                    )
                    updateNotification("Completed! $total clips saved.", 100)
                }
            } catch (e: Exception) {
                if (!cancelled.get()) {
                    ClipProgressBus.update(
                        isRunning = false,
                        statusText = "Error: ${e.message ?: "Processing failed"}",
                        error = e.message
                    )
                }
            } finally {
                stopForeground(STOP_FOREGROUND_DETACH)
                stopSelf()
            }
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        if (wakeLock?.isHeld == true) {
            wakeLock?.release()
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "PeakCut Clipping",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String, progress: Int): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("PeakCut Mobile")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setProgress(100, progress, false)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String, progress: Int) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text, progress))
    }
}
