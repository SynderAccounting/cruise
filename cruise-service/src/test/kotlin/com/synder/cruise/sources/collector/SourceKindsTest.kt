package com.synder.cruise.sources.collector

import com.synder.cruise.integration.Integration
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.sources.ExampleSources
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.sources.collector.domain.SourceItemKind
import com.synder.cruise.sources.sourceSettingsOf
import java.nio.file.Path
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.web.server.ResponseStatusException

/** Which links and requests are sources of which kind: the collector's own, and those of each connector that is on. */
class SourceKindsTest {
    @TempDir lateinit var base: Path

    private val jira = FakeJira(issue = null)
    private val page = "https://acme.atlassian.net/wiki/spaces/ENG/pages/42/Job+settings"

    private fun kinds(vararg on: String) = kinds(sourceSettingsOf(sectionsWithOn(*on)), jira.client, SnapshotFolder(deliverySettings(base)))

    private fun status(call: () -> Unit): Int? = (runCatching(call).exceptionOrNull() as? ResponseStatusException)?.statusCode?.value()

    @Test
    fun `a Confluence page of the site is a source only while Confluence is on`() {
        val off = kinds().matcher("ACME-1")
        val on = kinds(SourceSettingKeys.CONFLUENCE).matcher("ACME-1")

        assertThat(off(page, "Description")).isNull()
        assertThat(on(page, "Description")).isEqualTo(TicketLink("confluence", page, "confluence:42", "Description"))
        assertThat(on("https://other.atlassian.net/wiki/spaces/ENG/pages/42", "Description")).isNull()
        assertThat(on("https://x.atlassian.net/browse/ACME-2", "Description")?.sourceId).isEqualTo("jira:ACME-2")
    }

    @Test
    fun `a snapshot takes as many pages as the Confluence section says`() {
        val link = TicketLink("confluence", page, "confluence:42", "Description")

        assertThat(kinds(SourceSettingKeys.CONFLUENCE).preloadLimit(link)).isEqualTo(10)
        assertThat(kinds(SourceSettingKeys.CONFLUENCE).itemKind(link)).isEqualTo(SourceItemKind.CONFLUENCE_PAGE)
    }

    @Test
    fun `an agent asks for a page by its link or its id, and only while Confluence is on`() {
        val on = kinds(SourceSettingKeys.CONFLUENCE)

        assertThat(on.requested("confluence", page, "ACME-1").sourceId).isEqualTo("confluence:42")
        assertThat(on.requested("confluence", "42", "ACME-1").sourceId).isEqualTo("confluence:42")
        assertThat(status { on.requested("confluence", "https://example.com/wiki/pages/42", "ACME-1") }).isEqualTo(400)
        assertThat(status { kinds().requested("confluence", "42", "ACME-1") }).isEqualTo(400)
    }

    @Test
    fun `the kinds a run may ask for follow what is on`() {
        assertThat(kinds().available().map { it.kind }).containsExactly("jira", "figma")
        assertThat(kinds(SourceSettingKeys.CONFLUENCE).available().map { it.kind }).containsExactly("jira", "figma", "confluence")
    }

    @Test
    fun `a section the portal cannot read is off, not a failure of every other kind`() {
        val broken = sourceSettingsOf(ExampleSources.values + (SourceSettingKeys.CONFLUENCE to """{"enabled":true}"""))
        val kinds = kinds(broken, jira.client, SnapshotFolder(deliverySettings(base)))

        assertThat(kinds.available().map { it.kind }).containsExactly("jira", "figma")
        assertThat(kinds.matcher("ACME-1")("https://x.atlassian.net/browse/ACME-2", "Description")?.sourceId).isEqualTo("jira:ACME-2")
    }

    @Test
    fun `a link a rule of the data API knows is a source of its recipe, only while the data API is on`() {
        val job = "https://app.example.com/job/show/700100200"

        assertThat(kinds().matcher("ACME-1")(job, "Comments")).isNull()
        assertThat(kinds(SourceSettingKeys.DATA_API).matcher("ACME-1")(job, "Comments"))
            .isEqualTo(TicketLink("job", job, "data-api:job:700100200", "Comments"))
        assertThat(kinds(SourceSettingKeys.DATA_API).preloadLimit(TicketLink("account", "1", "data-api:account:1", "x"))).isEqualTo(10)
    }

    @Test
    fun `an agent asks for a recipe's source by its id or a link to one`() {
        val on = kinds(SourceSettingKeys.DATA_API)

        assertThat(on.requested("job", "700100200", "ACME-1").sourceId).isEqualTo("data-api:job:700100200")
        assertThat(on.requested("account", "https://app.example.com/accounts/view/300400", "ACME-1").sourceId)
            .isEqualTo("data-api:account:300400")
        assertThat(status { on.requested("account", "https://app.example.com/job/show/1", "ACME-1") }).isEqualTo(400)
        assertThat(status { on.requested("job", "../admin", "ACME-1") }).isEqualTo(400)
        assertThat(status { kinds().requested("job", "700100200", "ACME-1") }).isEqualTo(400)
        assertThat(on.available().map { it.kind }).containsExactly("jira", "figma", "job", "account")
    }

    /** A section switched on before the platform restricted the data API, in an organization it was not made available to. */
    @Test
    fun `the data API the organization may not use has no kind and no link, whatever its section says`() {
        val job = "https://app.example.com/job/show/700100200"
        val sections = sectionsWithOn(SourceSettingKeys.DATA_API) + (PlatformSettingKeys.RESTRICTED_INTEGRATIONS to "[\"DATA_API\"]")
        val folder = SnapshotFolder(deliverySettings(base))
        val unavailable = kinds(sourceSettingsOf(sections), jira.client, folder)
        val enabled = kinds(sourceSettingsOf(sections, enabled = setOf(Integration.DATA_API)), jira.client, folder)

        assertThat(unavailable.matcher("ACME-1")(job, "Comments")).isNull()
        assertThat(unavailable.available().map { it.kind }).containsExactly("jira", "figma")
        assertThat(status { unavailable.requested("job", "700100200", "ACME-1") }).isEqualTo(400)
        assertThat(unavailable.preloadLimit(TicketLink("account", "1", "data-api:account:1", "x"))).isZero()
        assertThat(enabled.matcher("ACME-1")(job, "Comments")?.sourceId).isEqualTo("data-api:job:700100200")
        assertThat(enabled.available().map { it.kind }).containsExactly("jira", "figma", "job", "account")
    }

    @Test
    fun `without Figma a Figma link is no source and no kind`() {
        val design = "https://www.figma.com/design/AbCdEfGhIj12/App?node-id=1-23"
        val restricted = sourceSettingsOf(ExampleSources.values + (PlatformSettingKeys.RESTRICTED_INTEGRATIONS to "[\"FIGMA\"]"))
        val kinds = kinds(restricted, jira.client, SnapshotFolder(deliverySettings(base)))

        assertThat(kinds().matcher("ACME-1")(design, "Description")?.sourceId).startsWith("figma:")
        assertThat(kinds.matcher("ACME-1")(design, "Description")).isNull()
        assertThat(kinds.available().map { it.kind }).containsExactly("jira")
        assertThat(status { kinds.requested("figma", design, "ACME-1") }).isEqualTo(400)
    }

    @Test
    fun `a job brings along the lines of a log source that preloads with jobs, and nothing else does`() {
        val on = sectionsWithOn(SourceSettingKeys.DATA_API, SourceSettingKeys.CLOUDWATCH)
        val preloading =
            on.getValue(SourceSettingKeys.CLOUDWATCH).replace(
                "\"openMinutes\":15}},\"job-rollback-logs\"",
                "\"openMinutes\":15},\"preload\":{\"with\":\"job\",\"max\":2}},\"job-rollback-logs\"",
            )
        val kinds = kinds(sourceSettingsOf(on + (SourceSettingKeys.CLOUDWATCH to preloading)), jira.client, SnapshotFolder(deliverySettings(base)))
        val job = TicketLink("job", "https://app.example.com/job/show/700100200", "data-api:job:700100200", "Comments")

        val along = kinds.alongside(job)

        assertThat(along).containsExactly(TicketLink("job-logs", "700100200", "logs:job-logs:700100200", "Comments"))
        assertThat(kinds.preloadLimit(along.single())).isEqualTo(2)
        assertThat(kinds.alongside(TicketLink("account", "300400", "data-api:account:300400", "Comments"))).isEmpty()
        assertThat(kinds(SourceSettingKeys.DATA_API, SourceSettingKeys.CLOUDWATCH).alongside(job)).isEmpty()
    }
}
