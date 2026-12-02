package com.osama.voicestickers

import android.content.ContentProvider
import android.content.ContentValues
import android.content.UriMatcher
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File

/**
 * مزوّد حزم الملصقات وفق واجهة WhatsApp Sticker API الرسمية.
 * حزمتان منفصلتان: ملصقات ثابتة (voice_stickers) وملصقات متحركة
 * (voice_stickers_animated)، وكلتاهما تُقرأ من StickerStore وتقدّم
 * صور WebP من مجلد stickers.
 */
class StickerContentProvider : ContentProvider() {

    companion object {
        const val AUTHORITY = "com.osama.voicestickers.stickerprovider"
        const val PACK_ID = "voice_stickers"
        const val PACK_NAME = "ملصقات صوتية"
        const val ANIM_PACK_ID = "voice_stickers_animated"
        const val ANIM_PACK_NAME = "ملصقات صوتية متحركة"
        const val PUBLISHER = "Osama"
        const val TRAY_ICON_FILE = "tray_icon.webp"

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
            CODE_METADATA, CODE_STICKER_PACKS -> metadataCursor(null)
            CODE_METADATA_SINGLE -> metadataCursor(uri.lastPathSegment)
            CODE_STICKERS -> stickersCursor(ctx, uri.lastPathSegment ?: PACK_ID)
            else -> null
        }
    }

    private fun metadataCursor(packId: String?): Cursor {
        val cursor = MatrixCursor(
            arrayOf(
                "stickerPackIdentifier",
                "stickerPackName",
                "stickerPackPublisher",
                "stickerPackIcon",
                "stickerPackPublisherEmail",
                "stickerPackPublisherWebsite",
                "stickerPackPrivacyPolicyWebsite",
                "stickerPackLicenseAgreementWebsite",
                "imageDataVersion",
                "avoidCache",
                "animatedStickerPack"
            )
        )
        if (packId == null || packId == PACK_ID) {
            cursor.addRow(
                arrayOf(
                    PACK_ID, PACK_NAME, PUBLISHER, TRAY_ICON_FILE,
                    "", "", "", "", "1", "0", "0"
                )
            )
        }
        if (packId == null || packId == ANIM_PACK_ID) {
            cursor.addRow(
                arrayOf(
                    ANIM_PACK_ID, ANIM_PACK_NAME, PUBLISHER, TRAY_ICON_FILE,
                    "", "", "", "", "1", "0", "1"
                )
            )
        }
        return cursor
    }

    private fun stickersCursor(ctx: android.content.Context, packId: String): Cursor {
        val cursor = MatrixCursor(arrayOf("stickerFileName", "emoji"))
        val wantAnimated = packId == ANIM_PACK_ID
        for (s in StickerStore.load(ctx)) {
            if (s.isAnimated == wantAnimated) {
                cursor.addRow(arrayOf(s.webpFile, if (wantAnimated) "🎬" else "🎙️"))
            }
        }
        return cursor
    }

    override fun getType(uri: Uri): String? {
        return when (MATCHER.match(uri)) {
            CODE_METADATA, CODE_STICKER_PACKS ->
                "vnd.android.cursor.dir/vnd.com.osama.voicestickers.metadata"
            CODE_STICKERS, CODE_STICKERS_ASSET ->
                "vnd.android.cursor.item/vnd.com.osama.voicestickers.stickers"
            else -> null
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val ctx = context ?: return null
        if (MATCHER.match(uri) != CODE_STICKERS_ASSET) return null
        val segments = uri.pathSegments // [stickers_asset, packId, fileName]
        if (segments.size < 3) return null
        val fileName = segments[2]
        val file = File(StickerStore.stickersDir(ctx), fileName)
        if (!file.exists()) return null
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
