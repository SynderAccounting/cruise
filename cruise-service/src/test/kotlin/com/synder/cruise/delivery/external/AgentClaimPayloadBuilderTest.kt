package com.synder.cruise.delivery.external

import com.synder.cruise.configuration.JacksonConfiguration
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.JiraHandoverSettings
import com.synder.cruise.delivery.docs.PhaseDocumentReader
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionMode
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseDocuments
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.dto.AgentFeedback
import com.synder.cruise.delivery.dto.AgentSourcesRef
import com.synder.cruise.delivery.dto.FeedbackSource
import com.synder.cruise.delivery.external.service.EXTERNAL_WORKER_ID
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.JiraContext
import com.synder.cruise.delivery.service.JiraContextSection
import com.synder.cruise.delivery.service.JiraPhaseContextReader
import com.synder.cruise.integration.jira.JiraComment
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.canonicalSourceSettings
import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.service.PhaseSnapshot
import com.synder.cruise.sources.collector.service.SnapshotReadingService
import java.nio.file.Path
import java.time.Instant
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule

/**
 * What an external agent is told about the ticket. The claim payload is its ONLY source — it has no
 * Jira credentials and no prompt — so anything the local prompt renders and this omits is something
 * the external executor decides without.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AgentClaimPayloadBuilderTest {
    @Mock lateinit var taskRepository: DeliveryTaskRepository

    @Mock lateinit var settings: DeliverySettingsResolver

    @Mock lateinit var reader: JiraPhaseContextReader

    @Mock lateinit var documentReader: PhaseDocumentReader

    private val mapper = JacksonConfiguration().objectMapper()

    private lateinit var builder: AgentClaimPayloadBuilder
    private lateinit var task: DeliveryTask

    @BeforeEach
    fun setUp() {
        builder =
            AgentClaimPayloadBuilder(
                taskRepository,
                settings,
                reader,
                documentReader,
                mapper,
                JiraHandoverSettings(settings),
                canonicalSourceSettings(),
            )
        `when`(settings.getString(anyString(), anyString())).thenAnswer { it.arguments[1] }
        // The base branch has no default: a project names it.
        Mockito.lenient().`when`(settings.getString(DeliverySettingKeys.BASE_BRANCH, "")).thenReturn("production")
        `when`(settings.getBoolean(anyString(), ArgumentMatchers.anyBoolean())).thenAnswer { it.arguments[1] }
        `when`(settings.getInt(anyString(), ArgumentMatchers.anyInt())).thenAnswer { it.arguments[1] }
        `when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("acme-org")
        task = DeliveryTask(issueKey = "ACME-38", summary = "Amazon refunds", phase = DeliveryPhase.IMPLEMENT)
        val id = UUID.randomUUID()
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(task, id)
        task.repoTargets.add(DeliveryRepoTarget(taskId = id, repo = "backend", branch = "ACME-38-AI-x"))
        `when`(taskRepository.findById(id)).thenReturn(Optional.of(task))
    }

    private fun execution(
        phaseKey: String = "IMPLEMENT",
        kind: ExecutionKind = ExecutionKind.PHASE,
    ) = PhaseExecution(
        taskId = task.id,
        kind = kind,
        issueKey = "ACME-38",
        repo = "backend",
        branch = "ACME-38-AI-x",
        phaseKey = phaseKey,
        attempt = 1,
        workerId = EXTERNAL_WORKER_ID,
        state = ExecutionState.CLAIMED,
        claimToken = "tok",
    ).apply {
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(this, UUID.randomUUID())
    }

    private fun context(
        sections: List<JiraContextSection> = emptyList(),
        notes: List<String> = emptyList(),
        comments: List<JiraComment> = emptyList(),
    ) = JiraContext(
        description = "the body",
        acceptanceCriteria = null,
        issueType = "Task",
        affectedProducts = "Payments",
        priority = null,
        customSections = sections,
        comments = comments,
        sourceNotes = notes,
    )

    /** The builder over a [SnapshotReadingService] answering [snapshot] for the task. */
    private fun readingSnapshot(snapshot: PhaseSnapshot?) =
        AgentClaimPayloadBuilder(
            taskRepository,
            settings,
            reader,
            documentReader,
            mapper,
            JiraHandoverSettings(settings),
            canonicalSourceSettings(),
            Mockito.mock(SnapshotReadingService::class.java) { call -> if (call.method.name == "toRead") snapshot else null },
        )

    private val snapshot =
        PhaseSnapshot(3, SnapshotStatus.READY, Path.of("/opt/repos/.sources/ACME-38/snap-3"), Instant.parse("2026-10-18T09:00:00Z"), null)

    @Test
    fun `a task whose phases read the snapshot points every run at it, through the agent's read API`() {
        val implement = execution()
        val research = execution(phaseKey = "RESEARCH")
        val round = execution(phaseKey = "REVIEW", kind = ExecutionKind.REVIEW_REWORK)
        val builder = readingSnapshot(snapshot)

        assertThat(builder.build(implement).sources)
            .isEqualTo(AgentSourcesRef("/api/agent/sources/${implement.id}", 3, "READY", Instant.parse("2026-10-18T09:00:00Z"), null))
        assertThat(builder.buildAnalyst(research).sources!!.url).isEqualTo("/api/agent/sources/${research.id}")
        assertThat(builder.build(round).sources!!.url).isEqualTo("/api/agent/sources/${round.id}")
    }

    /** What the web layer writes: an agent on an older brief never meets the field on a task that does not read the snapshot. */
    @Test
    fun `the work order of any other task has no sources field at all`() {
        val web = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
        val exec = execution()

        assertThat(web.writeValueAsString(readingSnapshot(null).build(exec))).doesNotContain("\"sources\"")
        assertThat(web.writeValueAsString(readingSnapshot(null).buildAnalyst(execution(phaseKey = "RESEARCH")))).doesNotContain("\"sources\"")
        assertThat(web.writeValueAsString(builder.build(exec))).doesNotContain("\"sources\"")
        assertThat(web.writeValueAsString(readingSnapshot(snapshot).build(exec))).contains(
            "\"sources\":{\"url\":\"/api/agent/sources/${exec.id}\",\"snapshot\":3,\"status\":\"READY\"," +
                "\"collectedAt\":\"2026-10-18T09:00:00Z\",\"staleSince\":null}",
        )
    }

    /** The regression this test exists for: the tab we wired into local prompts was dropped here. */
    @Test
    fun `the configured extra Jira fields travel to the agent`() {
        `when`(reader.read(task)).thenReturn(
            context(sections = listOf(JiraContextSection("Technical details", "Use the bulk export API."))),
        )

        val jira = builder.build(execution()).jira!!

        assertThat(jira.sections).singleElement().satisfies({
            assertThat(it.label).isEqualTo("Technical details")
            assertThat(it.text).isEqualTo("Use the bulk export API.")
        })
    }

    @Test
    fun `the source notes travel too — the agent must not guess what it was not given`() {
        `when`(reader.read(task)).thenReturn(context(notes = listOf("Description: 9 characters, complete.", "Attachments: none.")))

        assertThat(builder.build(execution()).jira!!.sourceNotes)
            .containsExactly("Description: 9 characters, complete.", "Attachments: none.")
    }

    @Test
    fun `comments carry their timestamp and author, oldest first`() {
        `when`(reader.read(task)).thenReturn(
            context(
                comments =
                    listOf(
                        JiraComment(author = "Anna", created = Instant.parse("2026-08-14T09:12:00Z"), text = "exclude refunds"),
                        JiraComment(author = null, created = null, text = "agreed"),
                    ),
            ),
        )

        assertThat(builder.build(execution()).jira!!.comments)
            .containsExactly("[2026-08-14 09:12] Anna: exclude refunds", "[unknown time] ?: agreed")
    }

    @Test
    fun `the issue type and affected products are named`() {
        `when`(reader.read(task)).thenReturn(context())

        val jira = builder.build(execution()).jira!!

        assertThat(jira.issueType).isEqualTo("Task")
        assertThat(jira.affectedProducts).isEqualTo("Payments")
    }

    /** A Jira hiccup must not fail the claim: the docs handoff still carries the analysis. */
    @Test
    fun `an unreadable Jira leaves the rest of the work order intact`() {
        `when`(reader.read(task)).thenThrow(RuntimeException("502"))

        val payload = builder.build(execution())

        assertThat(payload.jira).isNull()
        assertThat(payload.repos).singleElement().satisfies({ assertThat(it.repo).isEqualTo("backend") })
        assertThat(payload.lease.heartbeatSeconds).isEqualTo(AgentClaimPayloadBuilder.HEARTBEAT_SECONDS)
    }

    @Test
    fun `the clone url is the org's SSH remote — the agent has no portal token`() {
        `when`(reader.read(task)).thenReturn(context())

        assertThat(
            builder
                .build(execution())
                .repos
                .single()
                .cloneUrl,
        ).isEqualTo("git@github.com:acme-org/backend.git")
    }

    // ── The analysis work order ──────────────────────────────────────────────────

    @Test
    fun `the analysis work order names the document the phase has to produce`() {
        `when`(reader.read(task)).thenReturn(context())

        val payload = builder.buildAnalyst(execution(phaseKey = "RESEARCH"))

        assertThat(payload.phase).isEqualTo("RESEARCH")
        assertThat(payload.rules.documentName).isEqualTo("research.md")
        assertThat(payload.rules.documentSections).isEqualTo(PhaseDocuments.sectionsOf(DeliveryPhase.RESEARCH))
        assertThat(payload.rules.documentSections).startsWith("Overview")
        assertThat(payload.repos).singleElement().satisfies({
            assertThat(it.repo).isEqualTo("backend")
            assertThat(it.baseBranch).isEqualTo("production")
            assertThat(it.cloneUrl).isEqualTo("git@github.com:acme-org/backend.git")
        })
    }

    /** One base path per agent: an analyst configured with /api/agent/analyst never has to leave it. */
    @Test
    fun `attachment urls stay under the analyst's own base path`() {
        `when`(reader.read(task)).thenReturn(context().copy(attachmentPaths = listOf("/tmp/0-mock.png")))

        val exec = execution(phaseKey = "DESIGN")

        assertThat(builder.buildAnalyst(exec).jira!!.attachmentUrls)
            .containsExactly("/api/agent/analyst/executions/${exec.id}/attachments/0")
        assertThat(builder.build(exec).jira!!.attachmentUrls)
            .containsExactly("/api/agent/executions/${exec.id}/attachments/0")
    }

    @Test
    fun `a non-analysis execution has no analysis work order`() {
        assertThatThrownBy { builder.buildAnalyst(execution()) }.hasMessageContaining("not an analysis phase")
    }

    @Test
    fun `an IMPLEMENT order names implement_md and a review round names review_md`() {
        val rework =
            PhaseExecution(
                taskId = task.id,
                kind = ExecutionKind.REVIEW_REWORK,
                issueKey = "ACME-38",
                repo = "backend",
                branch = "ACME-38-AI-x",
                phaseKey = "REVIEW",
                attempt = 1,
                workerId = EXTERNAL_WORKER_ID,
                state = ExecutionState.CLAIMED,
                claimToken = "tok",
            ).apply {
                BaseEntity::class.java
                    .getDeclaredField("id")
                    .apply { isAccessible = true }
                    .set(this, UUID.randomUUID())
            }

        val implement = builder.build(execution()).rules
        val review = builder.build(rework).rules

        assertThat(implement.documentName).isEqualTo("implement.md")
        assertThat(review.documentName).isEqualTo("review.md")
        assertThat(implement.portalWritesTheDocument).isTrue()
        assertThat(review.portalWritesTheDocument).isTrue()
    }

    // ── The QA hand-over ───────────────────────────────────────────────────────

    /** It reads every pull request and changes nothing: no document to write, no start-over, and the composer's rules. */
    private fun handoverWrites(
        notes: String,
        migration: String,
    ) {
        `when`(settings.getBoolean(DeliverySettingKeys.QA_HANDOVER_ENABLED, false)).thenReturn(true)
        `when`(settings.getString(DeliverySettingKeys.QA_HANDOVER_NOTES_FIELD, "off")).thenReturn(notes)
        `when`(settings.getString(DeliverySettingKeys.QA_HANDOVER_MIGRATION_FIELD, "off")).thenReturn(migration)
    }

    @Test
    fun `a QA hand-over order covers every repository with a pull request and names what its answer is held to`() {
        handoverWrites(notes = "customfield_10000", migration = "customfield_10001")
        task.phase = DeliveryPhase.REVIEW
        task.repoTargets.single().prUrl = "https://github.com/acme-org/backend/pull/7602"
        task.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = "listener", branch = "ACME-38-AI-x"))
        `when`(documentReader.read(anyString(), anyString(), anyString(), ArgumentMatchers.anyCollection()))
            .thenAnswer { mapOf("names" to (it.arguments[3] as Collection<*>).joinToString(",")) }
        val order = builder.build(execution("REVIEW", ExecutionKind.QA_HANDOVER))

        assertThat(order.kind).isEqualTo("QA_HANDOVER")
        assertThat(order.repos.map { it.repo }).containsExactly("backend")
        assertThat(order.repos.single().prNumber).isEqualTo(7602)
        assertThat(order.repos.single().startOver).isFalse()
        assertThat(order.repos.single().docs["names"]).isEqualTo("implement.md,review.md")
        assertThat(order.rules.documentName).isEmpty()
        val rules = order.rules.handover!!
        assertThat(rules.lists).containsExactly("whatToTestOnTopOfTheTicket", "whatElseCouldBeAffected", "migrationConfig")
        assertThat(rules.qaSections).containsExactly("What to test on top of the ticket:", "What else could be affected:")
        assertThat(rules.emptyQaSection).isEqualTo("Nothing to add.")
        assertThat(rules.noMigrations).isEqualTo("None")
        assertThat(rules.maxItems).containsEntry("whatToTestOnTopOfTheTicket", 6).containsEntry("migrationConfig", 5)
        assertThat(order.brief).isNull()
    }

    @Test
    fun `a QA hand-over order asks only for the lists of the fields Settings has it write`() {
        handoverWrites(notes = "off", migration = "customfield_10001")
        task.phase = DeliveryPhase.REVIEW
        task.repoTargets.single().prUrl = "https://github.com/acme-org/backend/pull/7602"

        val rules = builder.build(execution("REVIEW", ExecutionKind.QA_HANDOVER)).rules.handover!!

        assertThat(rules.lists).containsExactly("migrationConfig")
        assertThat(rules.maxItems).containsOnlyKeys("migrationConfig")
        assertThat(rules.qaSections).isEmpty()
    }

    @Test
    fun `an IMPLEMENT order carries no hand-over rules`() {
        assertThat(builder.build(execution()).rules.handover).isNull()
    }

    // ── Tests left to CI ───────────────────────────────────────────────────────

    @Test
    fun `by default the agent writes and runs tests, TDD included`() {
        val rules = builder.build(execution()).rules

        assertThat(rules.runTests).isTrue()
        assertThat(rules.tddRequired).isTrue()
    }

    @Test
    fun `tests left to CI reach the agent as runTests false, and take TDD with them`() {
        `when`(settings.getBoolean(DeliverySettingKeys.RUN_TESTS_IN_SESSIONS, true)).thenReturn(false)

        val rules = builder.build(execution()).rules

        assertThat(rules.runTests).isFalse()
        assertThat(rules.tddRequired).isFalse()
    }

    /** A red build is the one job that is ABOUT the tests: a round that may not run them could not do it. */
    @Test
    fun `a CI round may run the tests even when sessions leave them to CI`() {
        `when`(settings.getBoolean(DeliverySettingKeys.RUN_TESTS_IN_SESSIONS, true)).thenReturn(false)

        assertThat(builder.build(reviewRound(FeedbackSource.CI)).rules.runTests).isTrue()
        assertThat(builder.build(reviewRound(FeedbackSource.PR_COMMENTS)).rules.runTests).isFalse()
    }

    private fun reviewRound(source: FeedbackSource) =
        PhaseExecution(
            taskId = task.id,
            kind = ExecutionKind.REVIEW_REWORK,
            issueKey = "ACME-38",
            repo = "backend",
            branch = "ACME-38-AI-x",
            phaseKey = "REVIEW",
            attempt = 1,
            workerId = EXTERNAL_WORKER_ID,
            state = ExecutionState.CLAIMED,
            claimToken = "tok",
        ).apply {
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
                .set(this, UUID.randomUUID())
            mode = ExecutionMode.REQUEST_CHANGES
            payloadFeedback = ReworkModes.encode(mapper, AgentFeedback(source = source, text = "the build is red"))
        }

    // ── What the run is asked to do with the work already there ────────────────

    @Test
    fun `a rework work order carries its mode, the request, and the pull request it must push to`() {
        task.repoTargets.first().prUrl = "https://github.com/acme-org/backend/pull/7519"
        val exec =
            execution().apply {
                mode = ExecutionMode.REQUEST_CHANGES
                payloadGuidance = "add a test"
                payloadFeedback = ReworkModes.encode(mapper, AgentFeedback(source = FeedbackSource.OPERATOR, text = "add a test"))
            }

        val order = builder.build(exec)

        assertThat(order.mode).isEqualTo("REQUEST_CHANGES")
        assertThat(order.feedback!!.text).isEqualTo("add a test")
        assertThat(order.repos.single().prNumber).isEqualTo(7519)
        assertThat(order.brief).isNull()
        verify(
            documentReader,
        ).read("ACME-38", "backend", "ACME-38-AI-x", PhaseDocuments.handedTo(DeliveryPhase.IMPLEMENT, amend = true, phases = task.phasesList()))
    }

    @Test
    fun `a start-over marks the repositories to reset and is handed only the earlier documents`() {
        task.repoTargets.first().attemptDiscarded = true
        val exec = execution().apply { mode = ExecutionMode.FULL_REWORK }

        val order = builder.build(exec)

        assertThat(order.repos.single().startOver).isTrue()
        verify(documentReader).read("ACME-38", "backend", "ACME-38-AI-x", PhaseDocuments.before(DeliveryPhase.IMPLEMENT, task.phasesList()))
    }

    @Test
    fun `a first start's brief travels as brief, not as feedback`() {
        val exec = execution().apply { payloadGuidance = "from the chat" }

        val order = builder.build(exec)

        assertThat(order.mode).isEqualTo("INITIAL")
        assertThat(order.brief).isEqualTo("from the chat")
        assertThat(order.feedback).isNull()
    }

    @Test
    fun `an analysis rework is handed its own previous document to revise`() {
        val exec =
            execution(phaseKey = "PLAN").apply {
                mode = ExecutionMode.REQUEST_CHANGES
                payloadFeedback = ReworkModes.encode(mapper, AgentFeedback(source = FeedbackSource.OPERATOR, text = "split it"))
            }

        val order = builder.buildAnalyst(exec)

        assertThat(order.mode).isEqualTo("REQUEST_CHANGES")
        assertThat(order.feedback!!.text).isEqualTo("split it")
        verify(
            documentReader,
        ).read("ACME-38", "backend", "ACME-38-AI-x", PhaseDocuments.handedTo(DeliveryPhase.PLAN, amend = true, phases = task.phasesList()))
    }
}
