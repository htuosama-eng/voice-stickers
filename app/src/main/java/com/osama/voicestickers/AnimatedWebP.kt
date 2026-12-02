package com.osama.voicestickers

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * يبني ملصق WebP متحرك من مقطع فيديو بدون أي مكتبة خارجية:
 * يستخرج لقطات بالـ MediaMetadataRetriever، يضغط كل لقطة WebP lossy
 * بأدوات أندرويد نفسها، ثم يجمّع بيانات VP8 داخل حاوية WebP متحركة
 * (VP8X + ANIM + ANMF) وفق مواصفات الصيغة.
 */
object AnimatedWebP {

    const val MAX_ANIMATED_BYTES = 500_000L
    const val CLIP_MS = 3000L
    const val STICKER_SIZE = 512

    /**
     * يحوّل مقطعاً (حتى 3 ثوانٍ من وقت البدء) إلى ملصق متحرك، أو null إن تعذّر.
     * تُلتقط اللقطات مرة واحدة لكل معدّل إطارات ثم يُعاد ترميزها بجودات أقل
     * حتى يدخل الحجم تحت حد واتساب (500KB).
     */
    fun fromVideo(
        ctx: Context, uri: Uri, startMs: Long, videoDurationMs: Long, fit: Boolean = false
    ): ByteArray? {
        val clipMs = minOf(CLIP_MS, (videoDurationMs - startMs).coerceAtLeast(500L))
        for ((fps, qualities) in arrayOf(
            8 to intArrayOf(55, 45, 35),
            6 to intArrayOf(35, 25)
        )) {
            val frames = captureFrames(ctx, uri, startMs, clipMs, fps, fit)
            if (frames.isEmpty()) return null
            val frameDurationMs = 1000 / fps
            for (q in qualities) {
                val bytes = encode(frames, q, frameDurationMs) ?: continue
                if (bytes.size <= MAX_ANIMATED_BYTES) return bytes
            }
        }
        return null
    }

    private fun captureFrames(
        ctx: Context, uri: Uri, startMs: Long, durationMs: Long, fps: Int, fit: Boolean
    ): List<Bitmap> {
        val frameCount = (durationMs * fps / 1000).toInt().coerceAtLeast(1)
        val frameDurationMs = 1000 / fps
        val out = ArrayList<Bitmap>()
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(ctx, uri)
            for (i in 0 until frameCount) {
                val tMs = startMs + i * frameDurationMs
                val frame = mmr.getFrameAtTime(
                    tMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST
                ) ?: continue
                out.add(WaveformGenerator.frameToSticker(frame, fit))
            }
        } catch (_: Exception) {
            return emptyList()
        } finally {
            try {
                mmr.release()
            } catch (_: Exception) {
            }
        }
        return out
    }

    private fun encode(frames: List<Bitmap>, quality: Int, frameDurationMs: Int): ByteArray? {
        val data = ArrayList<FrameData>()
        for (bmp in frames) {
            val webp = bitmapToWebpBytes(bmp, quality) ?: continue
            val fd = extractFrameData(webp) ?: continue
            data.add(fd)
        }
        if (data.isEmpty()) return null
        return muxAnimatedWebp(data, STICKER_SIZE, STICKER_SIZE, frameDurationMs)
    }

    private fun bitmapToWebpBytes(bmp: Bitmap, quality: Int): ByteArray? {
        return try {
            val out = ByteArrayOutputStream()
            val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                bmp.compress(Bitmap.CompressFormat.WEBP_LOSSY, quality, out)
            } else {
                @Suppress("DEPRECATION")
                bmp.compress(Bitmap.CompressFormat.WEBP, quality, out)
            }
            if (ok) out.toByteArray() else null
        } catch (_: Exception) {
            null
        }
    }

    /** بيانات لقطة واحدة: مقطع ALPH (إن وُجد، للشفافية) + مقطع VP8 كما هما. */
    private class FrameData(val payload: ByteArray, val hasAlpha: Boolean)

    /** يستخرج مقطعي ALPH و VP8 من ملف WebP أحادي اللقطة الذي ينتجه أندرويد. */
    private fun extractFrameData(webp: ByteArray): FrameData? {
        if (webp.size < 20) return null
        if (String(webp, 0, 4, Charsets.US_ASCII) != "RIFF" ||
            String(webp, 8, 4, Charsets.US_ASCII) != "WEBP"
        ) return null
        val out = ByteArrayOutputStream()
        var hasVp8 = false
        var hasAlpha = false
        var off = 12
        while (off + 8 <= webp.size) {
            val tag = String(webp, off, 4, Charsets.US_ASCII)
            val size = le32(webp, off + 4)
            val dataStart = off + 8
            if (size < 0 || dataStart + size > webp.size) return null
            if (tag == "ALPH" || tag == "VP8 ") {
                out.write(tag.toByteArray(Charsets.US_ASCII))
                writeLe32(out, size)
                out.write(webp, dataStart, size)
                if (size % 2 == 1) out.write(0)
                if (tag == "ALPH") hasAlpha = true else hasVp8 = true
            }
            off = dataStart + size + (size % 2)
        }
        return if (hasVp8) FrameData(out.toByteArray(), hasAlpha) else null
    }

    /** يجمّع اللقطات في حاوية WebP متحركة: VP8X + ANIM + ANMF لكل لقطة. */
    private fun muxAnimatedWebp(
        frames: List<FrameData>, width: Int, height: Int, frameDurationMs: Int
    ): ByteArray {
        val anyAlpha = frames.any { it.hasAlpha }
        val body = ByteArrayOutputStream()
        // VP8X: علم الحركة 0x02 (+ علم الشفافية 0x10 عند الحاجة) + أبعاد اللوحة
        body.write("VP8X".toByteArray(Charsets.US_ASCII))
        writeLe32(body, 10)
        body.write(if (anyAlpha) 0x12 else 0x02)
        body.write(byteArrayOf(0, 0, 0)) // reserved
        writeLe24(body, width - 1)
        writeLe24(body, height - 1)
        // ANIM: خلفية شفافة + تكرار لا نهائي (0)
        body.write("ANIM".toByteArray(Charsets.US_ASCII))
        writeLe32(body, 6)
        body.write(byteArrayOf(0, 0, 0, 0))
        writeLe16(body, 0)
        // ANMF لكل لقطة (مع مسح المنطقة بعد كل لقطة إذا فيه شفافية)
        val flags = if (anyAlpha) 0x01 else 0x00
        for (f in frames) {
            writeSizedChunk(body, f, width, height, frameDurationMs, flags)
        }
        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        writeLe32(out, body.size() + 4)
        out.write("WEBP".toByteArray(Charsets.US_ASCII))
        out.write(body.toByteArray())
        return out.toByteArray()
    }

    private fun writeSizedChunk(
        body: ByteArrayOutputStream, f: FrameData,
        width: Int, height: Int, frameDurationMs: Int, flags: Int
    ) {
        body.write("ANMF".toByteArray(Charsets.US_ASCII))
        writeLe32(body, 16 + f.payload.size)
        writeLe24(body, 0) // frame x
        writeLe24(body, 0) // frame y
        writeLe24(body, width - 1)
        writeLe24(body, height - 1)
        writeLe24(body, frameDurationMs)
        body.write(flags)
        body.write(f.payload)
    }

    private fun le32(b: ByteArray, off: Int): Int {
        return (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)
    }

    private fun writeLe16(out: ByteArrayOutputStream, v: Int) {
        out.write(v and 0xFF)
        out.write((v shr 8) and 0xFF)
    }

    private fun writeLe24(out: ByteArrayOutputStream, v: Int) {
        out.write(v and 0xFF)
        out.write((v shr 8) and 0xFF)
        out.write((v shr 16) and 0xFF)
    }

    private fun writeLe32(out: ByteArrayOutputStream, v: Int) {
        out.write(v and 0xFF)
        out.write((v shr 8) and 0xFF)
        out.write((v shr 16) and 0xFF)
        out.write((v shr 24) and 0xFF)
    }

    fun saveAnimated(bytes: ByteArray, file: File): Boolean {
        return try {
            file.writeBytes(bytes)
            file.exists() && file.length() in 1..MAX_ANIMATED_BYTES
        } catch (_: Exception) {
            false
        }
    }
}
