package com.synder.cruise.security.dto

/** Where a project is in its life: in use, made and not used yet (no task), or archived. */
enum class ProjectStatus {
    ACTIVE,
    NEW,
    ARCHIVED,
}
