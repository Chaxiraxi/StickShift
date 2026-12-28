package com.sumitrawat.stickshift

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class TgSticker(
    val fileId: String,
    val thumbFileId: String?,
    val emoji: String,
    val isAnimated: Boolean,
    val isVideo: Boolean
) {
    val isStatic: Boolean get() = !isAnimated && !isVideo
}

data class TgPack(val name: String, val title: String, val stickers: List<TgSticker>)

object TelegramApi {

    private fun getJson(url: String): JSONObject {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 20000
        conn.readTimeout = 30000
        try {
            val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.readText().orEmpty()
            if (body.isBlank()) throw IOException("Telegram returned an empty response (${conn.responseCode})")
            return JSONObject(body)
        } finally {
            conn.disconnect()
        }
    }

    fun fetchPack(token: String, packName: String): TgPack {
        val encoded = URLEncoder.encode(packName, "UTF-8")
        val json = getJson("https://api.telegram.org/bot$token/getStickerSet?name=$encoded")
        if (!json.optBoolean("ok")) {
            val description = json.optString("description", "Unknown error")
            throw IOException(
                when {
                    description.contains("STICKERSET_INVALID", true) ->
                        "Sticker pack not found. Check the link and try again."
                    description.contains("Unauthorized", true) ->
                        "Bot token is not valid. Check the token and try again."
                    else -> "Telegram error: $description"
                }
            )
        }
        val result = json.getJSONObject("result")
        val arr = result.getJSONArray("stickers")
        val stickers = (0 until arr.length()).map {
            val item = arr.getJSONObject(it)
            TgSticker(
                fileId = item.getString("file_id"),
                thumbFileId = item.optJSONObject("thumbnail")?.optString("file_id")?.ifBlank { null },
                emoji = item.optString("emoji", ""),
                isAnimated = item.optBoolean("is_animated"),
                isVideo = item.optBoolean("is_video")
            )
        }
        return TgPack(
            name = result.optString("name", packName),
            title = result.optString("title", packName),
            stickers = stickers
        )
    }

    fun downloadFile(token: String, fileId: String): ByteArray {
        val encoded = URLEncoder.encode(fileId, "UTF-8")
        val json = getJson("https://api.telegram.org/bot$token/getFile?file_id=$encoded")
        if (!json.optBoolean("ok")) {
            throw IOException("Telegram error: ${json.optString("description", "could not get file")}")
        }
        val path = json.getJSONObject("result").getString("file_path")
        val conn = URL("https://api.telegram.org/file/bot$token/$path")
            .openConnection() as HttpURLConnection
        conn.connectTimeout = 20000
        conn.readTimeout = 60000
        try {
            if (conn.responseCode !in 200..299) {
                throw IOException("Download failed (${conn.responseCode})")
            }
            return conn.inputStream.readBytes()
        } finally {
            conn.disconnect()
        }
    }

    /** Pulls the pack name out of a t.me/addstickers link or a plain name. */
    fun parsePackName(input: String): String? {
        val text = input.trim()
        if (text.isEmpty()) return null
        val match = Regex("""(?:addstickers/|t\.me/)([A-Za-z0-9_]+)""").find(text)
        if (match != null) return match.groupValues[1]
        if (Regex("""^[A-Za-z0-9_]+$""").matches(text)) return text
        return null
    }
}
