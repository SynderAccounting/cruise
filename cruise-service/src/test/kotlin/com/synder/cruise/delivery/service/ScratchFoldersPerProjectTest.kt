package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.jira.JiraAttachment
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.settings.service.SettingsLookup
import com.synder.cruise.sources.collector.SnapshotFolder
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TestTenancy
import java.io.File
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito
import org.mockito.Mockito.`when`

/**
 * The scratch folders on disk — a ticket's images and Figma renders (`.jira-scratch/<issueKey>`), a bug fix's screenshots
 * (`.bugfix-scratch/<bugKey>-rN`) and a task's snapshots (`.sources/<issueKey>`) — are named by an issue key, which is
 * unique in one Jira only. Each lives in its project's own directory, the repositories' base as the project reads it
 * ([DeliverySettingsResolver] gives every project but the seed project `{base}/.projects/{storage key}`), so two projects with their
 * own Jira never share one: the seed project's stay where they always were.
 */
class ScratchFoldersPerProjectTest {
    @field:TempDir
    lateinit var base: File

    private var current: Tenant? = null
    private val seed = TestTenancy.SEED
    private val acmeWeb = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-web")

    private val jira: JiraClient = Mockito.mock(JiraClient::class.java)
    private lateinit var images: JiraImageStore
    private lateinit var snapshots: SnapshotFolder

    @BeforeEach
    fun setUp() {
        val rows = Mockito.mock(SettingsRepository::class.java)
        `when`(rows.findAllByKey(DeliverySettingKeys.REPOS_BASE_PATH)).thenReturn(
            listOf(
                SettingsEntry(
                    key = DeliverySettingKeys.REPOS_BASE_PATH,
                    value = base.path,
                    category = SettingsCategory.DELIVERY_SETTING,
                    encrypted = false,
                ),
            ),
        )
        val settings = DeliverySettingsResolver(SettingsLookup(rows) { current })
        images = JiraImageStore(jira, settings)
        snapshots = SnapshotFolder(settings)
    }

    /** What an agent is handed and what the agents' attachment endpoint lists: a project's own Jira's images, never another's. */
    @Test
    fun `an issue key two projects share keeps two scratch folders, each with its own Jira's images`() {
        `when`(jira.getImageAttachments("ACME-12")).thenReturn(
            listOf(JiraAttachment("shot.png", "image/png", 4, "https://jira.example/attachment/1")),
            listOf(JiraAttachment("shot.png", "image/png", 4, "https://acme.example/attachment/1")),
        )
        `when`(jira.downloadAttachment("https://jira.example/attachment/1")).thenReturn(byteArrayOf(1, 1, 1, 1))
        `when`(jira.downloadAttachment("https://acme.example/attachment/1")).thenReturn(byteArrayOf(2, 2, 2, 2))

        val seedImages = inProject(seed) { images.download("ACME-12", JiraPhaseContextReader.ATTACHMENT_ROOT, "ACME-12") }
        val webImages = inProject(acmeWeb) { images.download("ACME-12", JiraPhaseContextReader.ATTACHMENT_ROOT, "ACME-12") }

        assertThat(seedImages.paths).containsExactly(File(base, ".jira-scratch/ACME-12/0-shot.png").absolutePath)
        assertThat(webImages.paths).containsExactly(File(base, ".projects/acme-web/.jira-scratch/ACME-12/0-shot.png").absolutePath)
        assertThat(File(webImages.paths.single()).readBytes()).containsExactly(2, 2, 2, 2)
        assertThat(inProject(seed) { images.existing(JiraPhaseContextReader.ATTACHMENT_ROOT, "ACME-12") }.map { it.readBytes().toList() })
            .containsExactly(listOf<Byte>(1, 1, 1, 1))
        assertThat(inProject(acmeWeb) { images.existing(JiraPhaseContextReader.ATTACHMENT_ROOT, "ACME-12") }.map { it.readBytes().toList() })
            .containsExactly(listOf<Byte>(2, 2, 2, 2))
    }

    @Test
    fun `a bug fix's scratch folder is its project's, and so is the sweep of a day-old one`() {
        val seedFix = inProject(seed) { images.dirFor(BUGFIX_SCRATCH, "ACME-12-r0") }
        val webFix = inProject(acmeWeb) { images.dirFor(BUGFIX_SCRATCH, "ACME-12-r0") }
        assertThat(seedFix).isEqualTo(File(base, ".bugfix-scratch/ACME-12-r0"))
        assertThat(webFix).isEqualTo(File(base, ".projects/acme-web/.bugfix-scratch/ACME-12-r0"))

        val twoDaysAgo = System.currentTimeMillis() - 2 * 24 * 60 * 60 * 1000L
        listOf(seedFix, webFix).forEach {
            it.mkdirs()
            it.setLastModified(twoDaysAgo)
        }
        inProject(acmeWeb) { images.sweepStale(BUGFIX_SCRATCH) }

        assertThat(webFix).doesNotExist()
        assertThat(seedFix).isDirectory()
    }

    @Test
    fun `a task's snapshots are kept in its project's own folder`() {
        assertThat(inProject(seed) { snapshots.taskDir("ACME-12") }).isEqualTo(base.toPath().resolve(".sources/ACME-12"))
        assertThat(inProject(acmeWeb) { snapshots.taskDir("ACME-12") }).isEqualTo(base.toPath().resolve(".projects/acme-web/.sources/ACME-12"))
    }

    private fun <T> inProject(
        tenant: Tenant,
        work: () -> T,
    ): T {
        current = tenant
        return try {
            work()
        } finally {
            current = null
        }
    }

    private companion object {
        /** `DeliveryQaBugfixService`'s root, private there. */
        const val BUGFIX_SCRATCH = ".bugfix-scratch"
    }
}
