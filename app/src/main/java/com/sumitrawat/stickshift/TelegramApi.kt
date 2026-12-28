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

/** A sticker someone sent to the bot, from a getUpdates message. */
data class IncomingSticker(
    val fileId: String,
    val uniqueId: String,
    val thumbFileId: String?,
    val emoji: String,
    val isAnimated: Boolean,
    val isVideo: Boolean,
    val receivedAt: Long
) {
    val type: String
        get() = when {
            isVideo -> "video"
            isAnimated -> "animated"
            else -> "static"
        }
}

/**
 * One getUpdates round. [nextOffset] is what to pass next time so Telegram
 * does not send the same updates again.
 */
data class UpdateBatch(
    val stickers: List<IncomingSticker>,
    val nextOffset: Long,
    val updateCount: Int
)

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

    /**
     * Reads new messages sent to the bot and pulls the stickers out of
     * them. Passing [offset] confirms every update below it, so each
     * message is only seen once.
     */
    fun fetchUpdates(token: String, offset: Long): UpdateBatch {
        val allowed = URLEncoder.encode("[\"message\"]", "UTF-8")
        val json = getJson(
            "https://api.telegram.org/bot$token/getUpdates" +
                "?offset=$offset&limit=100&timeout=0&allowed_updates=$allowed"
        )
        if (!json.optBoolean("ok")) {
            val description = json.optString("description", "Unknown error")
            throw IOException(
                when {
                    description.contains("Conflict", true) ->
                        "This bot is already being read somewhere else (a webhook " +
                            "or another program using the same token). Stop that " +
                            "first, then fetch again."
                    description.contains("Unauthorized", true) ->
                        "Bot token is not valid. Check the token and try again."
                    else -> "Telegram error: $description"
                }
            )
        }
        val arr = json.getJSONArray("result")
        val stickers = mutableListOf<IncomingSticker>()
        var nextOffset = offset
        for (i in 0 until arr.length()) {
            val update = arr.getJSONObject(i)
            val updateId = update.optLong("update_id", -1)
            if (updateId >= nextOffset) nextOffset = updateId + 1
            val message = update.optJSONObject("message") ?: continue
            val sticker = message.optJSONObject("sticker") ?: continue
            val uniqueId = sticker.optString("file_unique_id", "")
            if (uniqueId.isBlank()) continue
            stickers.add(
                IncomingSticker(
                    fileId = sticker.getString("file_id"),
                    uniqueId = uniqueId,
                    thumbFileId = sticker.optJSONObject("thumbnail")
                        ?.optString("file_id")?.ifBlank { null },
                    emoji = sticker.optString("emoji", ""),
                    isAnimated = sticker.optBoolean("is_animated"),
                    isVideo = sticker.optBoolean("is_video"),
                    receivedAt = message.optLong("date", System.currentTimeMillis() / 1000)
                )
            )
        }
        return UpdateBatch(stickers, nextOffset, arr.length())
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
