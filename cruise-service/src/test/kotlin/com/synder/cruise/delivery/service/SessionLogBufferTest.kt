package com.synder.cruise.delivery.service

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class SessionLogBufferTest {
    private val written = mutableListOf<String>()
    private val buffer = SessionLogBuffer(written::add, limit = 32)

    @Test
    fun `lines wait until the reader is about to wait, then go to the log as one piece`() {
        buffer.add("compiling\n")
        buffer.add("tests passed\n")
        assertThat(written).isEmpty()

        buffer.flush()
        buffer.flush()

        assertThat(written).containsExactly("compiling\ntests passed\n")
    }

    @Test
    fun `what is pending goes at once when it reaches the limit, however busy the session is`() {
        buffer.add("a".repeat(20))
        buffer.add("b".repeat(12))
        buffer.add("c")

        assertThat(written).containsExactly("a".repeat(20) + "b".repeat(12))
        buffer.flush()
        assertThat(written).containsExactly("a".repeat(20) + "b".repeat(12), "c")
    }

    /** The limit is the log's bytes, not its characters: a line of rockets reaches it four times as soon. */
    @Test
    fun `the limit counts the bytes the log stores, not the characters`() {
        buffer.add("🚀".repeat(8))

        assertThat(written).containsExactly("🚀".repeat(8))
        assertThat(SessionLogBuffer.utf8Length("aé€🚀")).isEqualTo(1 + 2 + 3 + 4)
    }

    /** The end of a session, or its abort: what is pending is written, and a line read after it is written as it comes. */
    @Test
    fun `a close writes what is pending and lets every later line through as it comes`() {
        buffer.add("last output\n")

        buffer.close()
        buffer.add("read after the kill\n")
        buffer.add("and this\n")
        buffer.close()

        assertThat(written).containsExactly("last output\n", "read after the kill\n", "and this\n")
    }

    @Test
    fun `nothing is written for nothing`() {
        buffer.add("")
        buffer.flush()
        buffer.close()

        assertThat(written).isEmpty()
    }

    /** A flush's failure reaches the reader, which ends the session over it; a close's is only logged, so the ending goes on. */
    @Test
    fun `a failed write fails the flush, never the close`() {
        val failing = SessionLogBuffer({ throw IllegalStateException("database down") })

        failing.add("line\n")
        assertThatThrownBy { failing.flush() }.hasMessage("database down")
        failing.add("line\n")
        failing.close()
    }
}
