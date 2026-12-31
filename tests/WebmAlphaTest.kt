package com.sumitrawat.stickshift

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

// Export the auxiliary VP9 packets as IVF for independent decoding with libvpx.
fun main(args: Array<String>) {
    val packets = WebmAlpha.read(File(args[0]))
    check(packets.size == 10)
    check(WebmAlpha.read(File(args[1])).isEmpty())
    File(args[2]).outputStream().use { out ->
        val header = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
        header.put("DKIF".toByteArray()).putShort(0).putShort(32).put("VP90".toByteArray())
        header.putShort(128).putShort(96).putInt(10).putInt(1).putInt(packets.size).putInt(0)
        out.write(header.array())
        packets.forEachIndexed { i, packet ->
            out.write(ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(packet.size).putLong(i.toLong()).array())
            out.write(packet)
        }
    }
}
