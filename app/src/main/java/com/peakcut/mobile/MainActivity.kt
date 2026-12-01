package com.peakcut.mobile

import android.Manifest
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

    private val clipCounts = listOf(3, 5, 8, 10)
    private val clipDurations = listOf(15, 30, 45, 60)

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

            val prefs = getSharedPreferences("peakcut_prefs", MODE_PRIVATE)
            val key = binding.etGeminiKey.text?.toString()?.trim().orEmpty()
            prefs.edit().putString("gemini_key", key).apply()

            val intent = Intent(this, ClipForegroundService::class.java).apply {
                putExtra(ClipForegroundService.EXTRA_URI, uri.toString())
                putExtra(ClipForegroundService.EXTRA_NAME, selectedName)
                putExtra(ClipForegroundService.EXTRA_COUNT, clipCounts[binding.spinnerClipCount.selectedItemPosition])
                putExtra(ClipForegroundService.EXTRA_DURATION, clipDurations[binding.spinnerClipDuration.selectedItemPosition])
                putExtra(ClipForegroundService.EXTRA_VERTICAL, binding.switchVertical916.isChecked)
                putExtra(ClipForegroundService.EXTRA_HOOK, binding.etHookText.text?.toString()?.trim().orEmpty())
                putExtra(ClipForegroundService.EXTRA_GEMINI_KEY, key)
            }
            ContextCompat.startForegroundService(this, intent)
        }

        lifecycleScope.launch {
            ClipProgressBus.state.collect { st ->
                binding.cardProgress.visibility =
                    if (st.isRunning || st.progress > 0 || st.error != null) View.VISIBLE else View.GONE
                binding.progressBar.progress = st.progress
                binding.tvProgressStatus.text = st.statusText
                binding.btnStart.isEnabled = !st.isRunning

                renderClips(st.clips)
            }
        }
    }

    private fun setupSpinners() {
        val countAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            clipCounts.map { "$it Clips" }
        )
        binding.spinnerClipCount.adapter = countAdapter
        binding.spinnerClipCount.setSelection(1) // default 5

        val durAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            clipDurations.map { "$it sec" }
        )
        binding.spinnerClipDuration.adapter = durAdapter
        binding.spinnerClipDuration.setSelection(1) // default 30s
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
        binding.tvFileMeta.text = "Size: $sizeText • Ready for 0-sec local scan"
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
