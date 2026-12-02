package com.synder.cruise.skills.service

import com.synder.cruise.skills.dto.SkillLibraryResponse
import java.util.UUID
import org.springframework.stereotype.Service

/**
 * An organization's library of skills as its Skills page lists it: its collections ([SkillLibraryView]), the room their
 * files take of the room it has ([SkillRoom]), whether Claude is ready for its sessions and whether they run in the session
 * sandbox ([ClaudeReadiness]). The library changes by installs ([SkillInstallService]), updates ([SkillUpdateService]), the
 * projects chosen for a collection ([CollectionProjectsService]), marks ([SkillMarkService]) and removals
 * ([SkillRemovalService]): one at a time per organization ([SkillLibraryLock]).
 */
@Service
class SkillLibraryService(
    private val view: SkillLibraryView,
    private val room: SkillRoom,
    private val readiness: ClaudeReadiness,
) {
    /** The organization's collections, the room their files take of the room it has, and what its sessions run with. */
    fun list(orgId: UUID): SkillLibraryResponse =
        SkillLibraryResponse(
            view.collections(orgId),
            usedBytes = room.used(orgId),
            roomBytes = CollectionLimits.ORGANIZATION_ROOM,
            claude = readiness.of(orgId),
            sandboxOn = readiness.sandboxOn(),
        )
}
