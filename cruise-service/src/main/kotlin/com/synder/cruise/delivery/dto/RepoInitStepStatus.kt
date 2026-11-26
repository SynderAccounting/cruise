package com.synder.cruise.delivery.dto

/** Per-repo step status emitted during an init run. */
enum class RepoInitStepStatus { QUEUED, CLONING, DONE, FAILED, SKIPPED }
