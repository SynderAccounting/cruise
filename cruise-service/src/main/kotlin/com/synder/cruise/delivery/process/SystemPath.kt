package com.synder.cruise.delivery.process

/** A top-level directory of the system the sandbox shows read-only: bound at its own path, or a link as the system has it. */
sealed interface SystemPath {
    val path: String

    data class Directory(
        override val path: String,
    ) : SystemPath

    /** A link such as `/bin -> usr/bin` on a merged-/usr system, made the same inside. */
    data class Link(
        override val path: String,
        val target: String,
    ) : SystemPath
}
