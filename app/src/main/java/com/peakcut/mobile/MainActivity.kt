package com.peakcut.mobile

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.LayoutInflater
import android.view.View
import android.widget.ArrayAdapter
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.peakcut.mobile.databinding.ActivityMainBinding
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var selectedUri: Uri? = null
    private var selectedName: String = "Movie"

    private val frameModes = FrameMode.entries.toList()

    private val pickVideoLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
                selectedUri = uri
                updateFileInfo(uri)
            }
        }

    private val requestPermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupSpinners()
        restorePrefs()
        requestNeededPermissions()

        binding.btnPickVideo.setOnClickListener {
            pickVideoLauncher.launch(arrayOf("video/*"))
        }

        binding.btnStart.setOnClickListener {
            val uri = selectedUri
            if (uri == null) {
                Toast.makeText(this, "Pehle ek movie file select karein", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val count = binding.etClipCount.text?.toString()?.toIntOrNull()?.coerceIn(1, 25) ?: 5
            val duration = binding.etClipDuration.text?.toString()?.toIntOrNull()?.coerceIn(5, 180) ?: 30
            val frameMode = frameModes[binding.spinnerFrameMode.selectedItemPosition]

            val prefs = getSharedPreferences("peakcut_prefs", MODE_PRIVATE)
            val key = binding.etGeminiKey.text?.toString()?.trim().orEmpty()
            prefs.edit().putString("gemini_key", key).apply()

            val intent = Intent(this, ClipForegroundService::class.java).apply {
                putExtra(ClipForegroundService.EXTRA_URI, uri.toString())
                putExtra(ClipForegroundService.EXTRA_NAME, selectedName)
                putExtra(ClipForegroundService.EXTRA_COUNT, count)
                putExtra(ClipForegroundService.EXTRA_DURATION, duration)
                putExtra(ClipForegroundService.EXTRA_FRAME_MODE, frameMode.name)
                putExtra(ClipForegroundService.EXTRA_MIRROR, binding.switchMirror.isChecked)
                putExtra(ClipForegroundService.EXTRA_COLOR_BOOST, binding.switchColorBoost.isChecked)
                putExtra(ClipForegroundService.EXTRA_MUTE_AUDIO, binding.switchMuteAudio.isChecked)
                putExtra(ClipForegroundService.EXTRA_HOOK, binding.etHookText.text?.toString()?.trim().orEmpty())
                putExtra(ClipForegroundService.EXTRA_GEMINI_KEY, key)
            }
            ContextCompat.startForegroundService(this, intent)
        }

        binding.btnStop.setOnClickListener {
            val stopIntent = Intent(this, ClipForegroundService::class.java).apply {
                action = ClipForegroundService.ACTION_STOP
            }
            startService(stopIntent)
        }

        lifecycleScope.launch {
            ClipProgressBus.state.collect { st ->
                binding.cardProgress.visibility =
                    if (st.isRunning || st.progress > 0 || st.error != null) View.VISIBLE else View.GONE
                binding.progressBar.progress = st.progress
                binding.tvProgressStatus.text = st.statusText
                binding.btnStart.isEnabled = !st.isRunning
                binding.btnStop.visibility = if (st.isRunning) View.VISIBLE else View.GONE

                renderClips(st.clips)
            }
        }
    }

    private fun setupSpinners() {
        val frameAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            frameModes.map { it.label }
        )
        binding.spinnerFrameMode.adapter = frameAdapter
        binding.spinnerFrameMode.setSelection(0)
    }

    private fun restorePrefs() {
        val prefs = getSharedPreferences("peakcut_prefs", MODE_PRIVATE)
        binding.etGeminiKey.setText(prefs.getString("gemini_key", ""))
    }

    private fun updateFileInfo(uri: Uri) {
        var name = "Selected Video"
        var sizeBytes = 0L
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) name = cursor.getString(nameIdx)
                if (sizeIdx >= 0) sizeBytes = cursor.getLong(sizeIdx)
            }
        }
        selectedName = name
        val sizeGb = sizeBytes / (1024.0 * 1024.0 * 1024.0)
        val sizeText = if (sizeGb >= 1.0) {
            String.format(Locale.US, "%.2f GB", sizeGb)
        } else {
            String.format(Locale.US, "%.1f MB", sizeBytes / (1024.0 * 1024.0))
        }
        binding.tvSelectedFile.text = name
        binding.tvFileMeta.text = "Size: $sizeText • Ready for 15x Fast-Scan (0s upload)"
    }

    private fun renderClips(clips: List<GeneratedClip>) {
        if (clips.isEmpty()) {
            binding.tvClipsHeader.visibility = View.GONE
            binding.clipsContainer.removeAllViews()
            return
        }
        binding.tvClipsHeader.visibility = View.VISIBLE
        binding.clipsContainer.removeAllViews()

        val inflater = LayoutInflater.from(this)
        clips.forEach { clip ->
            val card = inflater.inflate(R.layout.item_clip, binding.clipsContainer, false)
            card.findViewById<TextView>(R.id.tvClipTitle).text = clip.title
            card.findViewById<TextView>(R.id.tvClipInfo).text =
                "${formatTime(clip.startMs)} - ${formatTime(clip.endMs)} • ${clip.fileName}"
            card.findViewById<TextView>(R.id.tvClipDesc).text = clip.description
            card.findViewById<TextView>(R.id.tvClipTags).text = clip.hashtags

            card.findViewById<MaterialButton>(R.id.btnCopyMeta).setOnClickListener {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val text = "${clip.title}\n\n${clip.description}\n\n${clip.hashtags}"
                clipboard.setPrimaryClip(ClipData.newPlainText("Clip Caption", text))
                Toast.makeText(this, "Description & #Tags copied!", Toast.LENGTH_SHORT).show()
            }

            card.findViewById<MaterialButton>(R.id.btnPlayClip).setOnClickListener {
                val playIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(clip.uri, "video/mp4")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(playIntent, "Play Clip"))
            }

            card.findViewById<MaterialButton>(R.id.btnShareClip).setOnClickListener {
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "video/mp4"
                    putExtra(Intent.EXTRA_STREAM, clip.uri)
                    putExtra(Intent.EXTRA_TEXT, "${clip.description}\n\n${clip.hashtags}")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(shareIntent, "Share Clip"))
            }

            binding.clipsContainer.addView(card)
        }
    }

    private fun formatTime(ms: Long): String {
        val totalSec = ms / 1000L
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%02d:%02d", m, s)
    }

    private fun requestNeededPermissions() {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_VIDEO)
                != PackageManager.PERMISSION_GRANTED
            ) perms.add(Manifest.permission.READ_MEDIA_VIDEO)

            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED
            ) perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        if (perms.isNotEmpty()) {
            requestPermLauncher.launch(perms.toTypedArray())
        }
    }
}
