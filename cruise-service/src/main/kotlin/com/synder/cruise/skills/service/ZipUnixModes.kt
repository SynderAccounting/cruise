package com.synder.cruise.skills.service

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * The Unix mode of each entry of a zip archive that was made on Unix, read from the archive's central directory — the one
 * place a zip keeps it, and one `java.util.zip` does not read: whether an entry is a symbolic link, and whether a file is
 * executable. Zip64 archives are read too. Names are decoded as UTF-8, as `ZipFile` decodes them.
 */
internal object ZipUnixModes {
    private const val END_SIGNATURE = 0x06054b50
    private const val END_SIZE = 22
    private const val MAX_COMMENT = 0xFFFF
    private const val ZIP64_LOCATOR_SIGNATURE = 0x07064b50
    private const val ZIP64_LOCATOR_SIZE = 20
    private const val ZIP64_END_SIGNATURE = 0x06064b50
    private const val ENTRY_SIGNATURE = 0x02014b50
    private const val ENTRY_SIZE = 46

    /** The largest central directory read: twenty thousand entries with long names stay far below it. */
    private const val MAX_DIRECTORY: Long = 32L * 1024 * 1024

    private const val HOST_UNIX = 3
    private const val HOST_MAC = 19
    private const val SHORT_MASK = 0xFFFF
    private const val INT_MASK = 0xFFFFFFFFL

    /** Each entry's name and mode for the entries made on Unix; an entry made elsewhere is absent. Throws [IOException] for a broken archive. */
    fun of(archive: Path): Map<String, Int> =
        FileChannel.open(archive, StandardOpenOption.READ).use { channel ->
            val (offset, size) = directoryOf(channel)
            if (size > MAX_DIRECTORY || offset + size > channel.size()) throw IOException("the archive's central directory is out of bounds")
            val directory = read(channel, offset, size.toInt())
            entriesOf(directory)
        }

    /** Where the central directory starts and how long it is, from the end record — or its Zip64 one. */
    private fun directoryOf(channel: FileChannel): Pair<Long, Long> {
        val length = channel.size()
        val tail = minOf(length, (END_SIZE + MAX_COMMENT).toLong()).toInt()
        val buffer = read(channel, length - tail, tail)
        val end = (tail - END_SIZE downTo 0).firstOrNull { buffer.getInt(it) == END_SIGNATURE } ?: throw IOException("no end record")
        val size = buffer.getInt(end + 12).toLong() and INT_MASK
        val offset = buffer.getInt(end + 16).toLong() and INT_MASK
        if (offset != INT_MASK && size != INT_MASK) return offset to size
        val locatorAt = length - tail + end - ZIP64_LOCATOR_SIZE
        if (locatorAt < 0) throw IOException("no Zip64 locator")
        val locator = read(channel, locatorAt, ZIP64_LOCATOR_SIZE)
        if (locator.getInt(0) != ZIP64_LOCATOR_SIGNATURE) throw IOException("no Zip64 locator")
        val zip64At = locator.getLong(8)
        if (zip64At < 0 || zip64At + 56 > length) throw IOException("the Zip64 end record is out of bounds")
        val zip64 = read(channel, zip64At, 56)
        if (zip64.getInt(0) != ZIP64_END_SIGNATURE) throw IOException("no Zip64 end record")
        val zip64Offset = zip64.getLong(48)
        val zip64Size = zip64.getLong(40)
        // Unsigned in the format, read as signed: past Long.MAX_VALUE is past any archive.
        if (zip64Offset < 0 || zip64Size < 0) throw IOException("the Zip64 end record names a central directory out of bounds")
        return zip64Offset to zip64Size
    }

    private fun entriesOf(directory: ByteBuffer): Map<String, Int> {
        val modes = mutableMapOf<String, Int>()
        var at = 0
        while (at + ENTRY_SIZE <= directory.limit()) {
            if (directory.getInt(at) != ENTRY_SIGNATURE) break
            val host = (directory.getShort(at + 4).toInt() and SHORT_MASK) ushr 8
            val nameLength = directory.getShort(at + 28).toInt() and SHORT_MASK
            val extraLength = directory.getShort(at + 30).toInt() and SHORT_MASK
            val commentLength = directory.getShort(at + 32).toInt() and SHORT_MASK
            val mode = directory.getInt(at + 38) ushr 16
            if (at + ENTRY_SIZE + nameLength > directory.limit()) throw IOException("an entry's name runs past the central directory")
            val name = ByteArray(nameLength).also { directory.get(at + ENTRY_SIZE, it) }.toString(Charsets.UTF_8)
            if ((host == HOST_UNIX || host == HOST_MAC) && mode != 0) modes.merge(name, mode) { first, _ -> first }
            at += ENTRY_SIZE + nameLength + extraLength + commentLength
        }
        return modes
    }

    private fun read(
        channel: FileChannel,
        position: Long,
        size: Int,
    ): ByteBuffer {
        val buffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        var read = 0
        while (read < size) {
            val n = channel.read(buffer, position + read)
            if (n < 0) throw IOException("the archive ends early")
            read += n
        }
        return buffer.flip()
    }
}
