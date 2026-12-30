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

import java.io.File
import java.text.BreakIterator

/**
 * Checks a pack against every rule WhatsApp validates, including the
 * ones a plain image decode cannot see: animated/static mismatch,
 * animation length, frame timing and a corrupt WebP container.
 * WhatsApp rejects the whole pack over a single bad sticker and
 * often reports only a generic failure, so catching the exact
 * sticker here is what makes the error useful.
 */
object PackCheck {

    const val STATIC_MAX_BYTES = 100 * 1024
    const val ANIMATED_MAX_BYTES = 500 * 1024
    const val TRAY_MAX_BYTES = 50 * 1024
    const val MAX_ANIMATION_MS = 10_000
    const val MIN_FRAME_MS = 8

    class WebPInfo(
        val width: Int,
        val height: Int,
        val animated: Boolean,
        val frameCount: Int,
        val totalMs: Int,
        val minFrameMs: Int,
        val problem: String?
    )

    private fun le24(data: ByteArray, offset: Int): Int =
        (data[offset].toInt() and 0xFF) or
            ((data[offset + 1].toInt() and 0xFF) shl 8) or
            ((data[offset + 2].toInt() and 0xFF) shl 16)

    private fun le32(data: ByteArray, offset: Int): Int =
        le24(data, offset) or ((data[offset + 3].toInt() and 0xFF) shl 24)

    private fun tag(data: ByteArray, offset: Int): String =
        String(data, offset, 4, Charsets.US_ASCII)

    /** Reads the WebP container itself, without decoding pixels. */
    fun inspectWebP(data: ByteArray): WebPInfo {
        fun bad(reason: String) = WebPInfo(0, 0, false, 0, 0, 0, reason)
        if (data.size < 20) return bad("file is too small to be a WebP")
        if (tag(data, 0) != "RIFF" || tag(data, 8) != "WEBP") {
            return bad("file is not a WebP image")
        }
        // Extra bytes after the RIFF chunk make WhatsApp call the
        // file corrupted even though other viewers open it fine.
        val riffSize = le32(data, 4)
        if (riffSize + 8 != data.size) {
            return bad("WebP container is corrupt (size mismatch)")
        }
        var width = 0
        var height = 0
        var hasAnim = false
        var frames = 0
        var totalMs = 0
        var minFrameMs = Int.MAX_VALUE
        var hasImage = false
        var pos = 12
        while (pos + 8 <= data.size) {
            val chunkTag = tag(data, pos)
            val size = le32(data, pos + 4)
            val start = pos + 8
            if (size < 0 || start + size > data.size) {
                return bad("WebP container is corrupt (bad chunk)")
            }
            when (chunkTag) {
                "VP8X" -> if (size >= 10) {
                    width = le24(data, start + 4) + 1
                    height = le24(data, start + 7) + 1
                }
                "ANIM" -> hasAnim = true
                "ANMF" -> {
                    if (size < 16) return bad("animated frame is corrupt")
                    val frameWidth = le24(data, start + 6) + 1
                    val frameHeight = le24(data, start + 9) + 1
                    if (frameWidth != 512 || frameHeight != 512) {
                        return WebPInfo(
                            frameWidth, frameHeight, true, frames + 1,
                            totalMs, 0, "animated frame is not 512x512"
                        )
                    }
                    val duration = le24(data, start + 12)
                    frames++
                    totalMs += duration
                    if (duration < minFrameMs) minFrameMs = duration
                    hasImage = true
                }
                "VP8 " -> {
                    hasImage = true
                    // Lossy frame header: 3 byte tag, 3 byte magic,
                    // then 14 bit width and height.
                    if (size >= 10 && width == 0) {
                        width = (data[start + 6].toInt() and 0xFF) or
                            ((data[start + 7].toInt() and 0x3F) shl 8)
                        height = (data[start + 8].toInt() and 0xFF) or
                            ((data[start + 9].toInt() and 0x3F) shl 8)
                    }
                }
                "VP8L" -> {
                    hasImage = true
                    // Lossless header: 1 byte signature, then packed
                    // 14 bit width-1 and height-1.
                    if (size >= 5 && width == 0) {
                        val bits = le32(data, start + 1)
                        width = (bits and 0x3FFF) + 1
                        height = ((bits shr 14) and 0x3FFF) + 1
                    }
                }
            }
            pos = start + size + (size % 2)
        }
        if (!hasImage) return bad("WebP has no image data")
        val animated = hasAnim && frames > 0
        return WebPInfo(
            width = width,
            height = height,
            animated = animated,
            frameCount = if (animated) frames else 1,
            totalMs = if (animated) totalMs else 0,
            minFrameMs = if (animated && minFrameMs != Int.MAX_VALUE) minFrameMs else 0,
            problem = null
        )
    }

    /**
     * Rebuilds an animated WebP with legal timing: every frame at
     * least 8 ms, total at most 10 seconds, at least 2 frames, and
     * frames dropped (durations merged) until it fits the size cap.
     * Returns null when the file is not a usable animation.
     */
    fun rebuildAnimated(data: ByteArray, maxBytes: Int): ByteArray? {
        val parsed = parseFrames(data) ?: return null
        var frames = parsed.map {
            AnimatedWebP.Frame(it.chunks, it.durationMs.coerceAtLeast(MIN_FRAME_MS))
        }
        if (frames.isEmpty()) return null
        if (frames.size == 1) {
            frames = listOf(frames[0], AnimatedWebP.Frame(frames[0].chunks, 500))
        }
        // Trim anything past 10 seconds.
        val trimmed = mutableListOf<AnimatedWebP.Frame>()
        var elapsed = 0
        for (frame in frames) {
            if (elapsed >= MAX_ANIMATION_MS) break
            val duration = minOf(frame.durationMs, MAX_ANIMATION_MS - elapsed)
            trimmed.add(AnimatedWebP.Frame(frame.chunks, duration.coerceAtLeast(MIN_FRAME_MS)))
            elapsed += duration
        }
        frames = trimmed
        if (frames.size == 1) {
            frames = listOf(frames[0], AnimatedWebP.Frame(frames[0].chunks, 500))
        }
        var muxed = AnimatedWebP.mux(512, 512, frames)
        // Too big: drop every second frame, merging its duration
        // into the frame before it, until it fits.
        while (muxed.size > maxBytes && frames.size > 2) {
            val halved = mutableListOf<AnimatedWebP.Frame>()
            var i = 0
            while (i < frames.size) {
                val duration = frames[i].durationMs +
                    (frames.getOrNull(i + 1)?.durationMs ?: 0)
                halved.add(AnimatedWebP.Frame(frames[i].chunks, duration))
                i += 2
            }
            frames = halved
            muxed = AnimatedWebP.mux(512, 512, frames)
        }
        return if (muxed.size <= maxBytes) muxed else null
    }

    private fun parseFrames(data: ByteArray): List<AnimatedWebP.Frame>? {
        if (data.size < 20 || tag(data, 0) != "RIFF" || tag(data, 8) != "WEBP") {
            return null
        }
        val frames = mutableListOf<AnimatedWebP.Frame>()
        var pos = 12
        while (pos + 8 <= data.size) {
            val chunkTag = tag(data, pos)
            val size = le32(data, pos + 4)
            val start = pos + 8
            if (size < 0 || start + size > data.size) return null
            if (chunkTag == "ANMF") {
                if (size < 16) return null
                val duration = le24(data, start + 12)
                val chunks = mutableListOf<Pair<String, ByteArray>>()
                var inner = start + 16
                val end = start + size
                while (inner + 8 <= end) {
                    val innerTag = tag(data, inner)
                    val innerSize = le32(data, inner + 4)
                    val innerStart = inner + 8
                    if (innerSize < 0 || innerStart + innerSize > end) return null
                    if (innerTag == "ALPH" || innerTag == "VP8 " || innerTag == "VP8L") {
                        chunks.add(
                            innerTag to data.copyOfRange(innerStart, innerStart + innerSize)
                        )
                    }
                    inner = innerStart + innerSize + (innerSize % 2)
                }
                if (chunks.none { it.first == "VP8 " || it.first == "VP8L" }) return null
                frames.add(AnimatedWebP.Frame(chunks, duration))
            }
            pos = start + size + (size % 2)
        }
        return frames.ifEmpty { null }
    }

    /** One emoji only, no commas or stray text, never blank. */
    fun sanitizeEmoji(raw: String): String {
        val cleaned = raw.replace(",", " ").trim()
        if (cleaned.isEmpty()) return "🙂"
        val iterator = BreakIterator.getCharacterInstance()
        iterator.setText(cleaned)
        val end = iterator.next()
        val first = if (end == BreakIterator.DONE) cleaned else cleaned.substring(0, end)
        // A plain letter or digit is not an emoji tag WhatsApp accepts.
        return if (first.any { it.code >= 0x2000 }) first else "🙂"
    }

    fun sanitizeName(raw: String, fallback: String): String {
        val cleaned = raw.trim().replace(Regex("\\s+"), " ")
        return cleaned.ifBlank { fallback }.take(128)
    }

    /** Every reason WhatsApp would reject this pack, in plain words. */
    fun problems(pack: SavedPack): List<String> {
        val found = mutableListOf<String>()
        if (pack.stickers.size !in 3..30) {
            found.add(
                "Pack has ${pack.stickers.size} stickers, WhatsApp needs 3 to 30"
            )
        }
        if (pack.name.isBlank() || pack.name.length > 128) {
            found.add("Pack name must be 1 to 128 characters")
        }
        if (pack.publisher.isBlank() || pack.publisher.length > 128) {
            found.add("Publisher name must be 1 to 128 characters")
        }
        if (!pack.id.matches(Regex("[A-Za-z0-9_\\-. ]{1,127}"))) {
            found.add("Pack identifier has characters WhatsApp does not accept")
        }
        val seen = mutableSetOf<String>()
        for ((index, sticker) in pack.stickers.withIndex()) {
            val label = "Sticker ${index + 1} (${sticker.file})"
            if (!seen.add(sticker.file)) {
                found.add("$label: duplicate file name in the pack")
            }
            if (!sticker.file.endsWith(".webp", ignoreCase = true)) {
                found.add("$label: file name must end in .webp")
            }
            if (sticker.emoji.isBlank() || sticker.emoji.contains(",")) {
                found.add("$label: emoji tag is missing or invalid")
            }
            val file = File(pack.dir, sticker.file)
            if (!file.exists()) {
                found.add("$label: file is missing")
                continue
            }
            val maxBytes = if (pack.animated) ANIMATED_MAX_BYTES else STATIC_MAX_BYTES
            if (file.length() > maxBytes) {
                found.add(
                    "$label: ${file.length() / 1024} KB, over the " +
                        "${maxBytes / 1024} KB limit"
                )
            }
            val info = inspectWebP(file.readBytes())
            if (info.problem != null) {
                found.add("$label: ${info.problem}")
                continue
            }
            if (info.width != 512 || info.height != 512) {
                found.add("$label: is ${info.width}x${info.height}, must be 512x512")
            }
            if (pack.animated && !info.animated) {
                found.add(
                    "$label: pack is animated but this sticker is a still image"
                )
            }
            if (!pack.animated && info.animated) {
                found.add(
                    "$label: pack is static but this sticker is animated"
                )
            }
            if (info.animated) {
                if (info.frameCount < 2) {
                    found.add("$label: animation has only ${info.frameCount} frame")
                }
                if (info.totalMs > MAX_ANIMATION_MS) {
                    found.add(
                        "$label: animation is ${info.totalMs / 1000.0} seconds, " +
                            "over the 10 second limit"
                    )
                }
                if (info.minFrameMs in 1 until MIN_FRAME_MS) {
                    found.add(
                        "$label: a frame lasts ${info.minFrameMs} ms, " +
                            "under the 8 ms minimum"
                    )
                }
            }
        }
        val tray = File(pack.dir, pack.trayIcon)
        if (!tray.exists()) {
            found.add("Pack icon is missing")
        } else {
            if (tray.length() > TRAY_MAX_BYTES) {
                found.add("Pack icon is ${tray.length() / 1024} KB, over the 50 KB limit")
            }
            val head = tray.readBytes().take(24).toByteArray()
            val isPng = head.size >= 24 &&
                head[0] == 0x89.toByte() && head[1] == 'P'.code.toByte() &&
                head[2] == 'N'.code.toByte() && head[3] == 'G'.code.toByte()
            if (!isPng) {
                found.add("Pack icon is not a PNG")
            } else {
                // PNG IHDR stores width/height big-endian at 16/20.
                val width = ((head[16].toInt() and 0xFF) shl 24) or
                    ((head[17].toInt() and 0xFF) shl 16) or
                    ((head[18].toInt() and 0xFF) shl 8) or
                    (head[19].toInt() and 0xFF)
                val height = ((head[20].toInt() and 0xFF) shl 24) or
                    ((head[21].toInt() and 0xFF) shl 16) or
                    ((head[22].toInt() and 0xFF) shl 8) or
                    (head[23].toInt() and 0xFF)
                if (width != 96 || height != 96) {
                    found.add("Pack icon is ${width}x$height, must be 96x96")
                }
            }
        }
        return found
    }

    /** Per-sticker measurements for the error log. */
    fun diagnostics(pack: SavedPack): String {
        val out = StringBuilder()
        out.appendLine("Pack: ${pack.name} (${pack.id})")
        out.appendLine(
            "Type: ${if (pack.animated) "animated" else "static"}, " +
                "stickers: ${pack.stickers.size}, publisher: ${pack.publisher}"
        )
        val tray = File(pack.dir, pack.trayIcon)
        out.appendLine(
            "Tray icon: ${pack.trayIcon}, " +
                if (tray.exists()) "${tray.length()} bytes" else "missing"
        )
        for ((index, sticker) in pack.stickers.withIndex()) {
            val file = File(pack.dir, sticker.file)
            if (!file.exists()) {
                out.appendLine("${index + 1}. ${sticker.file}: missing")
                continue
            }
            val info = inspectWebP(file.readBytes())
            out.appendLine(
                "${index + 1}. ${sticker.file}: ${file.length()} bytes, " +
                    "${info.width}x${info.height}, " +
                    if (info.animated) {
                        "animated, ${info.frameCount} frames, " +
                            "${info.totalMs} ms, shortest frame ${info.minFrameMs} ms"
                    } else {
                        "static"
                    } +
                    ", emoji '${sticker.emoji}'" +
                    (info.problem?.let { ", problem: $it" } ?: "")
            )
        }
        val found = problems(pack)
        out.appendLine(
            if (found.isEmpty()) {
                "StickShift check: no problem found in this pack."
            } else {
                "StickShift check found:\n" + found.joinToString("\n") { "- $it" }
            }
        )
        return out.toString()
    }
}
