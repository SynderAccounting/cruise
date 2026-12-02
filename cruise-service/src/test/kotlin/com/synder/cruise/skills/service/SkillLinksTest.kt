package com.synder.cruise.skills.service

import com.synder.cruise.delivery.engine.ClaudeProcessEnvironment
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * A project's Claude `skills/`: a directory of its own holding one link per skill it gets — never a link itself — made
 * again to what the project gets now on each refresh. What it pointed at, and whatever a session put there that is not a
 * link, are never touched.
 */
class SkillLinksTest {
    @TempDir lateinit var tmp: File

    private val root get() = File(tmp, "repos/.projects/acme-web")
    private val cli get() = File(root, ".claude-cli")
    private val skills get() = File(cli, "skills")
    private val staging get() = File(tmp, "repos/.projects/.org-acme/.staging/links")
    private val library get() = File(tmp, "repos/.projects/.org-acme/.cruise-skills/c1")
    private val serverSkills get() = File(tmp, "server/skills")

    /** The project's Claude directory, as every run makes it before its skills are linked. */
    @BeforeEach
    fun claudeDirectory() {
        cli.mkdirs()
    }

    @Test
    fun `a skills link to the server's directory becomes a directory of links, and the server's directory stays whole`() {
        File(serverSkills, "gstack/SKILL.md").apply { parentFile.mkdirs() }.writeText("server gstack")
        cli.mkdirs()
        Files.createSymbolicLink(skills.toPath(), serverSkills.toPath())

        refresh(mapOf("gstack" to File(serverSkills, "gstack"), "investigate" to folder("investigate")))

        assertThat(Files.isSymbolicLink(skills.toPath())).isFalse()
        assertThat(skills).isDirectory()
        assertThat(skills.list()).containsExactlyInAnyOrder("gstack", "investigate")
        assertThat(target("gstack")).isEqualTo(File(serverSkills, "gstack").toPath())
        assertThat(File(skills, "investigate/SKILL.md").readText()).isEqualTo("investigate")
        assertThat(File(serverSkills, "gstack/SKILL.md").readText()).isEqualTo("server gstack")
        assertThat(serverSkills.list()).containsExactly("gstack")
    }

    @Test
    fun `a refresh points a moved skill anew, takes away a skill no longer given, and leaves what a session made`() {
        refresh(mapOf("investigate" to folder("investigate"), "review" to folder("review")))
        File(skills, "notes").mkdirs()
        File(skills, "notes/SKILL.md").writeText("a session's own")
        File(skills, "scratch.txt").writeText("a session's file")

        refresh(mapOf("investigate" to folder("skills/investigate")))

        assertThat(skills.list()).containsExactlyInAnyOrder("investigate", "notes", "scratch.txt")
        assertThat(target("investigate")).isEqualTo(folder("skills/investigate").toPath())
        assertThat(File(skills, "notes/SKILL.md").readText()).isEqualTo("a session's own")
        assertThat(folder("review")).describedAs("a skill taken away keeps its files").isDirectory()
    }

    /** A folder a session made by the name of a skill the project is given shadowed the skill: the skill wins its name. */
    @Test
    fun `a folder a session made by a wanted name gives way to the link, and goes with nothing deleted through a link in it`() {
        File(skills, "investigate/SKILL.md").apply { parentFile.mkdirs() }.writeText("a session's own investigate")
        val outside = File(tmp, "outside").apply { mkdirs() }
        File(outside, "keep.txt").writeText("not the session's")
        Files.createSymbolicLink(File(skills, "investigate/elsewhere").toPath(), outside.toPath())

        refresh(mapOf("investigate" to folder("investigate"), "review" to folder("review")))

        assertThat(Files.isSymbolicLink(File(skills, "investigate").toPath())).isTrue()
        assertThat(File(skills, "investigate/SKILL.md").readText()).isEqualTo("investigate")
        assertThat(skills.list()).containsExactlyInAnyOrder("investigate", "review")
        assertThat(File(outside, "keep.txt")).describedAs("nothing is deleted through a link").exists()
        assertThat(staging.list().orEmpty()).describedAs("what was moved aside is deleted").isEmpty()
    }

    /** A live run of the project was given a link: a refresh that no longer wants it keeps it, and one after the run takes it away. */
    @Test
    fun `a link a live run holds stays until a refresh finds it held no more`() {
        refresh(mapOf("investigate" to folder("investigate"), "review" to folder("review")))

        refresh(mapOf("review" to folder("review")), held = setOf("investigate", "review"))

        assertThat(skills.list()).containsExactlyInAnyOrder("investigate", "review")
        assertThat(File(skills, "investigate/SKILL.md").readText()).isEqualTo("investigate")

        refresh(mapOf("review" to folder("review")))

        assertThat(skills.list()).containsExactly("review")
    }

    @Test
    fun `a skills folder or a Claude directory a session turned into a link is never written through`() {
        val elsewhere = File(tmp, "repos/.projects/globex-web").apply { mkdirs() }
        cli.mkdirs()
        Files.createSymbolicLink(skills.toPath(), elsewhere.toPath())

        refresh(mapOf("investigate" to folder("investigate")))

        assertThat(elsewhere.list()).isEmpty()
        assertThat(skills.list()).containsExactly("investigate")

        val another = File(tmp, "another-project").apply { mkdirs() }
        // A link is deleted as itself, never what it points at: File.deleteRecursively would empty the library through it.
        Files.walk(cli.toPath()).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        Files.createSymbolicLink(cli.toPath(), another.toPath())

        refresh(mapOf("investigate" to folder("investigate")))

        assertThat(another.list()).describedAs("nothing is made through the project's linked Claude directory").isEmpty()
    }

    @Test
    fun `refreshes at once of one project all finish, leaving each wanted link once`() {
        val wanted = (1..8).associate { "skill-$it" to folder("skill-$it") }
        val pool = Executors.newFixedThreadPool(RUNS)
        try {
            repeat(ROUNDS) { round ->
                val start = CyclicBarrier(RUNS)
                val runs = List(RUNS) { pool.submit { start.await(10, TimeUnit.SECONDS).also { refresh(wanted) } } }
                runs.forEach { it.get(30, TimeUnit.SECONDS) }
                assertThat(skills.list()).describedAs("round $round").containsExactlyInAnyOrderElementsOf(wanted.keys)
            }
        } finally {
            pool.shutdownNow()
        }
        assertThat(staging.list().orEmpty()).describedAs("no link is left half made").isEmpty()
    }

    private fun refresh(
        wanted: Map<String, File>,
        held: Set<String> = emptySet(),
    ) = SkillLinks.refresh(root.toPath(), wanted.mapValues { it.value.toPath() }, staging.toPath(), ClaudeProcessEnvironment.DIR_NAME) { held }

    /** A skill's folder in the library, made with a SKILL.md naming it. */
    private fun folder(path: String): File =
        File(library, path).apply {
            mkdirs()
            File(this, "SKILL.md").writeText(name)
        }

    private fun target(name: String): Path = Files.readSymbolicLink(File(skills, name).toPath())

    private companion object {
        const val RUNS = 6
        const val ROUNDS = 10
    }
}
