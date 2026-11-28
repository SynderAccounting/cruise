package com.synder.cruise.security.dto

/** What became of a deleted project's directory in the request: moved aside for removal, not there, or not moved. */
enum class ProjectDirectoryOutcome {
    MOVED_ASIDE,
    MISSING,
    FAILED,
}
