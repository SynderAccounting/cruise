package com.synder.cruise.skills.dto

/**
 * The organization's skills, by collection in the order they were installed, and the room their files take ([usedBytes])
 * of the room an organization's skills may take ([roomBytes]); whether Claude is ready for its sessions ([claude]) — nothing
 * is installed while it is not — and whether its sessions run in the session sandbox ([sandboxOn]): without it, a session
 * reads every collection's files. After a check for updates, the collections whose source could not be read, each with why
 * ([checkProblems]); none otherwise.
 */
data class SkillLibraryResponse(
    val collections: List<SkillCollectionResponse>,
    val usedBytes: Long,
    val roomBytes: Long,
    val claude: ClaudeReadinessResponse,
    val sandboxOn: Boolean,
    val checkProblems: List<CheckProblemResponse> = emptyList(),
)
