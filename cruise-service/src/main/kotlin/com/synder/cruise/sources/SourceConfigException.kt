package com.synder.cruise.sources

/** A connector configuration that cannot be used, with every problem found in it. */
class SourceConfigException(
    message: String,
) : IllegalArgumentException(message)
