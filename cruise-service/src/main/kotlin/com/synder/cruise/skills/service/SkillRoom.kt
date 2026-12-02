package com.synder.cruise.skills.service

import com.synder.cruise.skills.repository.SkillCollectionRepository
import java.util.UUID
import org.springframework.stereotype.Component

/**
 * The room an organization's skills take on the server: the files of all its collections together take
 * [CollectionLimits.ORGANIZATION_ROOM] at most, in [CollectionLimits.MAX_COLLECTIONS] collections at most. An install or an
 * update past either is refused, saying how much is taken.
 */
@Component
class SkillRoom(
    private val collections: SkillCollectionRepository,
) {
    /** The bytes the files of [orgId]'s collections take. */
    fun used(orgId: UUID): Long = collections.sizeOfOthers(orgId, NO_COLLECTION)

    /**
     * Why [bytes] of files do not fit [orgId]'s room for skills beside its collections but [except] — the one an update
     * replaces — or null when they do.
     */
    fun problem(
        orgId: UUID,
        bytes: Long,
        except: UUID? = null,
    ): String? {
        val others = collections.sizeOfOthers(orgId, except ?: NO_COLLECTION)
        if (others + bytes <= CollectionLimits.ORGANIZATION_ROOM) return null
        val room = CollectionLimits.sizeText(CollectionLimits.ORGANIZATION_ROOM)
        return "It takes ${CollectionLimits.sizeText(bytes)} and the organization's other skills ${CollectionLimits.sizeText(others)}: " +
            "more than the $room an organization's skills may take together. Remove a collection first"
    }

    /** Why [orgId] has no room for one more collection — it holds as many as an organization may — or null when it has. */
    fun collectionsProblem(orgId: UUID): String? {
        val most = CollectionLimits.MAX_COLLECTIONS
        if (collections.countByOrgId(orgId) < most) return null
        return "The organization holds $most collections of skills: an organization holds $most at most. Remove a collection first"
    }

    private companion object {
        /** No collection's id: a new collection is measured beside every collection of the organization. */
        val NO_COLLECTION = UUID(0L, 0L)
    }
}
