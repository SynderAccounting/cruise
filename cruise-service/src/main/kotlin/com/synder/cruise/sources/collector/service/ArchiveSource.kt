package com.synder.cruise.sources.collector.service

import java.io.File

/** What an archive is made of: the portal's clone of [repo], and the [commit] the snapshot read it at. */
data class ArchiveSource(
    val repo: String,
    val clone: File,
    val commit: String,
)
