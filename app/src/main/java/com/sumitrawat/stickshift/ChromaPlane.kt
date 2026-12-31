package com.sumitrawat.stickshift

import java.io.IOException
import java.nio.ByteBuffer

/** Read one YUV_420_888 chroma component, never the interleaved neighbour. */
internal class ChromaPlane(
    private val data: ByteBuffer,
    private val rowStride: Int,
    private val pixelStride: Int
) {
    init {
        if (rowStride <= 0 || pixelStride <= 0 || !data.hasRemaining()) {
            throw IOException("Invalid video chroma plane")
        }
    }

    fun sample(row: Int, col: Int): Int {
        val offset = col * pixelStride
        val start = data.position() + row * rowStride
        val index = start + offset
        val value = when {
            offset >= rowStride -> throw IOException("Invalid chroma row width")
            index < data.limit() -> data.get(index)
            // Some codecs omit the last sample. Extend the same component
            // by one pixel, without crossing the row or reading padding.
            col > 0 && index - pixelStride < data.limit() -> data.get(index - pixelStride)
            else -> throw IOException("Truncated video chroma plane")
        }
        return (value.toInt() and 0xff) - 128
    }
}
