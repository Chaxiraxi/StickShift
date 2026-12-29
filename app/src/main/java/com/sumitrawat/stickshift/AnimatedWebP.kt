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

import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Builds an animated WebP file from still WebP frames.
 *
 * Android can encode a single WebP frame but has no animated WebP
 * encoder, so the container is assembled by hand here: a VP8X header
 * with the animation flag, an ANIM chunk, then one ANMF chunk per
 * frame holding that frame's ALPH/VP8 bitstream. This file has no
 * Android dependencies so the muxing can be tested on its own.
 */
object AnimatedWebP {

    /** One frame: the ALPH (optional) and VP8/VP8L chunks of a still WebP. */
    class Frame(val chunks: List<Pair<String, ByteArray>>, val durationMs: Int)

    /**
     * Pulls the image chunks out of a still WebP file. A simple lossy
     * file is just a VP8 chunk; one with transparency is wrapped in
     * VP8X with an ALPH chunk in front of the VP8 chunk.
     */
    fun frameChunks(webp: ByteArray): List<Pair<String, ByteArray>> {
        if (webp.size < 20 || String(webp, 0, 4) != "RIFF" ||
            String(webp, 8, 4) != "WEBP"
        ) {
            throw IOException("Encoded frame is not a WebP file")
        }
        val chunks = mutableListOf<Pair<String, ByteArray>>()
        var pos = 12
        while (pos + 8 <= webp.size) {
            val tag = String(webp, pos, 4)
            val size = readLe32(webp, pos + 4)
            val start = pos + 8
            if (size < 0 || start + size > webp.size) break
            if (tag == "ALPH" || tag == "VP8 " || tag == "VP8L") {
                chunks.add(tag to webp.copyOfRange(start, start + size))
            }
            pos = start + size + (size % 2)
        }
        if (chunks.none { it.first == "VP8 " || it.first == "VP8L" }) {
            throw IOException("Encoded frame has no image data")
        }
        return chunks
    }

    fun hasAlpha(frames: List<Frame>): Boolean =
        frames.any { frame -> frame.chunks.any { it.first == "ALPH" } }

    /** Muxes frames into one animated WebP of the given canvas size. */
    fun mux(width: Int, height: Int, frames: List<Frame>): ByteArray {
        if (frames.isEmpty()) throw IOException("No frames to mux")
        val body = ByteArrayOutputStream()
        body.write("WEBP".toByteArray(Charsets.US_ASCII))

        // VP8X: feature flags, then canvas size minus one.
        val vp8x = ByteArrayOutputStream()
        var flags = 0x02 // animation
        if (hasAlpha(frames)) flags = flags or 0x10 // alpha
        vp8x.write(flags)
        vp8x.write(byteArrayOf(0, 0, 0))
        writeLe24(vp8x, width - 1)
        writeLe24(vp8x, height - 1)
        writeChunk(body, "VP8X", vp8x.toByteArray())

        // ANIM: background colour (transparent) and loop count (0 = forever).
        val anim = ByteArrayOutputStream()
        anim.write(byteArrayOf(0, 0, 0, 0))
        anim.write(0)
        anim.write(0)
        writeChunk(body, "ANIM", anim.toByteArray())

        for (frame in frames) {
            val anmf = ByteArrayOutputStream()
            // Frame position is stored divided by two; ours is at 0,0.
            writeLe24(anmf, 0)
            writeLe24(anmf, 0)
            writeLe24(anmf, width - 1)
            writeLe24(anmf, height - 1)
            // WhatsApp wants every frame to last at least 8 ms.
            writeLe24(anmf, frame.durationMs.coerceIn(8, 0xFFFFFF))
            // Flags: dispose to background after the frame, no blending
            // with the previous frame, because every frame is a full
            // picture on its own.
            anmf.write(0x03)
            for ((tag, data) in frame.chunks) {
                writeChunk(anmf, tag, data)
            }
            writeChunk(body, "ANMF", anmf.toByteArray())
        }

        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        writeLe32(out, body.size())
        out.write(body.toByteArray())
        return out.toByteArray()
    }

    private fun writeChunk(out: ByteArrayOutputStream, tag: String, data: ByteArray) {
        out.write(tag.toByteArray(Charsets.US_ASCII))
        writeLe32(out, data.size)
        out.write(data)
        if (data.size % 2 == 1) out.write(0)
    }

    private fun writeLe24(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value shr 8) and 0xFF)
        out.write((value shr 16) and 0xFF)
    }

    private fun writeLe32(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value shr 8) and 0xFF)
        out.write((value shr 16) and 0xFF)
        out.write((value shr 24) and 0xFF)
    }

    private fun readLe32(data: ByteArray, offset: Int): Int =
        (data[offset].toInt() and 0xFF) or
            ((data[offset + 1].toInt() and 0xFF) shl 8) or
            ((data[offset + 2].toInt() and 0xFF) shl 16) or
            ((data[offset + 3].toInt() and 0xFF) shl 24)
}
