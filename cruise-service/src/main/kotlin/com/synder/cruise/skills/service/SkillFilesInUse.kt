package com.synder.cruise.skills.service

import com.synder.cruise.skills.domain.RunSkillFiles
import java.nio.file.Path
import java.util.UUID
import org.springframework.stereotype.Component

/**
 * What the live runs of this server hold of their organizations' libraries of skills ([RunSkillFiles]), in memory: a run is
 * held from the moment it resolves its collections until it closes. While one holds them, a collection's link and the
 * revision the run resolved stay ([RevisionJanitor]), and so do the links its project's Claude `skills/` was given
 * ([SkillLinks]): a phase that started before a removal, an update or a change of its project's mapping goes on with the
 * skills it started with, and the next run gets what is there now.
 *
 * Resolving a run's revisions and holding them is one step against the janitor's look at the library ([settled]), so no
 * revision is resolved by a run and put aside by the janitor at once.
 */
@Component
class SkillFilesInUse {
    private val runs = mutableMapOf<UUID, RunSkillFiles>()
    private val monitor = Any()

    /** [work] while no run is held or let go: what it reads here stays so until it is done. */
    fun <T> settled(work: () -> T): T = synchronized(monitor) { work() }

    /** Holds [files] until [release] is called with the id answered. */
    fun hold(files: RunSkillFiles): UUID =
        synchronized(monitor) {
            UUID.randomUUID().also { runs[it] = files.copy(projectRoot = normalized(files.projectRoot)) }
        }

    /** Lets go of what run [id] held; nothing when it was let go already. */
    fun release(id: UUID) {
        synchronized(monitor) { runs.remove(id) }
    }

    /** The collections of [orgId] live runs lead through. */
    fun collections(orgId: UUID): Set<UUID> = of(orgId).flatMapTo(mutableSetOf()) { it.collections }

    /** The revision directories of [orgId]'s library live runs resolved. */
    fun revisions(orgId: UUID): Set<String> = of(orgId).flatMapTo(mutableSetOf()) { it.revisions }

    /** The names of the links live runs of the project at [projectRoot] were given in its Claude `skills/`. */
    fun links(projectRoot: Path): Set<String> {
        val root = normalized(projectRoot)
        return synchronized(monitor) { runs.values.filter { it.projectRoot == root }.flatMapTo(mutableSetOf()) { it.links } }
    }

    private fun of(orgId: UUID): List<RunSkillFiles> = synchronized(monitor) { runs.values.filter { it.orgId == orgId } }

    private fun normalized(path: Path): Path = path.toAbsolutePath().normalize()
}
