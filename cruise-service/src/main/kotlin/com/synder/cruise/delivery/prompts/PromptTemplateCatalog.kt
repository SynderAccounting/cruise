package com.synder.cruise.delivery.prompts

import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** The texts the code ships: each key's built-in template (`prompts/builtin`). Read once, from the classpath. */
object PromptTemplateCatalog {
    /** How much of the SHA-256 a built-in text's hash keeps: enough to tell the code's texts apart. */
    const val HASH_LENGTH = 12

    private val builtin: Map<PromptKey, String> = PromptKey.entries.associateWith { load("prompts/builtin/${it.name}.txt") }

    /** [builtinHash] of each key, worked out the first time it is asked for. */
    private val hashes = ConcurrentHashMap<PromptKey, String>()

    fun builtin(key: PromptKey): String = builtin.getValue(key)

    /**
     * Which text of [key]'s the code ships: the first [HASH_LENGTH] hex characters of the SHA-256 of [builtin]. What a run
     * and a task's snapshot record of a built-in template, which has no version to name.
     */
    fun builtinHash(key: PromptKey): String =
        hashes.computeIfAbsent(key) {
            MessageDigest
                .getInstance("SHA-256")
                .digest(builtin(it).toByteArray(Charsets.UTF_8))
                .joinToString("") { byte -> "%02x".format(byte) }
                .take(HASH_LENGTH)
        }

    private fun load(path: String): String =
        PromptTemplateRenderer.normalize(
            requireNotNull(PromptTemplateCatalog::class.java.classLoader.getResource(path)) { "Missing prompt template $path" }
                .readText(Charsets.UTF_8),
        )
}
