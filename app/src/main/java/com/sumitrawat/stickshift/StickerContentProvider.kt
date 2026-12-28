package com.sumitrawat.stickshift

import android.content.ContentProvider
import android.content.ContentValues
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

/**
 * Serves the saved packs to WhatsApp through its sticker API.
 * WhatsApp reads pack metadata, the sticker list, and the sticker
 * files themselves from here.
 */
class StickerContentProvider : ContentProvider() {

    companion object {
        const val AUTHORITY = "com.sumitrawat.stickshift.stickercontentprovider"

        private val METADATA_COLUMNS = arrayOf(
            "sticker_pack_identifier",
            "sticker_pack_name",
            "sticker_pack_publisher",
            "sticker_pack_icon",
            "android_play_store_link",
            "ios_app_store_link",
            "publisher_email",
            "publisher_website",
            "privacy_policy_website",
            "license_agreement_website",
            "image_data_version",
            "whatsapp_will_not_cache_stickers",
            "animated_sticker_pack"
        )
    }

    override fun onCreate(): Boolean = true

    private fun metadataRow(cursor: MatrixCursor, pack: SavedPack) {
        cursor.addRow(
            arrayOf<Any>(
                pack.id,
                pack.name,
                pack.publisher,
                pack.trayIcon,
                "",
                "",
                "",
                "",
                "",
                "",
                "1",
                0,
                0
            )
        )
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val context = context ?: return null
        val segments = uri.pathSegments
        return when {
            segments.size == 1 && segments[0] == "metadata" -> {
                val cursor = MatrixCursor(METADATA_COLUMNS)
                PackStore.loadPacks(context).forEach { metadataRow(cursor, it) }
                cursor
            }
            segments.size == 2 && segments[0] == "metadata" -> {
                val cursor = MatrixCursor(METADATA_COLUMNS)
                PackStore.loadPack(context, segments[1])?.let { metadataRow(cursor, it) }
                cursor
            }
            segments.size == 2 && segments[0] == "stickers" -> {
                val cursor = MatrixCursor(arrayOf("sticker_file_name", "sticker_emoji"))
                PackStore.loadPack(context, segments[1])?.stickers?.forEach { (file, emoji) ->
                    cursor.addRow(arrayOf(file, emoji))
                }
                cursor
            }
            else -> throw IllegalArgumentException("Unknown URI: $uri")
        }
    }

    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor {
        val context = context ?: throw FileNotFoundException("No context")
        val segments = uri.pathSegments
        if (segments.size != 3 || segments[0] != "stickers_asset") {
            throw FileNotFoundException("Unknown URI: $uri")
        }
        val pack = PackStore.loadPack(context, segments[1])
            ?: throw FileNotFoundException("Pack not found")
        val fileName = File(segments[2]).name
        val file = File(pack.dir, fileName)
        if (!file.exists()) throw FileNotFoundException("File not found: $fileName")
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return AssetFileDescriptor(descriptor, 0, file.length())
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0
}
