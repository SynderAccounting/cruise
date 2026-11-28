package com.synder.cruise.security.service

/** What [ProjectAccessWrites.apply] did: a note per project that changed, and whether anything was taken away. */
data class ProjectAccessWritten(
    /** "Web: access as LEAD", "API +QA −DEVELOPER", "Web: access removed" — one per project that changed, for the audit note. */
    val notes: List<String>,
    /** Whether a project or a role was taken from the person: their live sessions may hold what they no longer have. */
    val taken: Boolean,
)
