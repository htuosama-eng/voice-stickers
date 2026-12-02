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
import android.widget.SeekBar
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

    // الفيديو الجاهز لتحويل لقطة منه إلى ملصق
    private var pendingVideoUri: Uri? = null
    private var pendingVideoDurationMs: Long = 0L
    private lateinit var ivVideoPreview: ImageView
    private lateinit var sbVideoTime: SeekBar
    private lateinit var tvVideoTime: TextView
    private lateinit var etVideoName: EditText
    private lateinit var btnSaveVideo: Button
    private lateinit var btnSaveVideoAnim: Button
    private lateinit var tvVideoStatus: TextView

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

    private val pickVideoLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) onVideoPicked(uri)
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
        ivVideoPreview = findViewById(R.id.ivVideoPreview)
        sbVideoTime = findViewById(R.id.sbVideoTime)
        tvVideoTime = findViewById(R.id.tvVideoTime)
        etVideoName = findViewById(R.id.etVideoName)
        btnSaveVideo = findViewById(R.id.btnSaveVideo)
        btnSaveVideoAnim = findViewById(R.id.btnSaveVideoAnim)
        tvVideoStatus = findViewById(R.id.tvVideoStatus)
        findViewById<Button>(R.id.btnPickVideo).setOnClickListener {
            pickVideoLauncher.launch("video/*")
        }
        btnSaveVideo.setOnClickListener { saveVideoFrameAsSticker() }
        btnSaveVideoAnim.setOnClickListener { saveVideoAnimAsSticker() }
        findViewById<Button>(R.id.btnAddAnimToWhatsapp).setOnClickListener { addAnimPackToWhatsapp() }
        sbVideoTime.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) updateVideoTimeLabel(progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                updateVideoPreview((seekBar?.progress ?: 0) * 1000L)
            }
        })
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

    private fun onVideoPicked(uri: Uri) {
        val duration = getDurationMs(uri)
        if (duration <= 0) {
            toast(getString(R.string.video_failed))
            return
        }
        pendingVideoUri = uri
        pendingVideoDurationMs = duration
        val seconds = (duration / 1000).toInt().coerceAtLeast(1)
        sbVideoTime.max = seconds
        sbVideoTime.progress = 0
        ivVideoPreview.visibility = View.VISIBLE
        sbVideoTime.visibility = View.VISIBLE
        tvVideoTime.visibility = View.VISIBLE
        etVideoName.visibility = View.VISIBLE
        btnSaveVideo.visibility = View.VISIBLE
        btnSaveVideoAnim.visibility = View.VISIBLE
        updateVideoTimeLabel(0)
        updateVideoPreview(0L)
    }

    private fun updateVideoTimeLabel(seconds: Int) {
        tvVideoTime.text = getString(R.string.video_frame_label) + " " +
            WaveformGenerator.formatDuration(seconds * 1000L)
    }

    private fun updateVideoPreview(timeMs: Long) {
        val uri = pendingVideoUri ?: return
        val bmp = WaveformGenerator.videoFrameToSticker(this, uri, timeMs * 1000L)
        if (bmp != null) ivVideoPreview.setImageBitmap(bmp)
    }

    private fun saveVideoFrameAsSticker() {
        val uri = pendingVideoUri ?: run {
            toast(getString(R.string.video_failed))
            return
        }
        val name = etVideoName.text.toString().trim()
        if (name.isEmpty()) {
            toast(getString(R.string.need_name))
            return
        }
        if (StickerStore.load(this).size >= StickerStore.MAX_STICKERS) {
            toast(getString(R.string.pack_full))
            return
        }
        val frameTimeMs = sbVideoTime.progress * 1000L
        val stickerBmp = WaveformGenerator.videoFrameToSticker(this, uri, frameTimeMs * 1000L)
        if (stickerBmp == null) {
            toast(getString(R.string.video_failed))
            return
        }
        val id = System.currentTimeMillis().toString()
        val webpName = "sticker_$id.webp"
        val webpFile = File(StickerStore.stickersDir(this), webpName)
        if (!WaveformGenerator.saveWebpUnderSize(stickerBmp, webpFile)) {
            toast(getString(R.string.video_failed))
            return
        }
        StickerStore.add(
            this,
            StickerStore.VoiceSticker(id, name, "", webpName, frameTimeMs, System.currentTimeMillis())
        )
        etVideoName.text.clear()
        ensureTrayIcon()
        refreshList()
        toast(getString(R.string.saved))
    }

    private fun saveVideoAnimAsSticker() {
        val uri = pendingVideoUri ?: run {
            toast(getString(R.string.video_failed))
            return
        }
        val name = etVideoName.text.toString().trim()
        if (name.isEmpty()) {
            toast(getString(R.string.need_name))
            return
        }
        if (StickerStore.load(this).size >= StickerStore.MAX_STICKERS) {
            toast(getString(R.string.pack_full))
            return
        }
        // المقطع: 3 ثوانٍ تبدأ من موضع الشريط (أو من النهاية إن قربت)
        val startMs = if (pendingVideoDurationMs > AnimatedWebP.CLIP_MS) {
            minOf(sbVideoTime.progress * 1000L, pendingVideoDurationMs - AnimatedWebP.CLIP_MS)
        } else {
            0L
        }
        btnSaveVideoAnim.isEnabled = false
        btnSaveVideo.isEnabled = false
        tvVideoStatus.visibility = View.VISIBLE
        Thread {
            val bytes = AnimatedWebP.fromVideo(this, uri, startMs)
            runOnUiThread {
                btnSaveVideoAnim.isEnabled = true
                btnSaveVideo.isEnabled = true
                tvVideoStatus.visibility = View.GONE
                if (bytes == null) {
                    toast(getString(R.string.anim_failed))
                    return@runOnUiThread
                }
                val id = System.currentTimeMillis().toString()
                val webpName = "sticker_$id.webp"
                val webpFile = File(StickerStore.stickersDir(this), webpName)
                if (!AnimatedWebP.saveAnimated(bytes, webpFile)) {
                    toast(getString(R.string.anim_failed))
                    return@runOnUiThread
                }
                StickerStore.add(
                    this,
                    StickerStore.VoiceSticker(
                        id, name, "", webpName,
                        AnimatedWebP.CLIP_MS, System.currentTimeMillis(), true
                    )
                )
                etVideoName.text.clear()
                ensureTrayIcon()
                refreshList()
                toast(getString(R.string.saved))
            }
        }.start()
    }

    private fun addAnimPackToWhatsapp() {
        val count = StickerStore.load(this).count { it.isAnimated }
        if (count < StickerStore.MIN_STICKERS) {
            toast(getString(R.string.need_three_anim))
            return
        }
        ensureTrayIcon()
        val intent = Intent("com.whatsapp.intent.action.ENABLE_STICKER_PACK").apply {
            putExtra("sticker_pack_id", StickerContentProvider.ANIM_PACK_ID)
            putExtra("sticker_pack_authority", StickerContentProvider.AUTHORITY)
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            toast(getString(R.string.no_whatsapp))
        }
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
            val btnPlay = row.findViewById<Button>(R.id.btnRowPlay)
            val btnShare = row.findViewById<Button>(R.id.btnRowShare)
            if (entry.audioFile.isEmpty()) {
                if (entry.isAnimated) {
                    row.findViewById<TextView>(R.id.tvRowDuration).text =
                        getString(R.string.anim_label)
                } else {
                    row.findViewById<TextView>(R.id.tvRowDuration).text =
                        getString(R.string.video_label) + " " +
                            WaveformGenerator.formatDuration(entry.durationMs)
                }
                btnPlay.visibility = View.GONE
                btnShare.visibility = View.GONE
            } else {
                row.findViewById<TextView>(R.id.tvRowDuration).text =
                    WaveformGenerator.formatDuration(entry.durationMs)
                val audioUri = Uri.fromFile(File(StickerStore.recordingsDir(this), entry.audioFile))
                btnPlay.setOnClickListener { playAudio(audioUri) }
                btnShare.setOnClickListener { shareAudio(entry) }
            }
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
