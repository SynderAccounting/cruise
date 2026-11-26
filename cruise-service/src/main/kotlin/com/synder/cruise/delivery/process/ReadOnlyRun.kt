package com.synder.cruise.delivery.process

/**
 * A run that may change nothing of its project ([SandboxLayout.readOnlyProject]): [state] are the directories under HOME
 * its CLI keeps its own files in — `.codex`, `.gemini` — which stay writable; in a project with a home of its own the whole
 * home does, since nothing of the repositories is there.
 */
class ReadOnlyRun(
    val state: List<String>,
)
