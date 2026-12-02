package com.synder.cruise.delivery.process

import java.io.File

/**
 * A directory a sandboxed run reads at another path than its own: [source] shown read-only at [target]. A collection of
 * skills' revision, resolved when the run opened, at the path of the collection's link — what the project's skill links
 * lead through — so the run reads the revision it started with whatever the link points at later.
 */
data class ReadOnlyMount(
    val source: File,
    val target: File,
)
