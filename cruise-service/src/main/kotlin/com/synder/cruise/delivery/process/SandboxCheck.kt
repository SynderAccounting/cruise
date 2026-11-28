package com.synder.cruise.delivery.process

/** One property of the sandbox the deep check looked at ([SandboxProbe]). */
data class SandboxCheck(
    val name: String,
    val passed: Boolean,
    /** What it found when it did not pass, or a note. */
    val detail: String? = null,
)
