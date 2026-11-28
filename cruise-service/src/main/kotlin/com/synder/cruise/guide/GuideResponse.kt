package com.synder.cruise.guide

/** The parts of the guide an administrator writes; a part that is not set is null, and the guide shows its generic text. */
data class GuideResponse(
    /** Markdown: how to install the command line. */
    val cliInstall: String?,
)
