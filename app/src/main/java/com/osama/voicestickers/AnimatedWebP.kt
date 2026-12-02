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

    /** يحوّل مقطعاً (3 ثوانٍ من وقت البدء) إلى ملصق متحرك، أو null إن تعذّر. */
    fun fromVideo(ctx: Context, uri: Uri, startMs: Long): ByteArray? {
        for ((fps, quality) in arrayOf(8 to 55, 8 to 45, 8 to 35, 6 to 30)) {
            val bytes = build(ctx, uri, startMs, CLIP_MS, fps, quality) ?: continue
            if (bytes.size <= MAX_ANIMATED_BYTES) return bytes
        }
        return null
    }

    private fun build(
        ctx: Context, uri: Uri, startMs: Long, durationMs: Long, fps: Int, quality: Int
    ): ByteArray? {
        val frameCount = (durationMs * fps / 1000).toInt().coerceAtLeast(1)
        val frameDurationMs = 1000 / fps
        val vp8Frames = ArrayList<ByteArray>()
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(ctx, uri)
            for (i in 0 until frameCount) {
                val tMs = startMs + i * frameDurationMs
                val option = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    MediaMetadataRetriever.OPTION_CLOSEST
                } else {
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                }
                val frame = mmr.getFrameAtTime(tMs * 1000, option) ?: continue
                val square = centerCropSquare(frame, STICKER_SIZE)
                val webp = bitmapToWebpBytes(square, quality) ?: continue
                val vp8 = extractVp8Chunk(webp) ?: continue
                vp8Frames.add(vp8)
            }
        } catch (_: Exception) {
            return null
        } finally {
            try {
                mmr.release()
            } catch (_: Exception) {
            }
        }
        if (vp8Frames.isEmpty()) return null
        return muxAnimatedWebp(vp8Frames, STICKER_SIZE, STICKER_SIZE, frameDurationMs)
    }

    private fun centerCropSquare(frame: Bitmap, size: Int): Bitmap {
        val side = minOf(frame.width, frame.height)
        val x = (frame.width - side) / 2
        val y = (frame.height - side) / 2
        val square = Bitmap.createBitmap(frame, x, y, side, side)
        return if (square.width != size) {
            Bitmap.createScaledBitmap(square, size, size, true)
        } else {
            square
        }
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

    /** يستخرج بيانات VP8 من ملف WebP أحادي اللقطة الذي ينتجه أندرويد. */
    private fun extractVp8Chunk(webp: ByteArray): ByteArray? {
        if (webp.size < 20) return null
        if (String(webp, 0, 4) != "RIFF" || String(webp, 8, 4) != "WEBP") return null
        var off = 12
        while (off + 8 <= webp.size) {
            val tag = String(webp, off, 4)
            val size = le32(webp, off + 4)
            val dataStart = off + 8
            if (dataStart + size > webp.size) return null
            if (tag == "VP8 ") return webp.copyOfRange(dataStart, dataStart + size)
            off = dataStart + size + (size % 2)
        }
        return null
    }

    /** يجمّع لقطات VP8 في حاوية WebP متحركة: VP8X + ANIM + ANMF لكل لقطة. */
    private fun muxAnimatedWebp(
        frames: List<ByteArray>, width: Int, height: Int, frameDurationMs: Int
    ): ByteArray {
        val body = ByteArrayOutputStream()
        // VP8X: علم الحركة 0x02 + أبعاد اللوحة
        body.write("VP8X".toByteArray())
        writeLe32(body, 10)
        body.write(0x02) // animation flag
        body.write(byteArrayOf(0, 0, 0)) // reserved
        writeLe24(body, width - 1)
        writeLe24(body, height - 1)
        // ANIM: لون خلفية أبيض + تكرار لا نهائي (0)
        body.write("ANIM".toByteArray())
        writeLe32(body, 6)
        body.write(byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()))
        writeLe16(body, 0)
        // ANMF لكل لقطة
        for (vp8 in frames) {
            val frameChunkSize = 8 + vp8.size + (vp8.size % 2)
            val anmfSize = 16 + frameChunkSize
            body.write("ANMF".toByteArray())
            writeLe32(body, anmfSize)
            writeLe24(body, 0) // frame x
            writeLe24(body, 0) // frame y
            writeLe24(body, width - 1)
            writeLe24(body, height - 1)
            writeLe24(body, frameDurationMs)
            body.write(0x00) // flags: مزج عادي بدون مسح
            body.write("VP8 ".toByteArray())
            writeLe32(body, vp8.size)
            body.write(vp8)
            if (vp8.size % 2 == 1) body.write(0)
        }
        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray())
        writeLe32(out, body.size() + 4)
        out.write("WEBP".toByteArray())
        out.write(body.toByteArray())
        return out.toByteArray()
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
