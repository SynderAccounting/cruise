package com.synder.cruise.delivery.service

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.fail

/**
 * The prompts as the portal renders them, kept byte for byte in `src/test/resources/prompts/golden/` and compared whole.
 * A prompt's fragments are tested elsewhere; these hold the rest — every line, its indentation and the blank lines between
 * — so a change to how a prompt is put together cannot alter what a session reads without a golden changing with it.
 *
 * `PROMPT_GOLDENS_WRITE=1 ./gradlew unitTest --tests '*Golden*'` rewrites the files from the code as it is: for a deliberate
 * change of a prompt, reviewed in the diff of the files.
 */
object PromptGoldens {
    private const val DIR = "prompts/golden"

    private val writing = System.getenv("PROMPT_GOLDENS_WRITE") == "1"

    fun assertGolden(
        name: String,
        actual: String,
    ) {
        if (writing) {
            val file = File("src/test/resources/$DIR/$name.txt")
            file.parentFile.mkdirs()
            file.writeText(actual, Charsets.UTF_8)
            return
        }
        val expected =
            PromptGoldens::class.java.classLoader
                .getResource("$DIR/$name.txt")
                ?.readText(Charsets.UTF_8)
                ?: fail("No golden prompt $DIR/$name.txt — write it with PROMPT_GOLDENS_WRITE=1")
        assertEquals(expected, actual, "The prompt '$name' is no longer the golden one")
    }
}
