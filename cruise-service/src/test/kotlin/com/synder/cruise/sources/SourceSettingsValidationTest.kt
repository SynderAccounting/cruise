package com.synder.cruise.sources

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.settings.domain.SettingScopes
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.tenancy.SeedTenancy
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.web.server.ResponseStatusException

/** What a save of a connector's setting is refused for, and what it is stored as when it is accepted. */
class SourceSettingsValidationTest {
    private val mapper = ObjectMapper()
    private val sources = canonicalSourceSettings()

    private fun example(key: String): ObjectNode = mapper.readTree(ExampleSources.values.getValue(key)) as ObjectNode

    private fun refusal(
        key: String,
        value: String,
    ): String {
        val error = runCatching { sources.validate(key, value) }.exceptionOrNull()
        assertThat(error).`as`("$key = $value").isInstanceOf(ResponseStatusException::class.java)
        return (error as ResponseStatusException).reason.orEmpty()
    }

    @Test
    fun `a setting that is not a connector's passes unchanged`() {
        assertThat(sources.validate("delivery.max-turns-per-phase", " 100 ")).isEqualTo(" 100 ")
    }

    @Test
    fun `an empty connector setting is refused - the portal reads it`() {
        assertThat(refusal(SourceSettingKeys.JIRA, "  ")).contains("sources.jira").contains("cannot be empty")
    }

    @Test
    fun `a value that is not a JSON object is refused`() {
        assertThat(refusal(SourceSettingKeys.FIGMA, "[1, 2]")).contains("must be a JSON object")
        assertThat(refusal(SourceSettingKeys.FIGMA, "{not json")).contains("must be a JSON object")
    }

    @Test
    fun `a key nobody reads is refused by name, so a typo is not stored and ignored`() {
        val figma = example(SourceSettingKeys.FIGMA).put("apiURL", "https://api.figma.com")

        assertThat(refusal(SourceSettingKeys.FIGMA, figma.toString())).contains("apiURL is not a setting of this connector")
    }

    @Test
    fun `a missing key is refused by its path`() {
        val jira = example(SourceSettingKeys.JIRA)
        (jira["fields"] as ObjectNode).remove("qa")

        assertThat(refusal(SourceSettingKeys.JIRA, jira.toString())).contains("fields.qa is missing")
    }

    @Test
    fun `every problem is named in one refusal`() {
        val jira = example(SourceSettingKeys.JIRA)
        (jira["fields"] as ObjectNode).put("score", "custom_field_1")
        (jira["retry"] as ObjectNode).put("attempts", 0)

        assertThat(refusal(SourceSettingKeys.JIRA, jira.toString()))
            .contains("fields.score must look like customfield_10000")
            .contains("retry.attempts must be a whole number from 1 to 10")
    }

    /** A new organization's Jira starts with none of another organization's custom fields: an empty id names nothing. */
    @Test
    fun `an empty custom field id is accepted - that Jira has no such field`() {
        val jira = example(SourceSettingKeys.JIRA)
        (jira["fields"] as ObjectNode).put("qa", "").put("score", "  ")

        val saved = mapper.readTree(sources.validate(SourceSettingKeys.JIRA, jira.toString()))

        assertThat(saved["fields"]["qa"].asText()).isEmpty()
        assertThat(saved["fields"]["score"].asText()).isEmpty()
        assertThat(saved["fields"]["flagged"].asText()).isEqualTo("customfield_10003")
        (jira["fields"] as ObjectNode).put("qa", 10001)
        assertThat(refusal(SourceSettingKeys.JIRA, jira.toString())).contains("fields.qa must be a string")
    }

    /** The PO field came after organizations were made: one that never named it stores none, one that names it keeps it. */
    @Test
    fun `a PO field is stored after the QA field when named, and left out when not`() {
        val jira = example(SourceSettingKeys.JIRA)

        assertThat(mapper.readTree(sources.validate(SourceSettingKeys.JIRA, jira.toString()))["fields"].has("po")).isFalse()
        (jira["fields"] as ObjectNode).put("po", "")
        assertThat(mapper.readTree(sources.validate(SourceSettingKeys.JIRA, jira.toString()))["fields"].has("po")).isFalse()
        (jira["fields"] as ObjectNode).put("po", "customfield_10009")
        val named = mapper.readTree(sources.validate(SourceSettingKeys.JIRA, jira.toString()))["fields"]
        assertThat(
            named
                .fieldNames()
                .asSequence()
                .take(2)
                .toList(),
        ).containsExactly("qa", "po")
        assertThat(named["po"].asText()).isEqualTo("customfield_10009")
        (jira["fields"] as ObjectNode).put("po", "PO field")
        assertThat(refusal(SourceSettingKeys.JIRA, jira.toString())).contains("fields.po")
    }

    @Test
    fun `an address that is not an absolute http URL is refused`() {
        val git = example(SourceSettingKeys.GIT).put("apiUrl", "api.github.com")

        assertThat(refusal(SourceSettingKeys.GIT, git.toString())).contains("apiUrl must be an absolute http(s) URL")
    }

    @Test
    fun `a clone URL template must name the organisation and the repository and nothing else`() {
        val noRepo = example(SourceSettingKeys.GIT).put("cloneUrl", "https://github.com/{org}/core.git")
        val stranger = example(SourceSettingKeys.GIT).put("agentCloneUrl", "git@github.com:{org}/{repo}-{branch}.git")

        assertThat(refusal(SourceSettingKeys.GIT, noRepo.toString())).contains("cloneUrl must use {org} and {repo}")
        assertThat(refusal(SourceSettingKeys.GIT, stranger.toString())).contains("agentCloneUrl must use {org} and {repo}")
    }

    @Test
    fun `the portal's own clone URL must be http - it clones over https with the token`() {
        val ssh = example(SourceSettingKeys.GIT).put("cloneUrl", "git@github.com:{org}/{repo}.git")

        assertThat(refusal(SourceSettingKeys.GIT, ssh.toString())).contains("cloneUrl must be an http(s) URL")
    }

    /** A token in the template would be written into every clone, where git takes it before the portal's and keeps it. */
    @Test
    fun `the portal's own clone URL holds no user or password`() {
        val token = example(SourceSettingKeys.GIT).put("cloneUrl", "https://x-access-token:ghp_x@github.com/{org}/{repo}.git")

        assertThat(refusal(SourceSettingKeys.GIT, token.toString())).contains("cloneUrl must hold no user or password")
    }

    @Test
    fun `a number outside its range is refused with the range`() {
        val figma = example(SourceSettingKeys.FIGMA)
        (figma["render"] as ObjectNode).put("nodesPerCall", 500)

        assertThat(refusal(SourceSettingKeys.FIGMA, figma.toString())).contains("render.nodesPerCall must be a whole number from 1 to 50")
    }

    @Test
    fun `an accepted value is stored compact, trailing slashes trimmed`() {
        val figma = example(SourceSettingKeys.FIGMA).put("apiUrl", "https://api.figma.com/")
        val pretty = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(figma)

        assertThat(sources.validate(SourceSettingKeys.FIGMA, pretty)).isEqualTo(ExampleSources.values.getValue(SourceSettingKeys.FIGMA))
    }

    @Test
    fun `the collector's switches are true or false and its threads a few`() {
        val collector = example(SourceSettingKeys.COLLECTOR).put("enabled", "yes").put("threads", 9)

        assertThat(refusal(SourceSettingKeys.COLLECTOR, collector.toString()))
            .contains("enabled must be true or false")
            .contains("threads must be a whole number from 1 to 4")
    }

    @Test
    fun `a run may be allowed more fresh snapshots than the default, and it round-trips`() {
        val collector = example(SourceSettingKeys.COLLECTOR)
        (collector["requests"] as ObjectNode).put("refreshesPerRun", 5)

        val stored = sources.validate(SourceSettingKeys.COLLECTOR, collector.toString())

        assertThat(stored).contains("\"refreshesPerRun\":5")
        assertThat(sourceSettingsOf(mapOf(SourceSettingKeys.COLLECTOR to stored)).collector().requests.refreshes).isEqualTo(5)
    }

    @Test
    fun `a Figma read may be given a ceiling on how long it waits for its turn, and it round-trips`() {
        val figma = example(SourceSettingKeys.FIGMA)
        (figma["pace"] as ObjectNode).put("maxQueueWaitMs", 600_000)

        val stored = sources.validate(SourceSettingKeys.FIGMA, figma.toString())

        assertThat(stored).contains("\"defaultRetryWaitMs\":30000,\"maxQueueWaitMs\":600000}")
        assertThat(sourceSettingsOf(mapOf(SourceSettingKeys.FIGMA to stored)).figma().pace.maxQueueWaitMs).isEqualTo(600_000L)
        assertThat(sources.figma().pace.maxQueueWaitMs).describedAs("left out, there is none").isNull()
    }

    /** A ceiling shorter than one interval would fail the read next in line, whose turn is one interval off. */
    @Test
    fun `a queue ceiling shorter than one interval, or longer than an hour, is refused`() {
        val figma = example(SourceSettingKeys.FIGMA)
        val pace = figma["pace"] as ObjectNode

        for (ceiling in listOf(pace["intervalMs"].asLong() - 1, 3_600_001L)) {
            pace.put("maxQueueWaitMs", ceiling)

            assertThat(refusal(SourceSettingKeys.FIGMA, figma.toString()))
                .describedAs("$ceiling")
                .contains("pace.maxQueueWaitMs must be a whole number from 6000 to 3600000")
        }
    }

    @Test
    fun `refreshesPerRun is a whole number from 0 to 20`() {
        val collector = example(SourceSettingKeys.COLLECTOR)
        (collector["requests"] as ObjectNode).put("refreshesPerRun", 99)

        assertThat(refusal(SourceSettingKeys.COLLECTOR, collector.toString()))
            .contains("requests.refreshesPerRun must be a whole number from 0 to 20")
    }

    @Test
    fun `a link rule names a kind the collector knows and finds the id in a group`() {
        val collector = example(SourceSettingKeys.COLLECTOR)
        val links = collector["links"] as ArrayNode
        (links[0] as ObjectNode).put("kind", "confluence").put("extra", 1)
        (links[1] as ObjectNode).put("match", "(")
        links.addObject().put("kind", "figma").put("match", """figma\.com""")

        assertThat(refusal(SourceSettingKeys.COLLECTOR, collector.toString()))
            .contains("links[0].kind must be one of jira, figma")
            .contains("links[0].extra is not a setting of this connector")
            .contains("links[1].match must be a regular expression")
            .contains("links[2].match must capture the id in a group")
    }

    @Test
    fun `the link rules are a list of objects`() {
        val notAList = example(SourceSettingKeys.COLLECTOR).put("links", "jira")
        val notObjects = example(SourceSettingKeys.COLLECTOR)
        (notObjects["links"] as ArrayNode).add("jira")

        assertThat(refusal(SourceSettingKeys.COLLECTOR, notAList.toString())).contains("links must be a list")
        assertThat(refusal(SourceSettingKeys.COLLECTOR, notObjects.toString())).contains("links[2] must be an object")
    }

    @Test
    fun `the collector's setting cannot be emptied - snapshots depend on it`() {
        assertThat(refusal(SourceSettingKeys.COLLECTOR, " ")).contains("sources.collector cannot be empty: task snapshots depend on it")
    }

    @Test
    fun `an optional connector's section may be emptied - that turns it off`() {
        assertThat(sources.validate(SourceSettingKeys.CONFLUENCE, "  ")).isEmpty()
        assertThat(sourceSettingsOf(mapOf(SourceSettingKeys.CONFLUENCE to "")).confluence()).isNull()
        assertThat(sourceSettingsOf(emptyMap()).confluenceSection()).isNull()
    }

    @Test
    fun `a section that is not enabled is off, and still there to be tested`() {
        assertThat(sources.confluence()).isNull()
        assertThat(sources.confluenceSection()?.enabled).isFalse()

        val on = example(SourceSettingKeys.CONFLUENCE).put("enabled", true).toString()
        assertThat(sourceSettingsOf(mapOf(SourceSettingKeys.CONFLUENCE to on)).confluence()?.siteUrl)
            .isEqualTo("https://acme.atlassian.net")
    }

    @Test
    fun `a Confluence section is read as strictly as any other`() {
        val confluence = example(SourceSettingKeys.CONFLUENCE).put("apiUrl", "atlassian").put("pagesPerSnapshot", 500)
        (confluence["images"] as ObjectNode).remove("maxBytes")

        assertThat(refusal(SourceSettingKeys.CONFLUENCE, confluence.toString()))
            .contains("apiUrl must be an absolute http(s) URL")
            .contains("pagesPerSnapshot must be a whole number from 0 to 50")
            .contains("images.maxBytes is missing")
    }

    private fun dataApiWith(edit: (ObjectNode) -> Unit): String = example(SourceSettingKeys.DATA_API).also(edit).toString()

    private fun jobStep(
        dataApi: ObjectNode,
        index: Int,
    ) = (dataApi.at("/recipes/job/steps") as ArrayNode)[index] as ObjectNode

    @Test
    fun `a recipe call is GET or POST of a path the allow list lets through`() {
        val refusal =
            refusal(
                SourceSettingKeys.DATA_API,
                dataApiWith { dataApi ->
                    jobStep(dataApi, 1).put("call", "DELETE /jobs/{id}")
                    jobStep(dataApi, 2).put("call", "GET /jobs/{id}?page=1")
                    (dataApi["allow"] as ObjectNode).putArray("POST")
                    (dataApi.at("/recipes/account/steps/1") as ObjectNode).put("title", "Status")
                },
            )

        assertThat(refusal)
            .contains("recipes.job.steps[1].call must be GET or POST and a path")
            .contains("recipes.job.steps[2].call must be a path without a query")
            .contains("recipes.account.steps[1].call is not on the allow list")
    }

    @Test
    fun `a placeholder names the id, an earlier answer, or the item of an each - nothing else`() {
        val refusal =
            refusal(
                SourceSettingKeys.DATA_API,
                dataApiWith { dataApi ->
                    jobStep(dataApi, 1).put("call", "GET /jobs/{account.id}/logs")
                    jobStep(dataApi, 2).put("title", "Rules of {each.id}")
                    (dataApi.at("/recipes/job/follow/0") as ObjectNode).put("id", "{nobody.id}")
                },
            )

        assertThat(refusal)
            .contains("recipes.job.steps[1].call names {account.id}, which is neither the id nor a path into an earlier step's answer")
            .contains("recipes.job.steps[2].title uses {each.id} outside a step with each")
            .contains("recipes.job.follow[0].id names {nobody.id}")
    }

    @Test
    fun `only a body value that is one placeholder may name a whole answer`() {
        val accepted =
            dataApiWith { dataApi ->
                (dataApi.at("/recipes/account/steps/1/body") as ObjectNode).put("account", "{account}")
            }
        sources.validate(SourceSettingKeys.DATA_API, accepted)

        val refusal = refusal(SourceSettingKeys.DATA_API, dataApiWith { dataApi -> jobStep(dataApi, 1).put("title", "Log of {job}") })

        assertThat(refusal).contains("recipes.job.steps[1].title names all of {job}: only a value fits here, like {job.id}")
    }

    @Test
    fun `links and follows name recipes that exist, and a recipe takes no built-in kind's name`() {
        val refusal =
            refusal(
                SourceSettingKeys.DATA_API,
                dataApiWith { dataApi ->
                    (dataApi.at("/links/0") as ObjectNode).put("recipe", "acme-payout")
                    (dataApi.at("/recipes/job/follow/0") as ObjectNode).put("recipe", "job")
                    (dataApi["recipes"] as ObjectNode).set<ObjectNode>("jira", dataApi.at("/recipes/account").deepCopy())
                },
            )

        assertThat(refusal)
            .contains("links[0].recipe must name a recipe")
            .contains("recipes.job.follow[0].recipe must name another recipe")
            .contains("recipes.jira must be named in lowercase letters")
    }

    @Test
    fun `a body goes with a POST only, and the check is a GET the allow list allows`() {
        val refusal =
            refusal(
                SourceSettingKeys.DATA_API,
                dataApiWith { dataApi ->
                    jobStep(dataApi, 1).putObject("body").put("x", 1)
                    dataApi.put("check", "/../admin")
                },
            )

        assertThat(refusal)
            .contains("recipes.job.steps[1].body goes with a POST only")
            .contains("check must be a path the allow list lets GET reach")
    }

    @Test
    fun `the allow list's globs - one segment for a star, any number for two`() {
        val allow = PathAllowList(get = listOf("/jobs/*", "/accounts/**"), post = listOf("/**/query"))

        assertThat(allow.permits("GET", "/jobs/1")).isTrue()
        assertThat(allow.permits("GET", "/jobs/1/logs")).isFalse()
        assertThat(allow.permits("GET", "/accounts/1/companies/2/settings")).isTrue()
        assertThat(allow.permits("POST", "/accounts/query")).isTrue()
        assertThat(allow.permits("POST", "/jobs/1")).isFalse()
        assertThat(allow.permits("DELETE", "/jobs/1")).isFalse()
        assertThat(allow.permits("GET", "/accounts/../admin")).isFalse()
    }

    @Test
    fun `the allow list judges each segment decoded - no encoding steps around it`() {
        val allow = PathAllowList(get = listOf("/jobs/*"), post = emptyList())

        assertThat(allow.permits("GET", "/jobs/..%2F..%2Fadmin")).isFalse()
        assertThat(allow.permits("GET", "/jobs/%2e%2e")).isFalse()
        assertThat(allow.permits("GET", "/jobs/a%5Cb")).isFalse()
        assertThat(allow.permits("GET", "/jobs/50%")).isFalse()
        assertThat(allow.permits("GET", "/jobs/Stripe%20US")).isTrue()
    }

    @Test
    fun `a log source's query fills in the id and the limit, and its window reads a path of the data API with the id`() {
        val cloudwatch = example(SourceSettingKeys.CLOUDWATCH)
        val job = cloudwatch.at("/logs/job-logs") as ObjectNode
        job.put("query", "fields @message | filter @message like /{id}/")
        (job["window"] as ObjectNode).put("api", "/jobs/{job.id}")
        (cloudwatch["masks"] as ArrayNode).addObject().put("match", "(a)").put("replace", "$2")
        cloudwatch.put("region", "Oregon")

        assertThat(refusal(SourceSettingKeys.CLOUDWATCH, cloudwatch.toString()))
            .contains("logs.job-logs.query must use {id} and {limit}, and no other placeholder")
            .contains("logs.job-logs.window.api must be a path of the data API whose only placeholder is {id}")
            .contains("masks[6].replace names a group the expression does not have")
            .contains("region must look like us-west-2")
    }

    @Test
    fun `a log source may preload with a recipe, a few at most`() {
        val cloudwatch = example(SourceSettingKeys.CLOUDWATCH)
        (cloudwatch.at("/logs/job-logs") as ObjectNode).putObject("preload").put("with", "job").put("max", 3)

        val stored = sources.validate(SourceSettingKeys.CLOUDWATCH, cloudwatch.toString())

        assertThat(stored).contains("\"preload\":{\"with\":\"job\",\"max\":3}")
        (cloudwatch.at("/logs/job-logs/preload") as ObjectNode).put("with", "Acme Job").put("max", 50)
        assertThat(refusal(SourceSettingKeys.CLOUDWATCH, cloudwatch.toString()))
            .contains("logs.job-logs.preload.with must look like jobs")
            .contains("logs.job-logs.preload.max must be a whole number from 1 to 20")
    }

    @Test
    fun `Confluence keeps out the pages and folders its exclude list names, by link or by id`() {
        val confluence = example(SourceSettingKeys.CONFLUENCE)
        confluence
            .putArray("exclude")
            .add("https://acme.atlassian.net/wiki/spaces/Team/folder/8800100200")
            .add("8800100201")

        val stored = sources.validate(SourceSettingKeys.CONFLUENCE, confluence.toString())
        val config = sourceSettingsOf(mapOf(SourceSettingKeys.CONFLUENCE to stored)).confluenceSection()!!

        assertThat(config.excludedIds).containsExactlyInAnyOrder("8800100200", "8800100201")
        assertThat(config.excludedSpaces).isEmpty()
        (confluence["exclude"] as ArrayNode).add("https://other.atlassian.net/wiki/spaces/X/folder/1").add("Team")
        assertThat(refusal(SourceSettingKeys.CONFLUENCE, confluence.toString()))
            .contains("exclude[2] must be a link to a space, a page or a folder of https://acme.atlassian.net, or a page or folder id")
            .contains("exclude[3] must be a link to a space, a page or a folder")
    }

    @Test
    fun `a space link keeps out the whole space`() {
        val confluence = example(SourceSettingKeys.CONFLUENCE)
        confluence.putArray("exclude").add("https://acme.atlassian.net/wiki/spaces/Team/overview")

        val stored = sources.validate(SourceSettingKeys.CONFLUENCE, confluence.toString())
        val config = sourceSettingsOf(mapOf(SourceSettingKeys.CONFLUENCE to stored)).confluenceSection()!!

        assertThat(config.excludedSpaces).containsExactly("team")
        assertThat(config.excludedIds).isEmpty()
        assertThat(config.excludes).isTrue()
    }

    @Test
    fun `the phases read off, per task or all, and wait half an hour at most`() {
        assertThat(
            sources.validate(SourceSettingKeys.PHASES, """{"read":"per-task","waitSeconds":0}"""),
        ).isEqualTo("""{"read":"per-task","waitSeconds":0}""")
        assertThat(refusal(SourceSettingKeys.PHASES, """{"read":"some","waitSeconds":3600}"""))
            .contains("read must be one of off, per-task, all")
            .contains("waitSeconds must be a whole number from 0 to 600")
        assertThat(refusal(SourceSettingKeys.PHASES, " ")).contains("cannot be empty")
    }

    /** [key]'s row on [level], the seed organization's or its project's where the level has an organization or a project. */
    private fun rowOf(
        key: String,
        level: SettingLevel,
    ) = SettingsEntry(
        key = key,
        value = "{}",
        category = SettingsCategory.DELIVERY_SETTING,
        orgId = SeedTenancy.ORG_ID.takeIf { level != SettingLevel.PLATFORM },
        projectId = SeedTenancy.PROJECT_ID.takeIf { level == SettingLevel.PROJECT },
    )

    @Test
    fun `a connector setting cannot be deleted - the portal reads it`() {
        SourceSettingKeys.ALL.forEach { key ->
            assertThatThrownBy { sources.checkDeletable(rowOf(key, SettingScopes.levelOf(key, SettingsCategory.DELIVERY_SETTING))) }
                .isInstanceOf(ResponseStatusException::class.java)
                .hasMessageContaining("$key cannot be deleted")
        }
    }

    /** One key may have a row on several levels now; only the row on its own level is what the portal falls back to. */
    @Test
    fun `a connector's row on another level than its own may be deleted`() {
        sources.checkDeletable(rowOf(SourceSettingKeys.JIRA, SettingLevel.PROJECT))
        sources.checkDeletable(rowOf(SourceSettingKeys.COLLECTOR, SettingLevel.ORG))
    }

    @Test
    fun `any other setting may be deleted as before`() {
        sources.checkDeletable(rowOf("delivery.max-turns-per-phase", SettingLevel.PROJECT))
    }

    @Test
    fun `a missing setting is a loud error when it is read, never a silent default`() {
        val empty = sourceSettingsOf(emptyMap())

        assertThatThrownBy { empty.jira() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("sources.jira")
    }
}
