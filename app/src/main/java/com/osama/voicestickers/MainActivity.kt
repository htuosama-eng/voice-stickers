package com.osama.voicestickers

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

class MainActivity : AppCompatActivity() {

    private lateinit var etName: EditText
    private lateinit var btnRecord: Button
    private lateinit var tvTimer: TextView
    private lateinit var tvRecState: TextView
    private lateinit var btnPreview: Button
    private lateinit var btnSave: Button
    private lateinit var stickersContainer: LinearLayout
    private lateinit var tvEmpty: TextView
    private lateinit var tvMyStickers: TextView

    private var recorder: MediaRecorder? = null
    private var isRecording = false
    private var recordStartMs = 0L
    private val timerHandler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var currentlyPlaying: MediaPlayer? = null

    // الصوت الجاهز للحفظ (تسجيل جديد أو ملف مختار)
    private var pendingAudioFile: File? = null
    private var pendingDurationMs: Long = 0L

    private val timerRunnable = object : Runnable {
        override fun run() {
            if (!isRecording) return
            val elapsed = System.currentTimeMillis() - recordStartMs
            tvTimer.text = WaveformGenerator.formatDuration(elapsed)
            if (elapsed >= 60_000) {
                stopRecording()
                toast(getString(R.string.max_seconds))
                return
            }
            timerHandler.postDelayed(this, 500)
        }
    }

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startRecording() else toast(getString(R.string.need_mic))
    }

    private val pickAudioLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) onAudioPicked(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etName = findViewById(R.id.etName)
        btnRecord = findViewById(R.id.btnRecord)
        tvTimer = findViewById(R.id.tvTimer)
        tvRecState = findViewById(R.id.tvRecState)
        btnPreview = findViewById(R.id.btnPreview)
        btnSave = findViewById(R.id.btnSave)
        stickersContainer = findViewById(R.id.stickersContainer)
        tvEmpty = findViewById(R.id.tvEmpty)
        tvMyStickers = findViewById(R.id.tvMyStickers)

        ensureTrayIcon()
        btnRecord.setOnClickListener { onRecordClicked() }
        btnPreview.setOnClickListener { previewPending() }
        btnSave.setOnClickListener { savePendingAsSticker() }
        findViewById<Button>(R.id.btnPickAudio).setOnClickListener {
            pickAudioLauncher.launch("audio/*")
        }
        findViewById<Button>(R.id.btnAddToWhatsapp).setOnClickListener { addPackToWhatsapp() }
        refreshList()
    }

    private fun onRecordClicked() {
        if (isRecording) {
            stopRecording()
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startRecording()
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun startRecording() {
        val outFile = File(StickerStore.recordingsDir(this), "tmp_record.m4a")
        try {
            recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(44100)
                setAudioEncodingBitRate(128000)
                setOutputFile(outFile.absolutePath)
                prepare()
                start()
            }
        } catch (_: Exception) {
            toast(getString(R.string.record_failed))
            return
        }
        isRecording = true
        recordStartMs = System.currentTimeMillis()
        pendingAudioFile = null
        btnRecord.background = ContextCompat.getDrawable(this, R.drawable.bg_record)
        btnRecord.text = "⏹"
        tvRecState.text = getString(R.string.recording)
        btnPreview.visibility = View.GONE
        btnSave.visibility = View.GONE
        timerHandler.post(timerRunnable)
    }

    private fun stopRecording() {
        if (!isRecording) return
        isRecording = false
        timerHandler.removeCallbacks(timerRunnable)
        try {
            recorder?.stop()
        } catch (_: Exception) {
        }
        try {
            recorder?.release()
        } catch (_: Exception) {
        }
        recorder = null
        val outFile = File(StickerStore.recordingsDir(this), "tmp_record.m4a")
        if (outFile.exists() && outFile.length() > 0) {
            pendingAudioFile = outFile
            pendingDurationMs = getDurationMs(Uri.fromFile(outFile))
            btnPreview.visibility = View.VISIBLE
            btnSave.visibility = View.VISIBLE
        }
        btnRecord.background = ContextCompat.getDrawable(this, R.drawable.bg_record_idle)
        btnRecord.text = "🎙️"
        tvRecState.text = getString(R.string.record)
    }

    private fun onAudioPicked(uri: Uri) {
        try {
            val outFile = File(StickerStore.recordingsDir(this), "tmp_pick.m4a")
            contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(outFile).use { output -> input.copyTo(output) }
            }
            if (!outFile.exists() || outFile.length() == 0L) return
            pendingAudioFile = outFile
            pendingDurationMs = getDurationMs(Uri.fromFile(outFile))
            btnPreview.visibility = View.VISIBLE
            btnSave.visibility = View.VISIBLE
            toast(getString(R.string.preview))
        } catch (_: Exception) {
            toast(getString(R.string.record_failed))
        }
    }

    private fun previewPending() {
        val f = pendingAudioFile ?: return
        playAudio(Uri.fromFile(f))
    }

    private fun savePendingAsSticker() {
        val audio = pendingAudioFile ?: run {
            toast(getString(R.string.need_audio))
            return
        }
        val name = etName.text.toString().trim()
        if (name.isEmpty()) {
            toast(getString(R.string.need_name))
            return
        }
        if (StickerStore.load(this).size >= StickerStore.MAX_STICKERS) {
            toast(getString(R.string.pack_full))
            return
        }
        val id = System.currentTimeMillis().toString()
        val audioName = "rec_$id.m4a"
        val webpName = "sticker_$id.webp"
        try {
            FileInputStream(audio).use { input ->
                FileOutputStream(File(StickerStore.recordingsDir(this), audioName)).use { output ->
                    input.copyTo(output)
                }
            }
        } catch (_: Exception) {
            toast(getString(R.string.record_failed))
            return
        }
        val duration = if (pendingDurationMs > 0) pendingDurationMs
        else getDurationMs(Uri.fromFile(File(StickerStore.recordingsDir(this), audioName)))
        val amplitudes = WaveformGenerator.decodeAmplitudes(
            this, Uri.fromFile(File(StickerStore.recordingsDir(this), audioName))
        )
        val stickerBmp = WaveformGenerator.drawSticker(
            amplitudes, WaveformGenerator.formatDuration(duration)
        )
        val webpFile = File(StickerStore.stickersDir(this), webpName)
        if (!WaveformGenerator.saveWebp(stickerBmp, webpFile)) {
            toast(getString(R.string.record_failed))
            return
        }
        StickerStore.add(
            this,
            StickerStore.VoiceSticker(id, name, audioName, webpName, duration, System.currentTimeMillis())
        )
        pendingAudioFile = null
        etName.text.clear()
        btnPreview.visibility = View.GONE
        btnSave.visibility = View.GONE
        tvTimer.text = "0:00"
        ensureTrayIcon()
        refreshList()
        toast(getString(R.string.saved))
    }

    private fun addPackToWhatsapp() {
        val count = StickerStore.load(this).size
        if (count < StickerStore.MIN_STICKERS) {
            toast(getString(R.string.need_three))
            return
        }
        ensureTrayIcon()
        val intent = Intent("com.whatsapp.intent.action.ENABLE_STICKER_PACK").apply {
            putExtra("sticker_pack_id", StickerContentProvider.PACK_ID)
            putExtra("sticker_pack_authority", StickerContentProvider.AUTHORITY)
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            toast(getString(R.string.no_whatsapp))
        }
    }

    private fun refreshList() {
        stickersContainer.removeAllViews()
        val items = StickerStore.load(this)
        tvEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        tvMyStickers.text = getString(R.string.my_stickers) + " (${items.size}/30)"
        val inflater = LayoutInflater.from(this)
        for (entry in items) {
            val row = inflater.inflate(R.layout.row_sticker, stickersContainer, false)
            val thumb = row.findViewById<ImageView>(R.id.ivThumb)
            val webp = File(StickerStore.stickersDir(this), entry.webpFile)
            if (webp.exists()) thumb.setImageURI(Uri.fromFile(webp))
            row.findViewById<TextView>(R.id.tvRowName).text = entry.name
            row.findViewById<TextView>(R.id.tvRowDuration).text =
                WaveformGenerator.formatDuration(entry.durationMs)
            val audioUri = Uri.fromFile(File(StickerStore.recordingsDir(this), entry.audioFile))
            row.findViewById<Button>(R.id.btnRowPlay).setOnClickListener { playAudio(audioUri) }
            row.findViewById<Button>(R.id.btnRowShare).setOnClickListener { shareAudio(entry) }
            row.findViewById<Button>(R.id.btnRowDelete).setOnClickListener {
                stopPlayback()
                StickerStore.delete(this, entry)
                refreshList()
                toast(getString(R.string.deleted))
            }
            stickersContainer.addView(row)
        }
    }

    private fun playAudio(uri: Uri) {
        stopPlayback()
        try {
            currentlyPlaying = MediaPlayer().apply {
                setDataSource(this@MainActivity, uri)
                prepare()
                start()
                setOnCompletionListener { stopPlayback() }
            }
        } catch (_: Exception) {
            toast(getString(R.string.record_failed))
        }
    }

    private fun stopPlayback() {
        try {
            currentlyPlaying?.stop()
        } catch (_: Exception) {
        }
        try {
            currentlyPlaying?.release()
        } catch (_: Exception) {
        }
        currentlyPlaying = null
    }

    private fun shareAudio(entry: StickerStore.VoiceSticker) {
        val file = File(StickerStore.recordingsDir(this), entry.audioFile)
        if (!file.exists()) return
        val uri = FileProvider.getUriForFile(
            this, "${packageName}.fileprovider", file
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "audio/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, getString(R.string.share_title)))
    }

    private fun getDurationMs(uri: Uri): Long {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(this, uri)
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
            0L
        } finally {
            try {
                mmr.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun ensureTrayIcon() {
        val tray = File(StickerStore.stickersDir(this), StickerContentProvider.TRAY_ICON_FILE)
        if (!tray.exists()) {
            WaveformGenerator.saveWebp(WaveformGenerator.drawTrayIcon(), tray, 90)
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        super.onDestroy()
        timerHandler.removeCallbacks(timerRunnable)
        try {
            recorder?.release()
        } catch (_: Exception) {
        }
        stopPlayback()
        player?.release()
    }
}
