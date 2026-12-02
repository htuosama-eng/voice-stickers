package com.osama.voicestickers

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object StickerStore {
    private const val META_FILE = "stickers.json"
    const val MAX_STICKERS = 30
    const val MIN_STICKERS = 3

    data class VoiceSticker(
        val id: String,
        val name: String,
        val audioFile: String,
        val webpFile: String,
        val durationMs: Long,
        val createdAt: Long,
        val isAnimated: Boolean = false
    )

    fun stickersDir(ctx: Context): File = File(ctx.filesDir, "stickers").apply { mkdirs() }
    fun recordingsDir(ctx: Context): File = File(ctx.filesDir, "recordings").apply { mkdirs() }

    fun load(ctx: Context): MutableList<VoiceSticker> {
        val out = mutableListOf<VoiceSticker>()
        val f = File(ctx.filesDir, META_FILE)
        if (!f.exists()) return out
        try {
            val arr = JSONArray(f.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(
                    VoiceSticker(
                        o.getString("id"),
                        o.getString("name"),
                        o.optString("audio", ""),
                        o.getString("webp"),
                        o.optLong("dur", 0L),
                        o.getLong("ts"),
                        o.optInt("anim", 0) == 1
                    )
                )
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun save(ctx: Context, items: List<VoiceSticker>) {
        val arr = JSONArray()
        for (e in items) {
            arr.put(
                JSONObject()
                    .put("id", e.id)
                    .put("name", e.name)
                    .put("audio", e.audioFile)
                    .put("webp", e.webpFile)
                    .put("dur", e.durationMs)
                    .put("ts", e.createdAt)
                    .put("anim", if (e.isAnimated) 1 else 0)
            )
        }
        File(ctx.filesDir, META_FILE).writeText(arr.toString())
    }

    fun add(ctx: Context, entry: VoiceSticker) {
        val items = load(ctx)
        items.add(0, entry)
        save(ctx, items)
    }

    fun delete(ctx: Context, entry: VoiceSticker) {
        val items = load(ctx)
        items.removeAll { it.id == entry.id }
        save(ctx, items)
        if (entry.audioFile.isNotEmpty()) File(recordingsDir(ctx), entry.audioFile).delete()
        File(stickersDir(ctx), entry.webpFile).delete()
    }

    /** ملصقات حزمة واحدة: الثابتة (animated=false) أو المتحركة (animated=true). */
    fun packStickers(ctx: Context, animated: Boolean): List<VoiceSticker> =
        load(ctx).filter { it.isAnimated == animated }

    fun count(ctx: Context, animated: Boolean): Int = packStickers(ctx, animated).size

    /**
     * رقم نسخة صور الحزمة. واتساب يخزّن الصور مؤقتاً ولا يحدّثها إلا إذا تغيّر هذا الرقم،
     * لذلك يتغيّر تلقائياً كلما أُضيف ملصق أو حُذف.
     */
    fun packVersion(ctx: Context, animated: Boolean): String {
        val key = packStickers(ctx, animated).joinToString("|") { it.id + ":" + it.webpFile }
        return Integer.toHexString(key.hashCode())
    }
}
