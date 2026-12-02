package com.synder.cruise.delivery.engine

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.process.ReadOnlyMount
import com.synder.cruise.skills.domain.MappedSkill
import com.synder.cruise.skills.domain.RunSkills
import com.synder.cruise.skills.domain.SkillCollection
import com.synder.cruise.skills.domain.SkillMode
import com.synder.cruise.skills.domain.SkillSourceType
import com.synder.cruise.skills.domain.SkillStatus
import com.synder.cruise.skills.repository.SkillCollectionRepository
import com.synder.cruise.skills.service.RevisionJanitor
import com.synder.cruise.skills.service.SkillDirectories
import com.synder.cruise.skills.service.SkillFilesInUse
import com.synder.cruise.skills.service.SkillLibraryLock
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TestTenancy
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
 * What a run of a project gets of its organization's library as it opens: its project's skill links, made once from what
 * its phases are given, and the revisions of the collections they lead through, which its sandbox shows at the
 * collections' links — held for it until it closes. The server's directory and the repositories' base are under [tmp].
 */
class ProjectRunSkillsTest {
    @TempDir lateinit var tmp: File

    private val acmeWeb = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-web")
    private var tenant: Tenant? = acmeWeb
    private val projectRoot get() = File(tmp, "repos/.projects/acme-web").apply { mkdirs() }
    private val library get() = File(tmp, "repos/.projects/.org-${acmeWeb.orgId}/.cruise-skills")
    private val serverConfig get() = File(tmp, "server")
    private val skills get() = File(projectRoot, ".claude-cli/skills")

    /** The skills the open project's phases are given, and the collections the organization has rows for. */
    private var mapped: List<MappedSkill> = emptyList()
    private var rows: List<UUID> = emptyList()

    private val settings =
        mock(DeliverySettingsResolver::class.java).also { `when`(it.reposBase(anyString())).thenAnswer { File(tmp, "repos").path } }
    private val collections =
        mock(SkillCollectionRepository::class.java) { call ->
            if (call.method.name == "findByOrgIdOrderByInstalledAtAsc") rows.map(::row) else null
        }
    private val inUse = SkillFilesInUse()
    private val directories = SkillDirectories(settings)
    private val lock = SkillLibraryLock(RevisionJanitor(collections, directories, inUse))
    private val claude = ClaudeProcessEnvironment({ tenant }, mock(ClaudeCredentials::class.java), settings) { serverConfig }
    private val runSkills = ProjectRunSkills({ tenant }, { RunSkills(mapped, runTests = true) }, claude, inUse, lock)

    /**
     * The skills a project's phases are given are linked by the name a session invokes them by, to their folders in the
     * organization's library through each collection's link — before a server's skill of the same name — and the revisions
     * those links point at now are what the run's sandbox shows, at the links' paths; the root project gets none.
     */
    @Test
    fun `a run links the skills its phases are given and shows their collections at the revisions it opened with`() {
        File(serverConfig, "skills/gstack/SKILL.md").apply { parentFile.mkdirs() }.writeText("the server's gstack")
        File(serverConfig, "skills/careful/SKILL.md").apply { parentFile.mkdirs() }.writeText("the server's careful")
        assertThat(runSkills.open(projectRoot, null).also { it.close() }.mounts).describedAs("no library installed yet").isEmpty()
        val (gstack, own, unused) = Triple(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
        place(unused, "c3", "SKILL.md" to "a collection no phase of the project uses")
        place(gstack, "a1", "investigate/SKILL.md" to "investigate")
        place(own, "b2", "SKILL.md" to "the organization's gstack")
        rows = listOf(gstack, own, unused)
        mapped = listOf(mappedSkill("investigate", gstack, "investigate"), mappedSkill("gstack", own, ""))

        val run = runSkills.open(projectRoot, null)

        assertThat(skills.list()).containsExactlyInAnyOrder("investigate", "gstack", "careful")
        assertThat(Files.readSymbolicLink(File(skills, "investigate").toPath())).isEqualTo(File(library, "$gstack/investigate").toPath())
        assertThat(File(skills, "investigate/SKILL.md").readText()).isEqualTo("investigate")
        assertThat(
            File(skills, "gstack/SKILL.md").readText(),
        ).describedAs("the organization's, before the server's").isEqualTo("the organization's gstack")
        assertThat(run.mounts).containsExactlyInAnyOrder(
            ReadOnlyMount(File(library, "$gstack.a1"), File(library, "$gstack")),
            ReadOnlyMount(File(library, "$own.b2"), File(library, "$own")),
        )
        run.close()

        mapped = emptyList()
        val next = runSkills.open(projectRoot, null)
        assertThat(skills.list()).describedAs("a skill no longer given goes").containsExactlyInAnyOrder("gstack", "careful")
        assertThat(File(skills, "gstack/SKILL.md").readText()).describedAs("the server's comes back").isEqualTo("the server's gstack")
        assertThat(File(library, "$gstack.a1/investigate/SKILL.md")).describedAs("and its files stay").exists()
        assertThat(next.mounts).describedAs("nothing given, nothing shown").isEmpty()
        next.close()
        tenant = TestTenancy.SEED
        assertThat(runSkills.open(File(tmp, "repos"), null).mounts).isEmpty()
    }

    /** A project directory made before skills were per organization: its `skills` link to the server's becomes a folder of its own. */
    @Test
    fun `a project's skills link to the server's directory becomes a folder of links on its next run, the server's left whole`() {
        File(serverConfig, "skills/gstack/SKILL.md").apply { parentFile.mkdirs() }.writeText("gstack")
        val own = File(projectRoot, ".claude-cli").apply { mkdirs() }
        Files.createSymbolicLink(File(own, "skills").toPath(), File(serverConfig, "skills").toPath())

        runSkills.open(projectRoot, null).close()

        assertThat(Files.isSymbolicLink(File(own, "skills").toPath())).isFalse()
        assertThat(File(own, "skills").list()).containsExactly("gstack")
        assertThat(File(serverConfig, "skills").list()).containsExactly("gstack")
        assertThat(File(serverConfig, "skills/gstack/SKILL.md").readText()).isEqualTo("gstack")
    }

    /**
     * A run started before its project stopped giving a skill keeps the skill's link, and the revision it opened with stays
     * after an update, until it closes; the next run's links are what the project gives then, and once the run is over the
     * revision goes with the library's sweep and the link with the next run's.
     */
    @Test
    fun `a run keeps its links and its revisions until it closes, and they go after`() {
        val gstack = UUID.randomUUID()
        place(gstack, "a1", "investigate/SKILL.md" to "investigate", "review/SKILL.md" to "review")
        rows = listOf(gstack)
        mapped = listOf(mappedSkill("investigate", gstack, "investigate"), mappedSkill("review", gstack, "review"))
        val first = runSkills.open(projectRoot, null)

        mapped = listOf(mappedSkill("review", gstack, "review"))
        place(gstack, "a2", "review/SKILL.md" to "review, updated")
        lock.sweepWhenFree(acmeWeb.orgId)
        val second = runSkills.open(projectRoot, null)

        assertThat(skills.list()).describedAs("the first run's link stays for it").containsExactlyInAnyOrder("investigate", "review")
        assertThat(File(library, "$gstack.a1")).describedAs("the revision the first run opened with").isDirectory()
        assertThat(second.mounts).containsExactly(ReadOnlyMount(File(library, "$gstack.a2"), File(library, "$gstack")))

        first.close()
        assertThat(File(library, "$gstack.a1")).describedAs("swept once no live run has it").doesNotExist()
        runSkills.open(projectRoot, null).close()
        assertThat(skills.list()).describedAs("the next run's refresh takes the link away").containsExactly("review")
        second.close()
        assertThat(library.list()).containsExactlyInAnyOrder("$gstack", "$gstack.a2")
    }

    /**
     * A phase session's launcher hands on the reading its prompt was written with: the run's links and sandbox are made from
     * it, not from the mapping as it is a moment later.
     */
    @Test
    fun `a run given the reading its prompt was written with links and shows that, whatever the mapping says now`() {
        val gstack = UUID.randomUUID()
        place(gstack, "a1", "investigate/SKILL.md" to "investigate", "review/SKILL.md" to "review")
        rows = listOf(gstack)
        mapped = listOf(mappedSkill("investigate", gstack, "investigate"))
        val prompted = RunSkills(listOf(mappedSkill("review", gstack, "review")), runTests = true)

        val run = runSkills.open(projectRoot, prompted)

        assertThat(skills.list()).containsExactly("review")
        assertThat(run.mounts).containsExactly(ReadOnlyMount(File(library, "$gstack.a1"), File(library, "$gstack")))
        assertThat(run.problem).describedAs("a run that got its skills has nothing to say").isNull()
        run.close()
    }

    /**
     * A run never fails for its skills — but its prompt was written before it opened, and names them: a run that did not get
     * them says so, in a sentence for its log.
     */
    @Test
    fun `a run that could not read or link its skills starts all the same, and says so`() {
        val unread = ProjectRunSkills({ tenant }, { error("the mapping could not be read") }, claude, inUse, lock)

        val without = unread.open(projectRoot, null)

        assertThat(without.mounts).isEmpty()
        assertThat(without.problem).isEqualTo(ProjectRunSkills.NOT_OPENED)
        without.close()

        val gstack = UUID.randomUUID()
        place(gstack, "a1", "investigate/SKILL.md" to "investigate")
        rows = listOf(gstack)
        mapped = listOf(mappedSkill("investigate", gstack, "investigate"))
        // The project's Claude directory cannot be made: a file is where it goes.
        File(projectRoot, ClaudeProcessEnvironment.DIR_NAME).writeText("not a directory")

        val unlinked = runSkills.open(projectRoot, null)

        assertThat(unlinked.mounts).describedAs("its revisions are held all the same").hasSize(1)
        assertThat(unlinked.problem).isEqualTo(ProjectRunSkills.NOT_LINKED)
        unlinked.close()
    }

    /** Collection [id]'s files as revision [revision] — [files], path to text — its link pointed at them. */
    private fun place(
        id: UUID,
        revision: String,
        vararg files: Pair<String, String>,
    ) {
        files.forEach { (path, text) -> File(library, "$id.$revision/$path").apply { parentFile.mkdirs() }.writeText(text) }
        val link = File(library, "$id").toPath()
        Files.deleteIfExists(link)
        Files.createSymbolicLink(link, File("$id.$revision").toPath())
    }

    private fun row(id: UUID) =
        SkillCollection(
            id = id,
            orgId = acmeWeb.orgId,
            name = "gstack",
            sourceType = SkillSourceType.GITHUB,
            sourceUrl = "https://github.com/acme/gstack",
            status = SkillStatus.READY,
            installedBy = "lea@acme.example",
        )

    private fun mappedSkill(
        name: String,
        collection: UUID,
        path: String,
    ) = MappedSkill(
        phase = DeliveryPhase.RESEARCH,
        mode = SkillMode.OFFER,
        skillId = UUID.randomUUID(),
        name = name,
        description = "What $name does.",
        collectionId = collection,
        collection = "gstack",
        path = path,
        status = SkillStatus.READY,
        needsTests = false,
        hasScripts = false,
    )
}
