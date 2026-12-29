/*
 * StickShift - Telegram stickers to WhatsApp packs
 * Copyright (C) 2026 Sumit Rawat
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, version 3 of the License.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 */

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

        // Column names and order exactly as WhatsApp's sticker API
        // expects. WhatsApp looks these up by name, and a wrong name
        // makes it reject the whole pack without showing any error.
        private val METADATA_COLUMNS = arrayOf(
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
                pack.imageDataVersion,
                0,
                if (pack.animated) 1 else 0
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
        val cursor = when {
            segments.size == 1 && segments[0] == "metadata" -> {
                MatrixCursor(METADATA_COLUMNS).also { c ->
                    PackStore.loadPacks(context).forEach { metadataRow(c, it) }
                }
            }
            segments.size == 2 && segments[0] == "metadata" -> {
                MatrixCursor(METADATA_COLUMNS).also { c ->
                    PackStore.loadPack(context, segments[1])?.let { metadataRow(c, it) }
                }
            }
            segments.size == 2 && segments[0] == "stickers" -> {
                MatrixCursor(arrayOf("sticker_file_name", "sticker_emoji")).also { c ->
                    PackStore.loadPack(context, segments[1])?.stickers?.forEach { sticker ->
                        // WhatsApp requires an emoji tag on every sticker.
                        c.addRow(arrayOf(sticker.file, sticker.emoji.ifBlank { "🙂" }))
                    }
                }
            }
            else -> throw IllegalArgumentException("Unknown URI: $uri")
        }
        cursor.setNotificationUri(context.contentResolver, uri)
        return cursor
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

    override fun getType(uri: Uri): String? {
        val segments = uri.pathSegments
        return when {
            segments.size == 1 && segments[0] == "metadata" ->
                "vnd.android.cursor.dir/vnd.$AUTHORITY.metadata"
            segments.size == 2 && segments[0] == "metadata" ->
                "vnd.android.cursor.item/vnd.$AUTHORITY.metadata"
            segments.size == 2 && segments[0] == "stickers" ->
                "vnd.android.cursor.dir/vnd.$AUTHORITY.stickers"
            segments.size == 3 && segments[0] == "stickers_asset" ->
                if (segments[2].endsWith(".png")) "image/png" else "image/webp"
            else -> null
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0
}
