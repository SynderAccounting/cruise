package com.synder.cruise.security.service

/** Whose GitHub token a person's work in a project runs under: the one they saved for the project, or none of theirs. */
enum class GitHubTokenSource {
    PROJECT,
    NONE,
}
