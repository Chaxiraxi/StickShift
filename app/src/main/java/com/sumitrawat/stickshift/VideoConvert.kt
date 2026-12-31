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

import android.graphics.Bitmap
import android.media.Image
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import java.io.File
import java.io.IOException

/**
 * Converts a Telegram video sticker (WebM, VP9) into an animated
 * WebP that WhatsApp accepts: 512x512, at most 500 KB.
 *
 * Frames are decoded with MediaCodec into plain buffers (no
 * Surface), turned into bitmaps, encoded one by one as still WebP,
 * and muxed into an animated WebP by [AnimatedWebP].
 *
 * Decode the auxiliary VP9 stream first, then pair its unscaled
 * luma samples with colour frames by presentation timestamp.
 */
object VideoConvert {

    private const val MAX_BYTES = 500 * 1024
    private const val MAX_FPS = 20

    private class DecodedFrame(val bitmap: Bitmap, val ptsMs: Long)

    /** First frame of the video, for thumbnails and the tray icon. */
    fun firstFrame(file: File): Bitmap? {
        try {
            val packets = WebmAlpha.read(file)
            if (packets.isNotEmpty()) return decodeFrames(file, packets, true).firstOrNull()?.bitmap
        } catch (_: Exception) {
            // Still allow a platform thumbnail if the auxiliary stream fails.
        }
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } catch (e: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (e: Exception) {
                // Nothing to clean up if release itself fails.
            }
        }
    }

    /**
     * Converts the WebM file to animated WebP bytes.
     * [onProgress] gets short status lines for the UI.
     */
    fun toAnimatedSticker(file: File, onProgress: (String) -> Unit): ByteArray {
        onProgress("Decoding video sticker...")
        val frames = decodeFrames(file)
        if (frames.isEmpty()) throw IOException("Could not decode this video sticker")
        val durations = frameDurations(frames)

        // Try full quality first, then trade frame rate, quality and
        // artwork size until the file fits WhatsApp's 500 KB limit.
        // The canvas always stays 512x512.
        data class Attempt(val quality: Int, val step: Int, val margin: Int)
        val attempts = listOf(
            Attempt(80, 1, 16),
            Attempt(65, 1, 16),
            Attempt(55, 2, 16),
            Attempt(45, 2, 32),
            Attempt(35, 3, 48),
            Attempt(30, 4, 64),
            Attempt(22, 6, 80),
            Attempt(15, 8, 96)
        )
        for ((index, attempt) in attempts.withIndex()) {
            onProgress("Encoding animated sticker (try ${index + 1})...")
            val picked = frames.indices.filter { it % attempt.step == 0 }
            val animatedFrames = picked.map { frameIndex ->
                val canvas = ImageConvert.fitToCanvas(
                    frames[frameIndex].bitmap, 512, attempt.margin
                )
                val still = ImageConvert.encodeWebP(canvas, attempt.quality)
                canvas.recycle()
                var duration = 0
                for (j in frameIndex until minOf(frameIndex + attempt.step, frames.size)) {
                    duration += durations[j]
                }
                AnimatedWebP.Frame(
                    AnimatedWebP.frameChunks(still),
                    duration.coerceAtLeast(8)
                )
            }
            val muxed = AnimatedWebP.mux(512, 512, animatedFrames)
            if (muxed.size <= MAX_BYTES) {
                // Final pass through the same timing rules WhatsApp
                // checks, so a long video can never slip through.
                return PackCheck.rebuildAnimated(muxed, MAX_BYTES) ?: muxed
            }
        }
        throw IOException("This video sticker could not be compressed under 500 KB")
    }

    private fun frameDurations(frames: List<DecodedFrame>): List<Int> {
        return frames.mapIndexed { index, frame ->
            val next = frames.getOrNull(index + 1)
            val duration = if (next != null) {
                (next.ptsMs - frame.ptsMs).toInt()
            } else if (index > 0) {
                (frame.ptsMs - frames[index - 1].ptsMs).toInt()
            } else {
                100
            }
            duration.coerceIn(8, 1000)
        }
    }

    private class Mask(val width: Int, val height: Int, val alpha: ByteArray)

    private fun readMask(image: Image): Mask {
        val crop = image.cropRect
        val plane = image.planes[0]
        val data = plane.buffer
        val width = crop.width()
        val height = crop.height()
        if (width !in 1..512 || height !in 1..512) throw IOException("Invalid sticker mask size")
        val alpha = ByteArray(width * height)
        for (row in 0 until height) {
            val start = data.position() + (row + crop.top) * plane.rowStride
            for (col in 0 until width) {
                alpha[row * width + col] = data.get(start + (col + crop.left) * plane.pixelStride)
            }
        }
        return Mask(width, height, alpha)
    }

    private fun decodeFrames(
        file: File,
        packets: List<ByteArray> = WebmAlpha.read(file),
        firstOnly: Boolean = false
    ): List<DecodedFrame> {
        val masks = mutableMapOf<Long, Mask>()
        if (packets.isNotEmpty()) {
            try {
                decodeTrack(file, packets, firstOnly) { image, pts ->
                    masks[pts] = readMask(image)
                }
            } catch (e: Exception) {
                android.util.Log.w("StickShift", "Could not decode VP9 alpha, using colour only", e)
                masks.clear()
            }
        }
        val frames = mutableListOf<DecodedFrame>()
        decodeTrack(file, emptyList(), firstOnly) { image, pts ->
            frames.add(DecodedFrame(imageToBitmap(image, masks.remove(pts)), pts / 1000))
        }
        return frames
    }

    private fun decodeTrack(
        file: File,
        packets: List<ByteArray>,
        firstOnly: Boolean,
        onFrame: (Image, Long) -> Unit
    ) {
        var packetIndex = 0
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(file.absolutePath)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val trackFormat = extractor.getTrackFormat(i)
                val mime = trackFormat.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) {
                    trackIndex = i
                    format = trackFormat
                    break
                }
            }
            if (trackIndex < 0 || format == null) {
                throw IOException("No video track in this sticker")
            }
            extractor.selectTrack(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME)
                ?: throw IOException("Unknown video format in this sticker")
            if (packets.isNotEmpty() && mime != MediaFormat.MIMETYPE_VIDEO_VP9) {
                throw IOException("Expected VP9 alpha")
            }
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()


            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var nextKeepMs = 0L
            val keepEveryMs = 1000L / MAX_FPS
            var guard = 0
            while (!outputDone) {
                if (++guard > 20000) throw IOException("Video decoding took too long")
                if (!inputDone) {
                    val inputIndex = codec.dequeueInputBuffer(10000)
                    if (inputIndex >= 0) {
                        val buffer = codec.getInputBuffer(inputIndex)
                            ?: throw IOException("Missing decoder input buffer")
                        // Use the original extractor clock for both passes, including
                        // skipped frames, since later VP9 packets depend on them.
                        val size = when {
                            packets.isEmpty() -> extractor.readSampleData(buffer, 0)
                            extractor.sampleTime < 0 -> -1
                            else -> {
                                val packet = packets.getOrNull(packetIndex++)
                                    ?: throw IOException("Missing VP9 alpha packet")
                                buffer.clear()
                                buffer.put(packet)
                                packet.size
                            }
                        }
                        if (size < 0) {
                            codec.queueInputBuffer(
                                inputIndex, 0, 0, 0,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(
                                inputIndex, 0, size, extractor.sampleTime, 0
                            )
                            extractor.advance()
                        }
                    }
                }
                val outputIndex = codec.dequeueOutputBuffer(info, 10000)
                when {
                    outputIndex >= 0 -> {
                        try {
                            val ptsMs = info.presentationTimeUs / 1000
                            if (info.size > 0 && ptsMs >= nextKeepMs &&
                                ptsMs < PackCheck.MAX_ANIMATION_MS
                            ) {
                                codec.getOutputImage(outputIndex)?.use { image ->
                                    onFrame(image, info.presentationTimeUs)
                                    nextKeepMs = ptsMs + keepEveryMs
                                    if (firstOnly) return
                                }
                            }
                        } finally {
                            codec.releaseOutputBuffer(outputIndex, false)
                        }
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            outputDone = true
                        }
                    }
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        // Nothing to do, frames are read from output images.
                    }
                }
            }
        } finally {
            try {
                codec?.stop()
            } catch (e: Exception) {
                // Decoder may already be stopped after an error.
            }
            codec?.release()
            extractor.release()
        }
    }

    /** Converts a YUV_420_888 decoder image to an ARGB bitmap. */
    private fun imageToBitmap(image: Image, mask: Mask?): Bitmap {
        val crop = image.cropRect
        val width = crop.width()
        val height = crop.height()
        val planes = image.planes
        if (planes.size < 3) throw IOException("Unexpected video frame format")
        val yPlane = planes[0]
        val yBuffer = yPlane.buffer
        val cb = planes[1].run { ChromaPlane(buffer, rowStride, pixelStride) }
        val cr = planes[2].run { ChromaPlane(buffer, rowStride, pixelStride) }
        val alpha = mask?.takeIf { it.width == width && it.height == height }?.alpha
        val pixels = IntArray(width * height)
        for (row in 0 until height) {
            val yRow = (crop.top + row) * yPlane.rowStride
            val uvRow = (crop.top + row) / 2
            for (col in 0 until width) {
                val y = (yBuffer.get(yRow + crop.left + col).toInt() and 0xFF) - 16
                val uvCol = (crop.left + col) / 2
                val u = cb.sample(uvRow, uvCol)
                val v = cr.sample(uvRow, uvCol)
                // BT.601 limited range conversion.
                val r = (1.164 * y + 1.596 * v).toInt().coerceIn(0, 255)
                val g = (1.164 * y - 0.813 * v - 0.391 * u).toInt().coerceIn(0, 255)
                val b = (1.164 * y + 2.018 * u).toInt().coerceIn(0, 255)
                val i = row * width + col
                val opacity = alpha?.get(i)?.toInt() ?: 255
                pixels[i] = (opacity shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        return bitmap
    }
}
