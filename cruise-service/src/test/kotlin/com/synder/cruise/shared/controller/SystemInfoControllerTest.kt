package com.synder.cruise.shared.controller

import java.time.Instant
import java.util.Properties
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.springframework.boot.info.BuildProperties

class SystemInfoControllerTest {
    @Test
    fun `startedAt is the JVM start and the jar's build info passes through`() {
        val controller =
            SystemInfoController(
                BuildProperties(
                    Properties().apply {
                        setProperty("version", "1.2.3")
                        setProperty("time", "2026-08-14T10:00:00Z")
                    },
                ),
            )

        val info = controller.getInfo().body!!

        assertEquals("1.2.3", info.version)
        assertEquals(Instant.parse("2026-08-14T10:00:00Z"), info.builtAt)
        assertFalse(info.startedAt.isAfter(Instant.now()), "the JVM cannot have started in the future")
    }

    @Test
    fun `no build info — bootRun, tests — leaves version and builtAt null rather than failing`() {
        val info = SystemInfoController(buildProperties = null).getInfo().body!!

        assertNull(info.version)
        assertNull(info.builtAt)
    }
}
