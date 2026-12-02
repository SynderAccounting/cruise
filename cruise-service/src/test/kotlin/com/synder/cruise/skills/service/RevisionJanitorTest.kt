package com.synder.cruise.skills.service

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.skills.domain.RunSkillFiles
import com.synder.cruise.skills.domain.SkillCollection
import com.synder.cruise.skills.domain.SkillSourceType
import com.synder.cruise.skills.domain.SkillStatus
import com.synder.cruise.skills.repository.SkillCollectionRepository
import java.io.File
import java.nio.file.Files
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/**
 * An organization's library kept to what is used: what a collection row or a live run keeps stays, the rest of what the
 * portal names there goes — put aside under the organization's lock, deleted after it.
 */
class RevisionJanitorTest {
    @TempDir lateinit var tmp: File

    private val orgId = UUID.randomUUID()
    private val library get() = File(tmp, "repos/.projects/.org-$orgId/.cruise-skills").apply { mkdirs() }
    private val staging get() = File(tmp, "repos/.projects/.org-$orgId/.staging")

    private var rows: List<UUID> = emptyList()
    private val settings =
        mock(DeliverySettingsResolver::class.java).also { `when`(it.reposBase(anyString())).thenAnswer { File(tmp, "repos").path } }
    private val collections =
        mock(SkillCollectionRepository::class.java) { call ->
            if (call.method.name == "findByOrgIdOrderByInstalledAtAsc") rows.map(::row) else null
        }
    private val inUse = SkillFilesInUse()
    private val janitor = RevisionJanitor(collections, SkillDirectories(settings), inUse)
    private val lock = SkillLibraryLock(janitor)

    @Test
    fun `a collection keeps its link and current revision, a live run its own, and the rest of the portal's names go`() {
        val (kept, removed, running) = Triple(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
        place(kept, "a0")
        place(kept, "a1")
        place(kept, "a2")
        place(removed, "b1")
        place(running, "c1")
        place(running, "c2")
        File(library, ".$kept.${UUID.randomUUID()}.link").writeText("a swap's leftover")
        File(library, "notes.txt").writeText("not the portal's")
        rows = listOf(kept)
        val project = File(tmp, "repos/.projects/acme-web").toPath()
        val held = inUse.hold(RunSkillFiles(orgId, project, setOf(running), setOf("$kept.a1", "$running.c1"), setOf("investigate")))

        lock.sweepWhenFree(orgId)

        assertThat(library.list())
            .containsExactlyInAnyOrder("$kept", "$kept.a1", "$kept.a2", "$running", "$running.c1", "$running.c2", "notes.txt")
        assertThat(File(library, "$running/SKILL.md").readText()).isEqualTo("c2")
        assertThat(staging.list().orEmpty()).describedAs("what was put aside is deleted").isEmpty()

        inUse.release(held)
        lock.sweepWhenFree(orgId)

        assertThat(library.list()).containsExactlyInAnyOrder("$kept", "$kept.a2", "notes.txt")
    }

    /** A sweep asked for while a change holds the organization's lock is that change's to make, as it lets go. */
    @Test
    fun `a sweep asked for during a change is made when the change lets go`() {
        val removed = UUID.randomUUID()
        place(removed, "b1")

        lock.locked(orgId) {
            // A run closing on its own thread meanwhile.
            Thread { lock.sweepWhenFree(orgId) }.apply { start() }.join(TEN_SECONDS)
            assertThat(library.list()).describedAs("not while the change runs").containsExactlyInAnyOrder("$removed", "$removed.b1")
        }

        assertThat(library.list()).isEmpty()
    }

    /** Collection [id]'s files as revision [revision], a SKILL.md saying so, its link pointed at them. */
    private fun place(
        id: UUID,
        revision: String,
    ) {
        File(library, "$id.$revision/SKILL.md").apply { parentFile.mkdirs() }.writeText(revision)
        val link = File(library, "$id").toPath()
        Files.deleteIfExists(link)
        Files.createSymbolicLink(link, File("$id.$revision").toPath())
    }

    private fun row(id: UUID) =
        SkillCollection(
            id = id,
            orgId = orgId,
            name = "gstack",
            sourceType = SkillSourceType.GITHUB,
            sourceUrl = "https://github.com/acme/gstack",
            status = SkillStatus.READY,
            installedBy = "bea@acme.example",
        )

    private companion object {
        const val TEN_SECONDS = 10_000L
    }
}
