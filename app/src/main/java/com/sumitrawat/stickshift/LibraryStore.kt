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

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * One sticker collected from the bot. The sticker file itself and a small
 * thumbnail live in the library folder, this is just the metadata.
 */
data class CollectedSticker(
    val uniqueId: String,
    val emoji: String,
    val type: String, // "static", "animated" or "video"
    val receivedAt: Long, // epoch seconds, from the Telegram message
    val fileName: String,
    val thumbFileName: String?
) {
    val isStatic: Boolean get() = type == "static"
    val isVideo: Boolean get() = type == "video"
    val isSelectable: Boolean get() = isStatic || isVideo
}

object LibraryStore {

    fun libraryDir(context: Context): File =
        File(context.filesDir, "library").apply { mkdirs() }

    private fun indexFile(context: Context): File = File(libraryDir(context), "index.json")

    /** file_unique_id is safe for file names, but clean it anyway. */
    fun safeName(uniqueId: String): String =
        uniqueId.replace(Regex("[^A-Za-z0-9_-]"), "_")

    fun load(context: Context): MutableList<CollectedSticker> {
        val file = indexFile(context)
        if (!file.exists()) return mutableListOf()
        return try {
            val arr = JSONArray(file.readText())
            val stickers = mutableListOf<CollectedSticker>()
            for (i in 0 until arr.length()) {
                val item = arr.getJSONObject(i)
                stickers.add(
                    CollectedSticker(
                        uniqueId = item.getString("unique_id"),
                        emoji = item.optString("emoji", ""),
                        type = item.optString("type", "static"),
                        receivedAt = item.optLong("received_at", 0),
                        fileName = item.getString("file"),
                        thumbFileName = item.optString("thumb", "").ifBlank { null }
                    )
                )
            }
            stickers
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    fun save(context: Context, stickers: List<CollectedSticker>) {
        val arr = JSONArray()
        for (sticker in stickers) {
            arr.put(
                JSONObject()
                    .put("unique_id", sticker.uniqueId)
                    .put("emoji", sticker.emoji)
                    .put("type", sticker.type)
                    .put("received_at", sticker.receivedAt)
                    .put("file", sticker.fileName)
                    .put("thumb", sticker.thumbFileName ?: "")
            )
        }
        indexFile(context).writeText(arr.toString())
    }

    fun stickerFile(context: Context, sticker: CollectedSticker): File =
        File(libraryDir(context), sticker.fileName)

    fun thumbFile(context: Context, sticker: CollectedSticker): File? =
        sticker.thumbFileName?.let { File(libraryDir(context), it) }

    fun delete(context: Context, sticker: CollectedSticker) {
        stickerFile(context, sticker).delete()
        thumbFile(context, sticker)?.delete()
    }
}
