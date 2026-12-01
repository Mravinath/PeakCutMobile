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

class ClipForegroundService : Service() {

    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private var wakeLock: PowerManager.WakeLock? = null

    companion object {
        const val CHANNEL_ID = "peakcut_processing_channel"
        const val NOTIF_ID = 1001
        const val EXTRA_URI = "extra_uri"
        const val EXTRA_NAME = "extra_name"
        const val EXTRA_COUNT = "extra_count"
        const val EXTRA_DURATION = "extra_duration"
        const val EXTRA_VERTICAL = "extra_vertical"
        const val EXTRA_HOOK = "extra_hook"
        const val EXTRA_GEMINI_KEY = "extra_gemini_key"
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PeakCutMobile::ClipLock")
        wakeLock?.acquire(60 * 60 * 1000L) // 1 hour max safety timeout
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val uriStr = intent?.getStringExtra(EXTRA_URI) ?: return START_NOT_STICKY
        val videoUri = Uri.parse(uriStr)
        val movieName = intent.getStringExtra(EXTRA_NAME) ?: "Movie"
        val clipCount = intent.getIntExtra(EXTRA_COUNT, 5)
        val clipDuration = intent.getIntExtra(EXTRA_DURATION, 30)
        val vertical916 = intent.getBooleanExtra(EXTRA_VERTICAL, true)
        val customHook = intent.getStringExtra(EXTRA_HOOK) ?: ""
        val geminiKey = intent.getStringExtra(EXTRA_GEMINI_KEY) ?: ""

        startForeground(NOTIF_ID, buildNotification("Scanning audio peaks...", 0))
        ClipProgressBus.reset()
        ClipProgressBus.update(isRunning = true, progress = 2, statusText = "Scanning audio peaks...")

        scope.launch {
            try {
                val (_, peaks) = AudioPeakDetector.detectPeaks(
                    context = applicationContext,
                    videoUri = videoUri,
                    clipCount = clipCount,
                    clipDurationSec = clipDuration
                ) { scanPct ->
                    val overall = (scanPct * 0.45).toInt()
                    val msg = "Scanning audio peaks: $scanPct%"
                    ClipProgressBus.update(progress = overall, statusText = msg)
                    updateNotification(msg, overall)
                }

                val total = peaks.size.coerceAtLeast(1)
                peaks.forEachIndexed { idx, peak ->
                    val stepMsg = "Creating clip ${idx + 1}/$total..."
                    val basePct = 45 + ((idx * 55) / total)
                    ClipProgressBus.update(progress = basePct, statusText = stepMsg)
                    updateNotification(stepMsg, basePct)

                    val hook = customHook.ifBlank {
                        GeminiHookHelper.generateHookTitle(
                            geminiKey,
                            movieName,
                            idx + 1,
                            peak.startMs / 1000L
                        )
                    }

                    val tempOut = File(cacheDir, "peakcut_temp_${System.currentTimeMillis()}_${idx + 1}.mp4")
                    try {
                        if (vertical916) {
                            FastVideoClipper.cutVertical916(
                                applicationContext,
                                videoUri,
                                peak.startMs,
                                peak.endMs,
                                hook,
                                tempOut
                            )
                        } else {
                            FastVideoClipper.cutFastStreamCopy(
                                applicationContext,
                                videoUri,
                                peak.startMs,
                                peak.endMs,
                                tempOut
                            )
                        }

                        val safeBase = movieName.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(24)
                        val finalName = "${safeBase}_clip_${idx + 1}.mp4"
                        val savedUri = FastVideoClipper.saveToGallery(applicationContext, tempOut, finalName)

                        val label = if (hook.isNotBlank()) "Clip #${idx + 1}: $hook" else "Clip #${idx + 1}"
                        ClipProgressBus.addClip(
                            GeneratedClip(
                                title = label,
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

                ClipProgressBus.update(
                    isRunning = false,
                    progress = 100,
                    statusText = "Done! $total clips saved to Movies/PeakCutMobile"
                )
                updateNotification("Completed! $total clips saved.", 100)
            } catch (e: Exception) {
                ClipProgressBus.update(
                    isRunning = false,
                    statusText = "Error: ${e.message ?: "Processing failed"}",
                    error = e.message
                )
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
