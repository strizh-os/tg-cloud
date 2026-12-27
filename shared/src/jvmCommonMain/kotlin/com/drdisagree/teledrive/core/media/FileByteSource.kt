package com.drdisagree.teledrive.core.media

import java.io.File
import java.io.RandomAccessFile

class FileByteSource(file: File) : MediaByteSource {

    private val input = RandomAccessFile(file, "r")

    override suspend fun size(): Long = input.length()

    override suspend fun read(position: Long, count: Int): ByteArray {
        input.seek(position)
        val buffer = ByteArray(count)
        val read = input.read(buffer)
        return if (read <= 0) ByteArray(0) else buffer.copyOf(read)
    }

    override fun close() = input.close()
}
