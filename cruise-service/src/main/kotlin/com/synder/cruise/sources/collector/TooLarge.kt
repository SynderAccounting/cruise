package com.synder.cruise.sources.collector

import java.io.IOException

/** A file larger than a snapshot takes of it: refused, with nothing of it left on disk. */
class TooLarge(
    val limit: Long,
) : IOException("larger than $limit bytes")
