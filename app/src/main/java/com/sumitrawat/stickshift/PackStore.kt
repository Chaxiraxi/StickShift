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

data class PackSticker(
    val file: String,
    val emoji: String,
    // Library sticker this came from, so the update flow can tell
    // which stickers are already in the pack. Empty for packs made
    // before v1.8, which did not record it.
    val sourceId: String = ""
)

data class SavedPack(
    val id: String,
    val name: String,
    val publisher: String,
    val trayIcon: String,
    val stickers: List<PackSticker>,
    val dir: File,
    // Tells WhatsApp when pack content changed. The pack id carries a
    // creation timestamp, so it works as a version for older packs too.
    val imageDataVersion: String = id,
    // WhatsApp packs are either all static or all animated, never mixed.
    val animated: Boolean = false
)

object PackStore {

    fun packsDir(context: Context): File =
        File(context.filesDir, "packs").apply { mkdirs() }

    fun newPackDir(context: Context, id: String): File =
        File(packsDir(context), id).apply { mkdirs() }

    fun saveMetadata(dir: File, pack: SavedPack) {
        val stickers = JSONArray()
        for (sticker in pack.stickers) {
            stickers.put(
                JSONObject()
                    .put("file", sticker.file)
                    .put("emoji", sticker.emoji)
                    .put("source_id", sticker.sourceId)
            )
        }
        val json = JSONObject()
            .put("id", pack.id)
            .put("name", pack.name)
            .put("publisher", pack.publisher)
            .put("tray_icon", pack.trayIcon)
            .put("image_data_version", pack.imageDataVersion)
            .put("animated", pack.animated)
            .put("stickers", stickers)
        File(dir, "pack.json").writeText(json.toString())
    }

    fun loadPacks(context: Context): List<SavedPack> {
        val dirs = packsDir(context).listFiles { f -> f.isDirectory } ?: return emptyList()
        return dirs.mapNotNull { dir ->
            try {
                val json = JSONObject(File(dir, "pack.json").readText())
                val arr = json.getJSONArray("stickers")
                val stickers = (0 until arr.length()).map {
                    val item = arr.getJSONObject(it)
                    PackSticker(
                        file = item.getString("file"),
                        emoji = item.optString("emoji", ""),
                        sourceId = item.optString("source_id", "")
                    )
                }
                SavedPack(
                    id = json.getString("id"),
                    name = json.getString("name"),
                    publisher = json.optString("publisher", "Sumit Rawat"),
                    trayIcon = json.getString("tray_icon"),
                    stickers = stickers,
                    dir = dir,
                    imageDataVersion = json.optString("image_data_version", json.getString("id")),
                    animated = json.optBoolean("animated", false)
                )
            } catch (e: Exception) {
                null
            }
        }.sortedByDescending { it.dir.lastModified() }
    }

    fun loadPack(context: Context, id: String): SavedPack? =
        loadPacks(context).firstOrNull { it.id == id }

    fun deletePack(context: Context, id: String) {
        File(packsDir(context), id).deleteRecursively()
    }
}
