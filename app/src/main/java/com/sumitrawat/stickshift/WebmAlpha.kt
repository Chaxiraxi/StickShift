package com.sumitrawat.stickshift

import java.io.File
import java.io.IOException

/** Telegram stickers are single-track WebM. BlockAdditional ID 1 carries VP9 alpha. */
internal class WebmAlpha(private val bytes: ByteArray) {
    companion object {
        fun read(file: File): List<ByteArray> {
            // Keep the extra in-memory copy bounded, including on malformed inputs.
            if (file.length() !in 1L..4_194_304L) return emptyList()
            return try {
                WebmAlpha(file.readBytes()).packets()
            } catch (_: IOException) {
                emptyList()
            }
        }
    }

    private var pos = 0
    private fun invalid(): Nothing = throw IOException("Unsupported WebM sticker structure")
    private fun octet(end: Int): Int {
        if (pos >= end) invalid()
        return bytes[pos++].toInt() and 255
    }

    private fun vint(end: Int, id: Boolean = false): Long {
        val first = octet(end)
        val marker = Integer.highestOneBit(first)
        if (marker == 0) invalid()
        val extra = Integer.numberOfLeadingZeros(marker) - 24
        if (id && extra > 3) invalid()
        var value = (if (id) first else first xor marker).toLong()
        repeat(extra) { value = (value shl 8) or octet(end).toLong() }
        return if (!id && value == (1L shl (7 * (extra + 1))) - 1) -1 else value
    }

    private fun children(end: Int, visit: (Int, Int) -> Unit) {
        while (pos < end) {
            val id = vint(end, true).toInt()
            val size = vint(end)
            val limit = when {
                size == -1L && (id == 0x18538067 || id == 0x1F43B675) -> end
                size < 0 || size > end - pos -> invalid()
                else -> pos + size.toInt()
            }
            visit(id, limit)
            pos = limit
        }
    }

    fun packets(): List<ByteArray> {
        val result = mutableListOf<ByteArray>()
        var track: Long? = null
        children(bytes.size) { root, segmentEnd ->
            if (root == 0x18538067) children(segmentEnd) { element, clusterEnd ->
                if (element == 0x1F43B675) children(clusterEnd) { block, end ->
                    // Reject mixed streams rather than offsetting masks by a frame.
                    if (block == 0xA3 || block == 0x1F43B675) invalid()
                    if (block == 0xA0) {
                        var seen = false
                        var mask: ByteArray? = null
                        children(end) { field, stop ->
                            when (field) {
                                0xA1 -> {
                                    val number = vint(stop)
                                    if (seen || number <= 0 || (track != null && track != number)) invalid()
                                    track = number
                                    seen = true
                                    octet(stop); octet(stop) // signed timecode
                                    if (octet(stop) and 6 != 0 || pos == stop) invalid() // lacing
                                }
                                0x75A1 -> children(stop) { more, moreEnd ->
                                    if (more == 0xA6) {
                                        var addId = 1L
                                        var payload: ByteArray? = null
                                        children(moreEnd) { tag, last ->
                                            if (tag == 0xEE) {
                                                if (last - pos !in 1..8) invalid()
                                                addId = 0
                                                while (pos < last) addId = (addId shl 8) or octet(last).toLong()
                                            }
                                            if (tag == 0xA5 && last > pos) payload = bytes.copyOfRange(pos, last)
                                        }
                                        if (addId == 1L) mask = payload
                                    }
                                }
                            }
                        }
                        if (!seen || result.size >= 300) invalid()
                        result.add(mask ?: invalid())
                    }
                }
            }
        }
        return result
    }
}
