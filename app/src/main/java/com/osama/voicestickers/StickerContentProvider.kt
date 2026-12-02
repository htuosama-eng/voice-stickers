package com.osama.voicestickers

import android.content.ContentProvider
import android.content.ContentValues
import android.content.UriMatcher
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

/**
 * مزوّد حزم الملصقات وفق واجهة WhatsApp Sticker API الرسمية.
 * حزمتان منفصلتان: ملصقات ثابتة (voice_stickers) وملصقات متحركة
 * (voice_stickers_animated)، وكلتاهما تُقرأ من StickerStore وتقدّم
 * صور WebP من مجلد stickers.
 *
 * مهم: أسماء الأعمدة يجب أن تطابق ما يقرأه واتساب حرفياً (snake_case)،
 * وإلا يرفض الحزمة أو يعرضها فارغة.
 */
class StickerContentProvider : ContentProvider() {

    companion object {
        const val AUTHORITY = "com.osama.voicestickers.stickerprovider"
        const val PACK_ID = "voice_stickers"
        const val PACK_NAME = "ملصقات صوتية"
        const val ANIM_PACK_ID = "voice_stickers_animated"
        const val ANIM_PACK_NAME = "ملصقات صوتية متحركة"
        const val PUBLISHER = "Osama"
        const val TRAY_ICON_FILE = "tray_icon.png"

        private const val CODE_METADATA = 1
        private const val CODE_METADATA_SINGLE = 2
        private const val CODE_STICKERS = 3
        private const val CODE_STICKERS_ASSET = 4
        private const val CODE_STICKER_PACKS = 5

        private val MATCHER = UriMatcher(UriMatcher.NO_MATCH).apply {
            addURI(AUTHORITY, "metadata", CODE_METADATA)
            addURI(AUTHORITY, "metadata/*", CODE_METADATA_SINGLE)
            addURI(AUTHORITY, "stickers/*", CODE_STICKERS)
            addURI(AUTHORITY, "stickers_asset/*/*", CODE_STICKERS_ASSET)
            addURI(AUTHORITY, "sticker_packs", CODE_STICKER_PACKS)
        }
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val ctx = context ?: return null
        return when (MATCHER.match(uri)) {
            CODE_METADATA, CODE_STICKER_PACKS -> metadataCursor(ctx, null)
            CODE_METADATA_SINGLE -> metadataCursor(ctx, uri.lastPathSegment)
            CODE_STICKERS -> stickersCursor(ctx, uri.lastPathSegment ?: PACK_ID)
            else -> throw IllegalArgumentException("Unknown URI: $uri")
        }
    }

    private fun metadataCursor(ctx: android.content.Context, packId: String?): Cursor {
        val cursor = MatrixCursor(
            arrayOf(
                "sticker_pack_identifier",
                "sticker_pack_name",
                "sticker_pack_publisher",
                "sticker_pack_icon",
                "android_play_store_link",
                "ios_app_download_link",
                "sticker_pack_publisher_email",
                "sticker_pack_publisher_website",
                "sticker_pack_privacy_policy_website",
                "sticker_pack_license_agreement_website",
                "image_data_version",
                "whatsapp_will_not_cache_stickers",
                "animated_sticker_pack"
            )
        )
        if ((packId == null || packId == PACK_ID) && StickerStore.count(ctx, false) > 0) {
            cursor.addRow(packRow(ctx, PACK_ID, PACK_NAME, false))
        }
        if ((packId == null || packId == ANIM_PACK_ID) && StickerStore.count(ctx, true) > 0) {
            cursor.addRow(packRow(ctx, ANIM_PACK_ID, ANIM_PACK_NAME, true))
        }
        return cursor
    }

    private fun packRow(
        ctx: android.content.Context, id: String, name: String, animated: Boolean
    ): Array<Any> = arrayOf(
        id, name, PUBLISHER, TRAY_ICON_FILE,
        "", "", "", "", "", "",
        StickerStore.packVersion(ctx, animated),
        0,
        if (animated) 1 else 0
    )

    private fun stickersCursor(ctx: android.content.Context, packId: String): Cursor {
        val cursor = MatrixCursor(
            arrayOf("sticker_file_name", "sticker_emoji", "sticker_accessibility_text")
        )
        val wantAnimated = packId == ANIM_PACK_ID
        for (s in StickerStore.packStickers(ctx, wantAnimated)) {
            cursor.addRow(
                arrayOf(s.webpFile, if (wantAnimated) "🎬" else "🎤", s.name)
            )
        }
        return cursor
    }

    override fun getType(uri: Uri): String? {
        return when (MATCHER.match(uri)) {
            CODE_METADATA, CODE_STICKER_PACKS ->
                "vnd.android.cursor.dir/vnd.$AUTHORITY.metadata"
            CODE_METADATA_SINGLE ->
                "vnd.android.cursor.item/vnd.$AUTHORITY.metadata"
            CODE_STICKERS ->
                "vnd.android.cursor.dir/vnd.$AUTHORITY.stickers"
            CODE_STICKERS_ASSET -> if (uri.lastPathSegment?.endsWith(".png") == true) {
                "image/png"
            } else {
                "image/webp"
            }
            else -> throw IllegalArgumentException("Unknown URI: $uri")
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val ctx = context ?: throw FileNotFoundException()
        if (MATCHER.match(uri) != CODE_STICKERS_ASSET) throw FileNotFoundException(uri.toString())
        val segments = uri.pathSegments // [stickers_asset, packId, fileName]
        if (segments.size < 3) throw FileNotFoundException(uri.toString())
        val dir = StickerStore.stickersDir(ctx)
        val file = File(dir, segments.last())
        // حماية من الخروج من مجلد الملصقات
        if (file.canonicalFile.parentFile != dir.canonicalFile || !file.exists()) {
            throw FileNotFoundException(uri.toString())
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
