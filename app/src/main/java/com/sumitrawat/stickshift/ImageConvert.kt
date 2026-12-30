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
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.IOException

object ImageConvert {

    private fun decode(bytes: ByteArray): Bitmap =
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: throw IOException("Could not read this sticker image")

    /** Fits the artwork into a transparent square canvas, centred. */
    fun fitToCanvas(source: Bitmap, size: Int, margin: Int): Bitmap {
        val canvasBitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(canvasBitmap)
        val available = (size - margin * 2).toFloat()
        val scale = minOf(available / source.width, available / source.height)
        val width = source.width * scale
        val height = source.height * scale
        val left = (size - width) / 2f
        val top = (size - height) / 2f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(source, null, RectF(left, top, left + width, top + height), paint)
        return canvasBitmap
    }

    fun encodeWebP(bitmap: Bitmap, quality: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }
        bitmap.compress(format, quality, out)
        return out.toByteArray()
    }

    /** WhatsApp static sticker: exactly 512x512 WebP, at most 100 KB. */
    fun toWhatsAppSticker(bytes: ByteArray): ByteArray =
        toWhatsAppSticker(decode(bytes))

    fun toWhatsAppSticker(source: Bitmap): ByteArray {
        var margin = 16
        while (margin < 224) {
            val canvasBitmap = fitToCanvas(source, 512, margin)
            var quality = 90
            while (quality >= 5) {
                val encoded = encodeWebP(canvasBitmap, quality)
                if (encoded.size <= PackCheck.STATIC_MAX_BYTES) return encoded
                quality -= if (quality > 20) 10 else 5
            }
            // Still too big at low quality, so draw the artwork smaller
            // inside the same 512x512 canvas and try again.
            margin += 32
        }
        throw IOException("This sticker could not be compressed under 100 KB")
    }

    /**
     * Turns a still image into a legal animated sticker (the same
     * frame twice) for packs WhatsApp expects to be all animated.
     * A still sticker inside an animated pack rejects the whole pack.
     */
    fun toAnimatedSticker(bytes: ByteArray): ByteArray {
        val still = toWhatsAppSticker(bytes)
        val chunks = AnimatedWebP.frameChunks(still)
        return AnimatedWebP.mux(
            512, 512,
            listOf(
                AnimatedWebP.Frame(chunks, 500),
                AnimatedWebP.Frame(chunks, 500)
            )
        )
    }

    /** WhatsApp tray icon: 96x96 PNG, at most 50 KB. */
    fun toTrayIcon(bytes: ByteArray): ByteArray = toTrayIcon(decode(bytes))

    fun toTrayIcon(source: Bitmap): ByteArray {
        var margin = 4
        while (margin < 44) {
            val canvasBitmap = fitToCanvas(source, 96, margin)
            val out = ByteArrayOutputStream()
            canvasBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            val encoded = out.toByteArray()
            if (encoded.size <= 50 * 1024) return encoded
            // PNG has no quality setting, so draw the artwork smaller.
            margin += 8
        }
        throw IOException("Could not create the pack icon")
    }

    fun thumbnail(bytes: ByteArray, size: Int = 160): Bitmap? {
        val source = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        return fitToCanvas(source, size, 6)
    }

    fun thumbnail(source: Bitmap, size: Int = 160): Bitmap =
        fitToCanvas(source, size, 6)
}
