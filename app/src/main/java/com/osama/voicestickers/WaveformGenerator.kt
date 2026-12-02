package com.osama.voicestickers

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.sqrt

object WaveformGenerator {

    private const val STICKER_SIZE = 512
    private const val BAR_COUNT = 48

    /** يفكّ الصوت إلى عينات PCM ثم يحسب أعلى قيمة في كل عمود من أعمدة الموجة. */
    fun decodeAmplitudes(ctx: Context, uri: Uri, bars: Int = BAR_COUNT): FloatArray {
        val pcm = decodePcm(ctx, uri) ?: return defaultAmplitudes(bars)
        if (pcm.isEmpty()) return defaultAmplitudes(bars)
        var globalMax = 1
        for (s in pcm) {
            val a = abs(s.toInt())
            if (a > globalMax) globalMax = a
        }
        val out = FloatArray(bars)
        val chunk = pcm.size / bars
        for (b in 0 until bars) {
            var peak = 0
            val start = b * chunk
            val end = minOf(start + chunk, pcm.size)
            for (i in start until end) {
                val a = abs(pcm[i].toInt())
                if (a > peak) peak = a
            }
            val norm = peak.toFloat() / globalMax
            out[b] = sqrt(norm).coerceIn(0.18f, 1f)
        }
        return out
    }

    private fun decodePcm(ctx: Context, uri: Uri): ShortArray? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(ctx, uri, null)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    format = f
                    break
                }
            }
            if (trackIndex < 0 || format == null) return null
            extractor.selectTrack(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()
            val out = ArrayList<Short>()
            val info = MediaCodec.BufferInfo()
            var sawInputEos = false
            var sawOutputEos = false
            while (!sawOutputEos) {
                if (!sawInputEos) {
                    val inIndex = codec.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val inBuf = codec.getInputBuffer(inIndex)!!
                        val size = extractor.readSampleData(inBuf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            sawInputEos = true
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                if (outIndex >= 0) {
                    val outBuf = codec.getOutputBuffer(outIndex)!!
                    if (info.size > 0) {
                        val bytes = ByteArray(info.size)
                        outBuf.get(bytes)
                        var i = 0
                        while (i + 1 < bytes.size) {
                            val s = ((bytes[i + 1].toInt() shl 8) or (bytes[i].toInt() and 0xFF)).toShort()
                            out.add(s)
                            i += 2
                        }
                    }
                    codec.releaseOutputBuffer(outIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) sawOutputEos = true
                }
            }
            codec.stop()
            codec.release()
            return out.toShortArray()
        } catch (_: Exception) {
            return null
        } finally {
            try {
                extractor.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun defaultAmplitudes(bars: Int): FloatArray {
        // موجة افتراضية لطيفة إن تعذّر فكّ الصوت
        val pattern = floatArrayOf(0.3f, 0.5f, 0.7f, 0.45f, 0.8f, 0.6f, 1f, 0.55f, 0.75f, 0.4f, 0.9f, 0.65f)
        return FloatArray(bars) { pattern[it % pattern.size] }
    }

    /** يرسم ملصق 512×512: موجة ملوّنة + زر تشغيل + مدة التسجيل. */
    fun drawSticker(amplitudes: FloatArray, durationText: String): Bitmap {
        val size = STICKER_SIZE
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val barCount = amplitudes.size
        val gap = 6f
        val barW = (size - gap * (barCount + 1)) / barCount
        val centerY = size / 2f - 16f
        val maxH = 290f
        for (i in amplitudes.indices) {
            val h = (amplitudes[i] * maxH).coerceAtLeast(20f)
            val x = gap + i * (barW + gap)
            val top = centerY - h / 2f
            val paint = Paint().apply {
                isAntiAlias = true
                shader = LinearGradient(
                    0f, top, 0f, top + h,
                    Color.parseColor("#FF4081"), Color.parseColor("#448AFF"),
                    Shader.TileMode.CLAMP
                )
            }
            c.drawRoundRect(RectF(x, top, x + barW, top + h), barW / 2f, barW / 2f, paint)
        }
        // زر التشغيل الأبيض في المنتصف
        val cx = size / 2f
        val cy = centerY
        val circle = Paint().apply {
            isAntiAlias = true
            color = Color.WHITE
            setShadowLayer(14f, 0f, 4f, Color.argb(110, 0, 0, 0))
        }
        c.drawCircle(cx, cy, 60f, circle)
        val tri = Paint().apply {
            isAntiAlias = true
            color = Color.parseColor("#7C4DFF")
        }
        val path = Path().apply {
            moveTo(cx - 17f, cy - 25f)
            lineTo(cx - 17f, cy + 25f)
            lineTo(cx + 25f, cy)
            close()
        }
        c.drawPath(path, tri)
        // مدة التسجيل داخل شريط داكن أسفل الملصق
        val textPaint = Paint().apply {
            isAntiAlias = true
            color = Color.WHITE
            textSize = 38f
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        val pill = Paint().apply {
            isAntiAlias = true
            color = Color.argb(150, 30, 20, 60)
        }
        val pillW = 150f
        val pillH = 58f
        val pillTop = size - 84f
        c.drawRoundRect(
            RectF(cx - pillW / 2f, pillTop, cx + pillW / 2f, pillTop + pillH),
            pillH / 2f, pillH / 2f, pill
        )
        c.drawText(durationText, cx, pillTop + 41f, textPaint)
        return bmp
    }

    /** أيقونة الحزمة 96×96: خلفية متدرجة + ميكروفون أبيض. */
    fun drawTrayIcon(): Bitmap {
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val bg = Paint().apply {
            isAntiAlias = true
            shader = LinearGradient(
                0f, 0f, size.toFloat(), size.toFloat(),
                Color.parseColor("#7C4DFF"), Color.parseColor("#FF4081"),
                Shader.TileMode.CLAMP
            )
        }
        c.drawRoundRect(RectF(0f, 0f, size.toFloat(), size.toFloat()), 20f, 20f, bg)
        val white = Paint().apply { isAntiAlias = true; color = Color.WHITE }
        // جسم الميكروفون
        c.drawRoundRect(RectF(40f, 18f, 56f, 52f), 8f, 8f, white)
        // القوس السفلي
        val arcPaint = Paint().apply {
            isAntiAlias = true
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }
        c.drawArc(RectF(32f, 38f, 64f, 70f), 0f, 180f, false, arcPaint)
        // القاعدة
        c.drawRoundRect(RectF(45f, 62f, 51f, 78f), 3f, 3f, white)
        c.drawRoundRect(RectF(36f, 76f, 60f, 80f), 2f, 2f, white)
        return bmp
    }

    /** أيقونة الحزمة: PNG حسب مواصفات واتساب (96×96، أقل من 50KB). */
    fun savePng(bmp: Bitmap, file: File): Boolean {
        return try {
            FileOutputStream(file).use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            file.exists() && file.length() > 0 && file.length() < 50_000
        } catch (_: Exception) {
            false
        }
    }

    fun saveWebp(bmp: Bitmap, file: File, quality: Int = 85): Boolean {
        return try {
            FileOutputStream(file).use { out ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    bmp.compress(Bitmap.CompressFormat.WEBP_LOSSY, quality, out)
                } else {
                    @Suppress("DEPRECATION")
                    bmp.compress(Bitmap.CompressFormat.WEBP, quality, out)
                }
            }
            file.exists() && file.length() > 0
        } catch (_: Exception) {
            false
        }
    }


    /**
     * يستخرج لقطة من فيديو عند وقت معين (بالمايكروثانية) ويحوّلها لملصق 512×512.
     * exact=true: أقرب لقطة فعلية للوقت المطلوب (دقيق، أبطأ)؛
     * exact=false: أقرب لقطة مفتاحية (سريع، يصلح للمعاينة أثناء سحب الشريط).
     * fit=true: المشهد كاملاً بدون قص وخلفية شفافة؛ false: قص من المنتصف.
     */
    fun videoFrameToSticker(
        ctx: Context, uri: Uri, timeUs: Long, fit: Boolean = false, exact: Boolean = true
    ): Bitmap? {
        val mmr = android.media.MediaMetadataRetriever()
        return try {
            mmr.setDataSource(ctx, uri)
            val option = if (exact) android.media.MediaMetadataRetriever.OPTION_CLOSEST
            else android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            val frame = mmr.getFrameAtTime(timeUs.coerceAtLeast(0L), option) ?: return null
            frameToSticker(frame, fit)
        } catch (_: Exception) {
            null
        } finally {
            try {
                mmr.release()
            } catch (_: Exception) {
            }
        }
    }

    /** يحوّل أي لقطة إلى لوحة مربعة 512×512 (قص من المنتصف أو احتواء كامل). */
    fun frameToSticker(frame: Bitmap, fit: Boolean): Bitmap {
        if (!fit) {
            val side = minOf(frame.width, frame.height)
            val x = (frame.width - side) / 2
            val y = (frame.height - side) / 2
            val square = Bitmap.createBitmap(frame, x, y, side, side)
            return if (square.width != STICKER_SIZE) {
                Bitmap.createScaledBitmap(square, STICKER_SIZE, STICKER_SIZE, true)
            } else {
                square
            }
        }
        val out = Bitmap.createBitmap(STICKER_SIZE, STICKER_SIZE, Bitmap.Config.ARGB_8888)
        val scale = STICKER_SIZE.toFloat() / maxOf(frame.width, frame.height)
        val w = (frame.width * scale).toInt().coerceAtLeast(1)
        val h = (frame.height * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(frame, w, h, true)
        Canvas(out).drawBitmap(
            scaled, (STICKER_SIZE - w) / 2f, (STICKER_SIZE - h) / 2f, null
        )
        return out
    }

    /** معدّل إطارات الفيديو (إطار/ثانية) لأزرار التنقل إطاراً بإطار؛ 30 إن لم يُعرف. */
    fun videoFrameRate(ctx: Context, uri: Uri): Int {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(ctx, uri, null)
            var fps = 30
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("video/")) {
                    if (f.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                        fps = f.getInteger(MediaFormat.KEY_FRAME_RATE)
                    }
                    break
                }
            }
            fps.coerceIn(5, 120)
        } catch (_: Exception) {
            30
        } finally {
            try {
                ex.release()
            } catch (_: Exception) {
            }
        }
    }

    /** يحفظ WebP مع خفض الجودة تدريجياً حتى يبقى تحت حد واتساب (100KB للملصق). */
    fun saveWebpUnderSize(bmp: Bitmap, file: File, maxBytes: Long = 100_000): Boolean {
        for (q in intArrayOf(85, 75, 65, 55, 45, 35, 25)) {
            try {
                FileOutputStream(file).use { out ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        bmp.compress(Bitmap.CompressFormat.WEBP_LOSSY, q, out)
                    } else {
                        @Suppress("DEPRECATION")
                        bmp.compress(Bitmap.CompressFormat.WEBP, q, out)
                    }
                }
            } catch (_: Exception) {
                return false
            }
            if (file.exists() && file.length() in 1..maxBytes) return true
        }
        return file.exists() && file.length() in 1..maxBytes
    }

    /** يعرض الوقت بدقة الملّي ثانية، مثل 0:03.250 */
    fun formatPrecise(ms: Long): String {
        val t = ms.coerceAtLeast(0L)
        val totalSec = (t / 1000).toInt()
        return "${totalSec / 60}:${String.format("%02d", totalSec % 60)}.${String.format("%03d", t % 1000)}"
    }

    fun formatDuration(ms: Long): String {
        val totalSec = (ms / 1000).toInt()
        return "${totalSec / 60}:${String.format("%02d", totalSec % 60)}"
    }
}
