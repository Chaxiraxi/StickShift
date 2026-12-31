package com.sumitrawat.stickshift

import java.io.IOException
import java.nio.ByteBuffer

// Standalone JVM regression test. Compile together with ChromaPlane.kt.
fun main() {
    for (limit in listOf(131053, 131067)) {
        val data = ByteBuffer.allocateDirect(131072)
        data.limit(limit)
        data.put(limit - 1, 42)
        val plane = ChromaPlane(data, 512, 2)
        val col = (limit + 1 - 255 * 512) / 2
        check(plane.sample(255, col) == 42 - 128)
        check(runCatching { plane.sample(255, col + 1) }.exceptionOrNull() is IOException)
    }
    val bytes = ByteBuffer.wrap(byteArrayOf(0, 1, 22, 2, 33, 3, 44, 4, 55))
    bytes.position(1)
    check(ChromaPlane(bytes, 4, 2).sample(1, 1) == 4 - 128)
    bytes.limit(7)
    check(ChromaPlane(bytes, 4, 2).sample(1, 1) == 3 - 128)
    check(ChromaPlane(bytes, 4, 1).sample(1, 2) == 44 - 128)
    check(runCatching { ChromaPlane(bytes, 4, 2).sample(2, 0) }.exceptionOrNull() is IOException)
    check(runCatching { ChromaPlane(ByteBuffer.allocate(0), 4, 1) }.exceptionOrNull() is IOException)
    println("Chroma tests passed")
}
