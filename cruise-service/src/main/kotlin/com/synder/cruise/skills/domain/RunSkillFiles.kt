package com.synder.cruise.skills.domain

import java.nio.file.Path
import java.util.UUID

/**
 * What one live run of a project holds of its organization's library of skills: the collections its skill links lead
 * through ([collections]), the revision directory of each — `{collection id}.{revision}` — it resolved when it opened,
 * which its sandbox shows ([revisions]), and the names of the links its project's Claude `skills/` was given ([links]).
 */
data class RunSkillFiles(
    val orgId: UUID,
    /** The project's directory, whose Claude `skills/` holds the run's links. */
    val projectRoot: Path,
    val collections: Set<UUID>,
    val revisions: Set<String>,
    val links: Set<String>,
)
