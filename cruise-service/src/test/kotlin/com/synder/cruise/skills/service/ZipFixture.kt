package com.synder.cruise.skills.service

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Zip archives for the tests, as `zip` on a Unix machine writes them: each entry made on Unix with its file mode in the
 * central directory — a regular file, a directory, or a symbolic link whose content is its target. `ZipOutputStream` writes
 * no mode, so the central directory is patched after.
 */
class ZipFixture {
    private val entries = mutableListOf<Triple<String, ByteArray, Int>>()

    fun file(
        name: String,
        text: String,
        mode: Int = REGULAR or "644".toInt(OCTAL),
    ) = apply { entries += Triple(name, text.toByteArray(), mode) }

    fun executable(
        name: String,
        text: String,
    ) = file(name, text, REGULAR or "755".toInt(OCTAL))

    fun directory(name: String) = apply { entries += Triple(name.trimEnd('/') + "/", ByteArray(0), DIRECTORY or "755".toInt(OCTAL)) }

    fun link(
        name: String,
        target: String,
    ) = apply { entries += Triple(name, target.toByteArray(), LINK or "777".toInt(OCTAL)) }

    fun bytes(): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, content, _) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content)
                zip.closeEntry()
            }
        }
        return withModes(out.toByteArray())
    }

    /** [zip] with each central directory entry marked as made on Unix, with its mode in the upper half of its external attributes. */
    private fun withModes(zip: ByteArray): ByteArray {
        val buffer = ByteBuffer.wrap(zip).order(ByteOrder.LITTLE_ENDIAN)
        val end = zip.size - END_RECORD_SIZE
        check(buffer.getInt(end) == END_SIGNATURE) { "a zip with a comment is not what this fixture writes" }
        var at = buffer.getInt(end + END_DIRECTORY_OFFSET)
        for ((_, _, mode) in entries) {
            check(buffer.getInt(at) == ENTRY_SIGNATURE) { "no central directory entry at $at" }
            buffer.putShort(at + MADE_BY, (UNIX shl 8 or VERSION).toShort())
            buffer.putInt(at + EXTERNAL_ATTRIBUTES, mode shl 16)
            val lengths = buffer.getShort(at + NAME_LENGTH) + buffer.getShort(at + EXTRA_LENGTH) + buffer.getShort(at + COMMENT_LENGTH)
            at += ENTRY_HEADER_SIZE + lengths
        }
        return zip
    }

    private companion object {
        const val OCTAL = 8
        const val REGULAR = 0x8000
        const val DIRECTORY = 0x4000
        const val LINK = 0xA000
        const val UNIX = 3
        const val VERSION = 30
        const val END_SIGNATURE = 0x06054b50
        const val END_RECORD_SIZE = 22
        const val END_DIRECTORY_OFFSET = 16
        const val ENTRY_SIGNATURE = 0x02014b50
        const val MADE_BY = 4
        const val NAME_LENGTH = 28
        const val EXTRA_LENGTH = 30
        const val COMMENT_LENGTH = 32
        const val EXTERNAL_ATTRIBUTES = 38
        const val ENTRY_HEADER_SIZE = 46
    }
}
