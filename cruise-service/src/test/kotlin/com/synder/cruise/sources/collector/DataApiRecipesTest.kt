package com.synder.cruise.sources.collector

import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.sources.collector.domain.SourceItemKind
import com.synder.cruise.sources.collector.domain.SourceItemStatus
import com.synder.cruise.sources.render.JsonMarkdown
import com.synder.cruise.sources.sourceSettingsOf
import java.nio.file.Path
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** An example product's data by the example's recipes: a job, its account, the settings of its companies. */
class DataApiRecipesTest {
    @TempDir lateinit var base: Path

    private val items = FakeItems()
    private val config = sourceSettingsOf(sectionsWithOn(SourceSettingKeys.DATA_API)).dataApi()!!

    private val job =
        """{"id":700100200,"status":"FAILED","company":{"id":901,"displayName":"Stripe"},
           "record":{"data":{"type":"CHARGE","recordId":"ch_1","amount":10.50}}}"""

    private val dataApi =
        FakeDataApi(
            mapOf(
                "GET /jobs/700100200" to job,
                "GET /jobs/700100200/logs" to """{"content":[{"type":"Invoice","status":"ERROR","message":"Duplicate"}],"totalElements":1}""",
                "GET /jobs/700100200/cachedRecords" to """{"content":[]}""",
                "GET /importedRecords?companyId=901&providerId=ch_1" to """{"transaction":{"providerTransactionId":"ch_1"}}""",
                "GET /companies/901/account" to """{"id":300400,"name":"Acme"}""",
                "GET /accounts/300400" to """{"id":300400,"name":"Acme","currency":"USD"}""",
                "POST /accounts/query" to """{"content":[{"id":300400,"status":"ACTIVE"}],"totalElements":1}""",
                "GET /accounts/300400/companies" to """{"companies":[{"id":901,"providerId":"stripe"},{"id":902,"providerId":"qbo"}]}""",
                "GET /accounts/300400/companies?onlyProviders=true" to
                    """{"companies":[{"id":901,"uiName":"Stripe US","providerId":"stripe"}]}""",
                "GET /accounts/300400/customConfigurations" to """{"content":["feature.x"]}""",
                "GET /accounts/300400/companies/901/settings" to """{"content":[{"txnType":"DEFAULT_","general":true}]}""",
            ),
        )

    private val folder by lazy { SnapshotFolder(deliverySettings(base)) }
    private val dir by lazy { folder.fresh("ACME-1", 1) }
    private val recorder by lazy { SnapshotRecorder(UUID.randomUUID(), items.repository) }

    private fun load(
        sourceId: String = "data-api:job:700100200",
        ref: String = "https://app.example.com/job/show/700100200",
    ) {
        val link = TicketLink("job", ref, sourceId, "Description")
        DataApiRecipes(dataApi.client, folder).load(link, "linked from the ticket (Description)", dir, recorder, config)
    }

    private fun file(name: String) = base.resolve(".sources/ACME-1/snap-1/sources/data-api/$name")

    @Test
    fun `a job is its recipe's calls in order, each answer a section under the recipe's title`() {
        load()

        assertThat(dataApi.calls.take(6)).containsExactly(
            "GET /jobs/700100200",
            "GET /jobs/700100200/logs",
            "GET /jobs/700100200/ruleExecutions",
            "GET /jobs/700100200/cachedRecords",
            "GET /importedRecords?companyId=901&providerId=ch_1",
            "GET /companies/901/account",
        )
        assertThat(file("job-700100200.md"))
            .content()
            .contains("# Job 700100200 — FAILED")
            .contains("Link: <https://app.example.com/job/show/700100200>")
            .contains("## Job log\n\nWhat the job created, updated or deleted")
            .contains("| Invoice | ERROR | Duplicate |")
            .contains("amount: 10.50")
            .contains("## Follows\n\n- account 300400: [account-300400.md](<account-300400.md>)")
            .contains("## Not loaded\n\n- Rule executions: [Data API] HTTP 404 for GET /jobs/700100200/ruleExecutions")
        val job = items.rows.first()
        assertThat(job.sourceId).isEqualTo("data-api:job:700100200")
        assertThat(job.kind).isEqualTo(SourceItemKind.DATA_API)
        assertThat(job.title).isEqualTo("Job 700100200 — FAILED")
        assertThat(job.path).isEqualTo("sources/data-api/job-700100200.md")
    }

    @Test
    fun `the account a job follows is a source of its own, with the settings of each provider company`() {
        load()

        val account = items.rows.single { it.sourceId == "data-api:account:300400" }
        assertThat(account.title).isEqualTo("Account 300400 — Acme")
        assertThat(account.reason).isEqualTo("followed from Job 700100200 — FAILED")
        assertThat(dataApi.calls).contains("POST /accounts/query", "GET /accounts/300400/companies/901/settings")
        assertThat(
            dataApi.bodies[dataApi.calls.indexOf("POST /accounts/query")].toString(),
        ).isEqualTo("""{"filter":{"ids":[300400]},"size":1}""")
        assertThat(file("account-300400.md"))
            .content()
            .contains("## Job settings — Stripe US (stripe, company 901)")
            .doesNotContain("## Follows")
    }

    @Test
    fun `a call whose placeholder nothing answered is skipped and named`() {
        dataApi.answers += "GET /jobs/700100200" to """{"id":700100200,"status":"SYNCED","company":{"id":901}}"""

        load()

        assertThat(dataApi.calls).doesNotContain("GET /importedRecords?companyId=901&providerId=ch_1")
        assertThat(file("job-700100200.md"))
            .content()
            .contains(
                "- The record as the provider sent it: not called — nothing answered " +
                    "{job.record.data.providerId|job.record.data.recordId}",
            )
    }

    @Test
    fun `a required call the data API refuses leaves the source not loaded, with the reason`() {
        load(sourceId = "data-api:job:7", ref = "7")

        val item = items.rows.single()
        assertThat(item.status).isEqualTo(SourceItemStatus.NOT_LOADED)
        assertThat(item.problem).isEqualTo("The data API refused GET /jobs/7: [Data API] HTTP 404 for GET /jobs/7")
        assertThat(dataApi.calls).containsExactly("GET /jobs/7")
    }

    @Test
    fun `an id its recipe does not take is never sent`() {
        load(sourceId = "data-api:job:1/../admin", ref = "1/../admin")

        assertThat(items.rows.single().problem).isEqualTo("no recipe job loads 1/../admin")
        assertThat(dataApi.calls).isEmpty()
    }

    @Test
    fun `a body value that is one placeholder takes a list or an object as it is`() {
        val mapper = JsonMarkdown.MAPPER
        val answers = mapOf("providers" to mapper.readTree("""{"companies":[901,902],"owner":{"id":7}}"""))
        val values = RecipeValues("300400", answers, null)

        val body = mapper.readTree("""{"ids":"{providers.companies}","owner":"{providers.owner}","org":"{id}","note":"org {id}"}""")

        assertThat(values.missingIn(body)).isNull()
        assertThat(values.json(body).toString()).isEqualTo("""{"ids":[901,902],"owner":{"id":7},"org":300400,"note":"org 300400"}""")
        assertThat(values.missingIn(mapper.readTree("""{"ids":"{providers.nobody}"}"""))).isEqualTo("providers.nobody")
        assertThat(values.missing("/accounts/{providers.companies}")).isEqualTo("providers.companies")
    }
}
