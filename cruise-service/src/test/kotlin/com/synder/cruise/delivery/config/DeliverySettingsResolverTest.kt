package com.synder.cruise.delivery.config

import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.settings.service.SettingsLookup
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TestTenancy
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

@ExtendWith(MockitoExtension::class)
class DeliverySettingsResolverTest {
    @Mock lateinit var repo: SettingsRepository

    private fun entry(
        key: String,
        value: String,
    ) = SettingsEntry(key = key, value = value, category = SettingsCategory.DELIVERY_SETTING, encrypted = false)

    private fun resolver(tenant: Tenant? = TestTenancy.SEED) = DeliverySettingsResolver(SettingsLookup(repo) { tenant })

    @Test
    fun `getInt returns parsed value`() {
        `when`(repo.findAllByKey("k")).thenReturn(listOf(entry("k", "5")))
        assertEquals(5, resolver().getInt("k", 2))
    }

    @Test
    fun `getInt falls back on missing key`() {
        `when`(repo.findAllByKey("k")).thenReturn(emptyList())
        assertEquals(2, resolver().getInt("k", 2))
    }

    @Test
    fun `getInt falls back on unparseable value`() {
        `when`(repo.findAllByKey("k")).thenReturn(listOf(entry("k", "abc")))
        assertEquals(2, resolver().getInt("k", 2))
    }

    @Test
    fun `getBoolean parses true`() {
        `when`(repo.findAllByKey("k")).thenReturn(listOf(entry("k", "true")))
        assertEquals(true, resolver().getBoolean("k", false))
    }

    @Test
    fun `getList splits json array`() {
        `when`(repo.findAllByKey("k")).thenReturn(listOf(entry("k", """["a","b","c"]""")))
        assertEquals(listOf("a", "b", "c"), resolver().getList("k", emptyList()))
    }

    /** "Leave empty to turn both off": a dev-testing label saved empty is no label, not whatever the reader passes as a default. */
    @Test
    fun `a setting whose emptiness is a choice reads as empty when saved empty, and as its default when missing`() {
        val key = DeliverySettingKeys.QA_DEV_TESTING_LABEL
        `when`(repo.findAllByKey(key)).thenReturn(listOf(entry(key, "")))
        assertEquals("", resolver().getString(key, "dev.testing"))

        `when`(repo.findAllByKey(key)).thenReturn(emptyList())
        assertEquals("dev.testing", resolver().getString(key, "dev.testing"))
    }

    @Test
    fun `a setting saved empty is read from the database once until the next write`() {
        val key = DeliverySettingKeys.JIRA_SYNC_LABEL
        `when`(repo.findAllByKey(key)).thenReturn(listOf(entry(key, "")))
        val resolver = resolver()

        repeat(3) { assertEquals("", resolver.getString(key, "AI")) }

        verify(repo, times(1)).findAllByKey(key)
    }

    /**
     * Most settings are unset, and each card of a list reads several: an unset one is remembered as unset, not asked of
     * the database again on every read, until the next write forgets it — and a row saved then is read.
     */
    @Test
    fun `an unset setting is read from the database once until the next write`() {
        val key = DeliverySettingKeys.REVIEWERS_BOTS
        `when`(repo.findAllByKey(key)).thenReturn(emptyList())
        val resolver = resolver()

        repeat(3) { assertEquals(emptySet<String>(), resolver.botLogins()) }
        `when`(repo.findAllByKey(key)).thenReturn(listOf(entry(key, "ci-bot")))
        assertEquals(emptySet<String>(), resolver.botLogins())
        resolver.evict()

        assertEquals(setOf("ci-bot"), resolver.botLogins())
        verify(repo, times(2)).findAllByKey(key)
    }

    /**
     * A Save changes checks a value against the settings saved before it in the same Save: a setting the transaction wrote
     * is read as it wrote it, not as the cache last read it — unset — and what it wrote is not cached before it commits.
     */
    @Test
    fun `a setting the transaction running now wrote is read from the database until it ends, and not cached`() {
        val key = DeliverySettingKeys.S3_REGION
        `when`(repo.findAllByKey(key)).thenReturn(emptyList())
        val resolver = resolver()
        assertEquals("", resolver.getString(key, ""))

        TransactionSynchronizationManager.initSynchronization()
        try {
            `when`(repo.findAllByKey(key)).thenReturn(listOf(entry(key, "eu-central-1")))
            SettingsWrittenNow.mark(key)
            repeat(2) { assertEquals("eu-central-1", resolver.getString(key, "")) }
            TransactionSynchronizationManager.getSynchronizations().forEach { it.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK) }
        } finally {
            TransactionSynchronizationManager.clearSynchronization()
        }

        assertEquals("", resolver.getString(key, ""), "rolled back: the cache still holds what was committed")
        verify(repo, times(3)).findAllByKey(key)
    }

    @Test
    fun `getString falls back on blank`() {
        `when`(repo.findAllByKey("k")).thenReturn(listOf(entry("k", "  ")))
        assertEquals("def", resolver().getString("k", "def"))
    }

    @Test
    fun `getStringListMap parses a JSON object of string arrays`() {
        `when`(repo.findAllByKey("k")).thenReturn(listOf(entry("k", """{"Default":["RESEARCH","IMPLEMENT"],"Bug":["IMPLEMENT"]}""")))
        val result = resolver().getStringListMap("k", emptyMap())
        assertEquals(listOf("RESEARCH", "IMPLEMENT"), result["Default"])
        assertEquals(listOf("IMPLEMENT"), result["Bug"])
    }

    @Test
    fun `getStringListMap returns default on invalid JSON`() {
        `when`(repo.findAllByKey("k")).thenReturn(listOf(entry("k", "not json")))
        assertEquals(mapOf("X" to listOf("Y")), resolver().getStringListMap("k", mapOf("X" to listOf("Y"))))
    }

    @Test
    fun `jiraProjectKey returns the configured project`() {
        `when`(repo.findAllByKey(DeliverySettingKeys.JIRA_PROJECT_KEY)).thenReturn(listOf(entry(DeliverySettingKeys.JIRA_PROJECT_KEY, "SET")))
        assertEquals("SET", resolver().jiraProjectKey())
    }

    @Test
    fun `jiraProjectKey throws instead of guessing a project`() {
        `when`(repo.findAllByKey(DeliverySettingKeys.JIRA_PROJECT_KEY)).thenReturn(emptyList())

        val e = assertThrows(IllegalStateException::class.java) { resolver().jiraProjectKey() }

        assertTrue(e.message!!.contains(DeliverySettingKeys.JIRA_PROJECT_KEY), "the message names the setting to fix")
    }

    @Test
    fun `requireString treats a blank value as unset`() {
        `when`(repo.findAllByKey("k")).thenReturn(listOf(entry("k", "   ")))
        assertThrows(IllegalStateException::class.java) { resolver().requireString("k") }
    }

    @Test
    fun `a project's own value wins over its organization's, which wins over the platform's`() {
        val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-web")
        val key = DeliverySettingKeys.BASE_BRANCH
        `when`(repo.findAllByKey(key)).thenReturn(
            listOf(
                entry(key, "platform"),
                SettingsEntry(key = key, value = "organization", category = SettingsCategory.DELIVERY_SETTING, orgId = acme.orgId),
                SettingsEntry(
                    key = key,
                    value = "project",
                    category = SettingsCategory.DELIVERY_SETTING,
                    orgId = acme.orgId,
                    projectId = acme.projectId,
                ),
            ),
        )

        assertEquals("project", resolver(acme).getString(key, "main"))
        assertEquals("organization", resolver(acme.copy(projectId = UUID.randomUUID())).getString(key, "main"))
        assertEquals("platform", resolver(Tenant(UUID.randomUUID(), UUID.randomUUID())).getString(key, "main"))
        assertEquals("platform", resolver(null).getString(key, "main"))
    }

    @Test
    fun `one resolver keeps each project's value apart in its cache, and a write forgets every project's`() {
        val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-web")
        val key = DeliverySettingKeys.BASE_BRANCH
        `when`(repo.findAllByKey(key)).thenReturn(
            listOf(
                SettingsEntry(
                    key = key,
                    value = "backend",
                    category = SettingsCategory.DELIVERY_SETTING,
                    orgId = SeedTenancy.ORG_ID,
                    projectId = SeedTenancy.PROJECT_ID,
                ),
                SettingsEntry(
                    key = key,
                    value = "acme",
                    category = SettingsCategory.DELIVERY_SETTING,
                    orgId = acme.orgId,
                    projectId = acme.projectId,
                ),
            ),
        )
        var current: Tenant? = TestTenancy.SEED
        val resolver = DeliverySettingsResolver(SettingsLookup(repo) { current })

        assertEquals("backend", resolver.getString(key, "main"))
        current = acme
        assertEquals("acme", resolver.getString(key, "main"))
        current = TestTenancy.SEED
        assertEquals("backend", resolver.getString(key, "main"))
        verify(repo, times(2)).findAllByKey(key)

        resolver.evict()
        assertEquals("backend", resolver.getString(key, "main"))
        current = acme
        assertEquals("acme", resolver.getString(key, "main"))
        verify(repo, times(4)).findAllByKey(key)
    }

    @Test
    fun `the repositories' base is a project's own directory under it`() {
        `when`(repo.findAllByKey(DeliverySettingKeys.REPOS_BASE_PATH))
            .thenReturn(listOf(entry(DeliverySettingKeys.REPOS_BASE_PATH, "/data/repos")))

        assertEquals("/data/repos/.projects/seed-seed", resolver(TestTenancy.SEED).getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos"))
        assertEquals(
            "/data/repos/.projects/acme-web",
            resolver(Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-web")).getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos"),
        )
    }

    @Test
    fun `every way of reading the repositories' base gives the project's own directory, the default included`() {
        val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-web")
        `when`(repo.findAllByKey(DeliverySettingKeys.REPOS_BASE_PATH))
            .thenReturn(listOf(entry(DeliverySettingKeys.REPOS_BASE_PATH, "/data/repos")))
        assertEquals("/data/repos/.projects/acme-web", resolver(acme).requireString(DeliverySettingKeys.REPOS_BASE_PATH))

        `when`(repo.findAllByKey(DeliverySettingKeys.REPOS_BASE_PATH)).thenReturn(emptyList())
        assertEquals("/opt/repos/.projects/acme-web", resolver(acme).getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos"))
    }

    /** The base itself is no project's directory: a project with an empty storage key is refused, by either way of reading it. */
    @Test
    fun `a project with an empty storage key is refused, never handed the base itself`() {
        `when`(repo.findAllByKey(DeliverySettingKeys.REPOS_BASE_PATH))
            .thenReturn(listOf(entry(DeliverySettingKeys.REPOS_BASE_PATH, "/data/repos")))
        val project = Tenant(UUID.randomUUID(), UUID.randomUUID(), "")
        val resolver = resolver(project)

        for (read in listOf<() -> String>(
            { resolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos") },
            { resolver.requireString(DeliverySettingKeys.REPOS_BASE_PATH) },
        )) {
            val e = assertThrows(IllegalStateException::class.java) { read() }
            assertEquals(
                "Project ${project.projectId} has an empty storage key, so no directory of its own under the repositories' base",
                e.message,
            )
        }
    }

    @Test
    fun `with no project open the repositories' base is refused`() {
        `when`(repo.findAllByKey(DeliverySettingKeys.REPOS_BASE_PATH))
            .thenReturn(listOf(entry(DeliverySettingKeys.REPOS_BASE_PATH, "/data/repos")))

        for (tenant in listOf(null, Tenant.PLATFORM, Tenant(UUID.randomUUID(), projectId = null))) {
            val e =
                assertThrows(IllegalStateException::class.java) {
                    resolver(tenant).getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")
                }
            assertTrue(e.message!!.startsWith("No project is open"), "$tenant: ${e.message}")
        }
    }

    @Test
    fun `a storage key that is not a directory name of its own is refused`() {
        `when`(repo.findAllByKey(DeliverySettingKeys.REPOS_BASE_PATH))
            .thenReturn(listOf(entry(DeliverySettingKeys.REPOS_BASE_PATH, "/data/repos")))

        for (storageKey in listOf("..", "../backend", "acme/web", "/etc", "Acme", "-acme", "acme_web", "a".repeat(64))) {
            assertThrows(IllegalArgumentException::class.java, {
                resolver(Tenant(UUID.randomUUID(), UUID.randomUUID(), storageKey)).getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")
            }, storageKey)
        }
    }

    /** Workflows differ between organizations: a step the project named no status for has none, whatever the code knows. */
    @Test
    fun `a Jira status is what the project named for the step, and nothing when it named none`() {
        val key = DeliverySettingKeys.JIRA_STATUS_MAP
        `when`(repo.findAllByKey(key)).thenReturn(listOf(entry(key, """{"workStart":" Doing ","reviewReady":"","done":7}""")))

        assertEquals("Doing", resolver().jiraStatus(JiraStep.WORK_START))
        assertNull(resolver().jiraStatus(JiraStep.REVIEW_READY), "named empty")
        assertNull(resolver().jiraStatus(JiraStep.DONE), "not a text")
        assertNull(resolver().jiraStatus(JiraStep.REWORK), "not named at all")
    }

    @Test
    fun `no Jira status is named while the map is unset, saved empty or unreadable`() {
        val key = DeliverySettingKeys.JIRA_STATUS_MAP
        for (rows in listOf(emptyList(), listOf(entry(key, " ")), listOf(entry(key, "not json")), listOf(entry(key, """["In Progress"]""")))) {
            `when`(repo.findAllByKey(key)).thenReturn(rows)
            JiraStep.entries.forEach { step -> assertNull(resolver().jiraStatus(step), "$step with $rows") }
        }
    }

    @Test
    fun `a bug's statuses are read from the bug status map alone`() {
        `when`(
            repo.findAllByKey(DeliverySettingKeys.BUG_STATUS_MAP),
        ).thenReturn(listOf(entry(DeliverySettingKeys.BUG_STATUS_MAP, """{"fixStart":"Fixing"}""")))

        assertEquals("Fixing", resolver().bugStatus(BugStep.FIX_START))
        assertNull(resolver().bugStatus(BugStep.FIX_MERGED))
    }
}
