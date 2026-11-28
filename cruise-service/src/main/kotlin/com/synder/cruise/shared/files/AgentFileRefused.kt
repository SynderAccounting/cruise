package com.synder.cruise.shared.files

import java.io.IOException

/** A file operation [AgentFiles] refused: the path leads out of its tree, through a link, or to no regular file. */
class AgentFileRefused(
    message: String,
) : IOException(message)
