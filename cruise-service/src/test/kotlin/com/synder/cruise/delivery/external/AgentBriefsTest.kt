package com.synder.cruise.delivery.external

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The briefs an external agent works from, served by the portal: each family's own, with this portal's address in it. An
 * operator used to copy them off Settings → Agents, and the copy fell behind with every release that changed the contract.
 */
class AgentBriefsTest {
    private val briefs = AgentBriefs()

    private companion object {
        /** The host of a link (`https://host/…`) or of an address (`someone@host`). */
        val HOST = Regex("""(?:https?://|[A-Za-z0-9._+-]@)([A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*)""")

        /** The owner of a repository on GitHub, in either spelling of its address. */
        val GITHUB_OWNER = Regex("""github\.com[:/]([A-Za-z0-9_.-]+)/""")
    }

    @Test
    fun `every brief carries this portal's address and no placeholder`() {
        for (brief in AgentBriefs.Brief.entries) {
            val text = briefs.render(brief, "https://portal.example/")

            assertThat(text).contains("https://portal.example/api/agent").doesNotContain(AgentBriefs.PLACEHOLDER)
            assertThat(text).contains("GET https://portal.example/api/agent/brief")
        }
    }

    /**
     * A brief's examples name a neutral organization, not one company's GitHub, hosts or people. Held as what
     * a brief may name — the portal it is served by, GitHub, an example organization — so that no company's address has to
     * be spelled here to be kept out.
     */
    @Test
    fun `every host, address and GitHub organization a brief names is the portal's, GitHub's or an example one`() {
        for (brief in AgentBriefs.Brief.entries) {
            val text = briefs.render(brief, "https://portal.example/")

            assertThat(HOST.findAll(text).map { it.groupValues[1].lowercase() }.toSet())
                .describedAs("${brief.key}: hosts of links and of email addresses")
                .isNotEmpty()
                .allMatch { it == "github.com" || it.endsWith(".example") }
            assertThat(GITHUB_OWNER.findAll(text).map { it.groupValues[1] }.toSet())
                .describedAs("${brief.key}: owners of GitHub repositories")
                .allMatch { it == "acme" }
        }
        assertThat(briefs.render(AgentBriefs.Brief.IMPLEMENT, "u")).contains("git@github.com:acme/core.git")
        assertThat(briefs.render(AgentBriefs.Brief.QA, "u")).contains("https://qa-12.stage.acme.example/")
    }

    /**
     * The developer's brief states no repository's build rules: the brief says a repository states its own, in the guidelines the
     * brief has the agent read. Held by the section's shape — it lists nothing and gives no command — so that no rule it
     * must not carry has to be spelled here.
     */
    @Test
    fun `the developer's brief leaves build rules to each repository and lists none`() {
        val brief = briefs.render(AgentBriefs.Brief.IMPLEMENT, "u")
        val heading = "## 4. Repository-specific build rules (mandatory)"

        assertThat(brief).contains(heading)
        val section = brief.substringAfter(heading).substringBefore("\n## 5. ")
        assertThat(section).contains("This brief names none of them").contains("`CLAUDE.md`, `llm-context.md`")
        assertThat(section).describedAs("no command").doesNotContain("```")
        assertThat(section.lines().filter { it.trimStart().startsWith("- ") }).describedAs("no list of repositories").isEmpty()
    }

    @Test
    fun `each brief opens with its own title`() {
        assertThat(briefs.render(AgentBriefs.Brief.ANALYST, "u")).startsWith("# Cruise external agent — the ANALYST brief")
        assertThat(briefs.render(AgentBriefs.Brief.IMPLEMENT, "u")).startsWith("# Cruise external agent — the IMPLEMENT brief")
        assertThat(briefs.render(AgentBriefs.Brief.QA, "u")).startsWith("# Cruise external agent — the QA brief")
    }

    @Test
    fun `an agent gets the brief of every family it serves, and only those`() {
        val developer = briefs.forPhases(setOf("IMPLEMENT", "REVIEW"), "https://p")
        val analystAndQa = briefs.forPhases(setOf("PLAN", "TESTING"), "https://p")

        assertThat(developer).startsWith("# Cruise external agent — the IMPLEMENT brief").doesNotContain("the ANALYST brief")
        assertThat(analystAndQa)
            .startsWith("# Cruise external agent — the ANALYST brief")
            .contains("# Cruise external agent — the QA brief")
            .doesNotContain("the IMPLEMENT brief")
    }

    @Test
    fun `phases no brief covers get nothing`() {
        assertThat(briefs.forPhases(setOf("DONE"), "https://p")).isEmpty()
        assertThat(briefs.forPhases(emptySet(), "https://p")).isEmpty()
    }

    @Test
    fun `a brief is found by its key`() {
        assertThat(AgentBriefs.Brief.byKey("implement")).isEqualTo(AgentBriefs.Brief.IMPLEMENT)
        assertThat(AgentBriefs.Brief.byKey("nope")).isNull()
    }
}
