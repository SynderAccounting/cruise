package com.synder.cruise.settings.service

import com.synder.cruise.delivery.config.DeliveryScheduleManager
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.JiraHandoverSettings
import com.synder.cruise.delivery.engine.ClaudeTokenValidator
import com.synder.cruise.delivery.external.service.PhaseExecutorPolicyService
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.dto.MASKED_VALUE
import com.synder.cruise.settings.dto.SettingEntryRequest
import com.synder.cruise.settings.dto.UpdateSettingsRequest
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.shared.crypto.TEST_DATA_KEY
import com.synder.cruise.shared.crypto.service.EncryptionService
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TestTenancy
import java.sql.SQLException
import java.util.Optional
import java.util.UUID
import org.hibernate.exception.ConstraintViolationException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mock
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.lenient
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.server.ResponseStatusException

/** The key the test's own delete guard refuses: a connection a project overrides, so Reset reaches it. */
private const val GUARDED = IntegrationKeys.JIRA_URL

/** Kotlin-safe helper — bypasses null-return problem of ArgumentMatchers.any() in Kotlin. */
private fun <T> anyOfType(clazz: Class<T>): T = any(clazz)

@ExtendWith(MockitoExtension::class)
class SettingsServiceTest {
    @Mock
    lateinit var repository: SettingsRepository

    @Mock
    lateinit var deliverySettingsResolver: DeliverySettingsResolver

    @Mock
    lateinit var deliveryScheduleManager: DeliveryScheduleManager

    @Mock
    lateinit var phaseExecutorPolicyService: PhaseExecutorPolicyService

    private lateinit var settingsService: SettingsService

    /** What the request has open: the seed project unless a test opens less. */
    private var tenant: Tenant? = TestTenancy.SEED

    @BeforeEach
    fun setUp() {
        settingsService =
            SettingsService(
                repository,
                EncryptionService(TEST_DATA_KEY),
                deliverySettingsResolver,
                deliveryScheduleManager,
                listOf(phaseExecutorPolicyService, JiraHandoverSettings(deliverySettingsResolver), ClaudeTokenValidator()),
                listOf(SettingDeleteGuard { entry -> if (entry.key == GUARDED) throw IllegalStateException("${entry.key} is guarded") }),
                SettingsLookup(repository) { tenant },
            )
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(
                "boss@acme.example",
                null,
                listOf(SimpleGrantedAuthority("ROLE_MANAGER"), SimpleGrantedAuthority("ROLE_ADMIN")),
            )
        // Every value passes through the executor check; for any other key it answers the value unchanged.
        lenient()
            .`when`(phaseExecutorPolicyService.validate(anyString(), anyString()))
            .thenAnswer { it.arguments[1] }
    }

    @AfterEach
    fun clear() = SecurityContextHolder.clearContext()

    @Test
    fun `Connect with Atlassian's row is refused to the settings API`() {
        val refused =
            assertThrows(IllegalArgumentException::class.java) {
                settingsService.put(IntegrationKeys.JIRA_OAUTH, SettingLevel.ORG, SettingEntryRequest(value = "{}"))
            }
        assertEquals("JIRA_OAUTH is set by Connect with Atlassian in Organization settings → Connections → Jira", refused.message)
        verify(repository, never()).save(anyOfType(SettingsEntry::class.java))
    }

    @Test
    fun `the portal writes Connect with Atlassian's row on the organization's level, encrypted`() {
        `when`(repository.findAllByKey(IntegrationKeys.JIRA_OAUTH)).thenReturn(emptyList())
        val saved = mutableListOf<SettingsEntry>()
        `when`(repository.save(anyOfType(SettingsEntry::class.java))).thenAnswer { (it.arguments[0] as SettingsEntry).also(saved::add) }

        settingsService.putPortalKey(IntegrationKeys.JIRA_OAUTH, """{"refreshToken":"r1"}""")

        val row = saved.single()
        assertEquals(SeedTenancy.ORG_ID, row.orgId)
        assertEquals(null, row.projectId)
        assertEquals(true, row.encrypted)
        assertEquals("""{"refreshToken":"r1"}""", settingsService.decrypted(row))
    }

    @Test
    fun `the portal changes Connect with Atlassian's row in place, and deletes it`() {
        val row =
            SettingsEntry(
                key = IntegrationKeys.JIRA_OAUTH,
                value = "old",
                category = SettingsCategory.INTEGRATION_TOKEN,
                encrypted = true,
                orgId = SeedTenancy.ORG_ID,
            )
        `when`(repository.findAllByKey(IntegrationKeys.JIRA_OAUTH)).thenReturn(listOf(row))
        `when`(repository.save(row)).thenReturn(row)

        settingsService.putPortalKey(IntegrationKeys.JIRA_OAUTH, "new")
        assertEquals("new", settingsService.decrypted(row))

        assertEquals(true, settingsService.removePortalKey(IntegrationKeys.JIRA_OAUTH))
        verify(repository).delete(row)
    }

    @Test
    fun `the portal's conditional write changes the row only while it still holds what was read, and never makes one`() {
        val row =
            SettingsEntry(
                key = IntegrationKeys.JIRA_OAUTH,
                value = "",
                category = SettingsCategory.INTEGRATION_TOKEN,
                encrypted = true,
                orgId = SeedTenancy.ORG_ID,
            )
        `when`(repository.findAllByKey(IntegrationKeys.JIRA_OAUTH)).thenReturn(listOf(row))
        settingsService.putPortalKey(IntegrationKeys.JIRA_OAUTH, "r1")

        assertEquals(false, settingsService.replacePortalKey(IntegrationKeys.JIRA_OAUTH, "r9") { it == "r0" })
        assertEquals("r1", settingsService.decrypted(row))
        assertEquals(true, settingsService.replacePortalKey(IntegrationKeys.JIRA_OAUTH, "r2") { it == "r1" })
        assertEquals("r2", settingsService.decrypted(row))

        `when`(repository.findAllByKey(IntegrationKeys.JIRA_OAUTH)).thenReturn(emptyList())
        assertEquals(false, settingsService.replacePortalKey(IntegrationKeys.JIRA_OAUTH, "r3") { true })
    }

    @Test
    fun `the portal writes no other key past the pages`() {
        assertThrows(IllegalArgumentException::class.java) { settingsService.putPortalKey(IntegrationKeys.JIRA_TOKEN, "t") }
        assertThrows(IllegalArgumentException::class.java) { settingsService.removePortalKey(IntegrationKeys.JIRA_TOKEN) }
    }

    @Test
    fun `an executor setting is stored as the policy normalised it`() {
        val entry = SettingsEntry(key = DeliverySettingKeys.IMPLEMENT_EXECUTOR, value = "local", category = SettingsCategory.DELIVERY_SETTING)
        `when`(repository.findById(anyOfType(UUID::class.java))).thenReturn(Optional.of(entry))
        `when`(repository.save(anyOfType(SettingsEntry::class.java))).thenAnswer { it.arguments[0] as SettingsEntry }
        `when`(phaseExecutorPolicyService.validate(DeliverySettingKeys.IMPLEMENT_EXECUTOR, " External ")).thenReturn("external")

        settingsService.updatePlatformRow(UUID.randomUUID(), UpdateSettingsRequest(value = " External "))

        assertEquals("external", entry.value)
    }

    @Test
    fun `an executor setting the policy refuses is not stored`() {
        val entry = SettingsEntry(key = DeliverySettingKeys.IMPLEMENT_EXECUTOR, value = "local", category = SettingsCategory.DELIVERY_SETTING)
        `when`(repository.findById(anyOfType(UUID::class.java))).thenReturn(Optional.of(entry))
        `when`(phaseExecutorPolicyService.validate(DeliverySettingKeys.IMPLEMENT_EXECUTOR, "extrenal"))
            .thenThrow(ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "unknown executor"))

        assertThrows(ResponseStatusException::class.java) {
            settingsService.updatePlatformRow(UUID.randomUUID(), UpdateSettingsRequest(value = "extrenal"))
        }

        assertEquals("local", entry.value)
        verify(repository, never()).save(anyOfType(SettingsEntry::class.java))
    }

    @Test
    fun `a QA hand-over field is stored as a custom field id, or as off`() {
        val entry =
            SettingsEntry(
                key = DeliverySettingKeys.QA_HANDOVER_NOTES_FIELD,
                value = "customfield_10000",
                category = SettingsCategory.DELIVERY_SETTING,
            )
        `when`(repository.findById(anyOfType(UUID::class.java))).thenReturn(Optional.of(entry))
        `when`(repository.save(anyOfType(SettingsEntry::class.java))).thenAnswer { it.arguments[0] as SettingsEntry }

        settingsService.updatePlatformRow(UUID.randomUUID(), UpdateSettingsRequest(value = " customfield_20001 "))
        assertEquals("customfield_20001", entry.value)

        settingsService.updatePlatformRow(UUID.randomUUID(), UpdateSettingsRequest(value = "OFF"))
        assertEquals("off", entry.value)
    }

    @Test
    fun `a QA hand-over field that is no custom field is refused — not the description, not a typo`() {
        val entry =
            SettingsEntry(
                key = DeliverySettingKeys.QA_HANDOVER_MIGRATION_FIELD,
                value = "customfield_10001",
                category = SettingsCategory.DELIVERY_SETTING,
            )
        `when`(repository.findById(anyOfType(UUID::class.java))).thenReturn(Optional.of(entry))

        for (value in listOf("description", "customfield_", "customfield10033", "Notes for QA")) {
            val refusal =
                assertThrows(
                    ResponseStatusException::class.java,
                ) { settingsService.updatePlatformRow(UUID.randomUUID(), UpdateSettingsRequest(value = value)) }
            assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, refusal.statusCode)
        }

        assertEquals("customfield_10001", entry.value)
        verify(repository, never()).save(anyOfType(SettingsEntry::class.java))
    }

    /** "Leave empty to turn it off" used to answer 400: the value had to be non-blank. */
    @Test
    fun `a delivery setting can be saved empty`() {
        val entry = SettingsEntry(key = DeliverySettingKeys.REVIEWERS_BOTS, value = "helper-bot", category = SettingsCategory.DELIVERY_SETTING)
        `when`(repository.findById(anyOfType(UUID::class.java))).thenReturn(Optional.of(entry))
        `when`(repository.save(anyOfType(SettingsEntry::class.java))).thenAnswer { it.arguments[0] as SettingsEntry }

        settingsService.updatePlatformRow(UUID.randomUUID(), UpdateSettingsRequest(value = ""))

        assertEquals("", entry.value)
    }

    @Test
    fun `an integration token cannot be saved empty`() {
        val entry = SettingsEntry(key = "JIRA_TOKEN", value = "secret", category = SettingsCategory.INTEGRATION_TOKEN)
        `when`(repository.findById(anyOfType(UUID::class.java))).thenReturn(Optional.of(entry))

        assertThrows(
            IllegalArgumentException::class.java,
        ) { settingsService.updatePlatformRow(UUID.randomUUID(), UpdateSettingsRequest(value = " ")) }

        assertEquals("secret", entry.value)
        verify(repository, never()).save(anyOfType(SettingsEntry::class.java))
    }

    /** Reset deletes the open project's own row of a connection — unless a delete guard refuses it. */
    @Test
    fun `a setting a guard refuses is not deleted`() {
        `when`(repository.findAllByKey(GUARDED)).thenReturn(listOf(projectRow(GUARDED)))

        assertThrows(IllegalStateException::class.java) { settingsService.reset(GUARDED) }

        verify(repository, never()).delete(anyOfType(SettingsEntry::class.java))
    }

    @Test
    fun `a setting no guard owns is deleted as before`() {
        val entry = projectRow(IntegrationKeys.JIRA_EMAIL)
        `when`(repository.findAllByKey(IntegrationKeys.JIRA_EMAIL)).thenReturn(listOf(entry))

        settingsService.reset(IntegrationKeys.JIRA_EMAIL)

        verify(repository).delete(entry)
    }

    /** The seed project's own row of [key]. */
    private fun projectRow(key: String) =
        SettingsEntry(
            key = key,
            value = "x",
            category = SettingsCategory.INTEGRATION_TOKEN,
            orgId = SeedTenancy.ORG_ID,
            projectId = SeedTenancy.PROJECT_ID,
        )

    @Test
    fun `a server interval saved on the admin panel reschedules its job`() {
        `when`(repository.findAllByKey(DeliverySettingKeys.QUEUE_POLL_INTERVAL_MS)).thenReturn(emptyList())
        `when`(repository.save(anyOfType(SettingsEntry::class.java))).thenAnswer { it.arguments[0] as SettingsEntry }

        settingsService.putPlatform(DeliverySettingKeys.QUEUE_POLL_INTERVAL_MS, SettingEntryRequest(value = "300000"))

        verify(deliveryScheduleManager).reschedule(DeliverySettingKeys.QUEUE_POLL_INTERVAL_MS)
    }

    @Test
    fun `a setting that is no interval reschedules nothing`() {
        `when`(repository.findAllByKey(DeliverySettingKeys.GITHUB_ORG)).thenReturn(emptyList())
        `when`(repository.save(anyOfType(SettingsEntry::class.java))).thenAnswer { it.arguments[0] as SettingsEntry }

        settingsService.put(DeliverySettingKeys.GITHUB_ORG, SettingLevel.ORG, SettingEntryRequest(value = "acme-org"))

        verify(deliveryScheduleManager, never()).reschedule(anyString())
    }

    /** Its job was scheduled from the setting, but saving it left the old cadence running until a restart. */
    @Test
    fun `saving the repositories' refresh interval reschedules its job`() {
        `when`(repository.findAllByKey(DeliverySettingKeys.REPO_REFRESH_INTERVAL_MS)).thenReturn(emptyList())
        `when`(repository.save(anyOfType(SettingsEntry::class.java))).thenAnswer { it.arguments[0] as SettingsEntry }

        settingsService.putPlatform(DeliverySettingKeys.REPO_REFRESH_INTERVAL_MS, SettingEntryRequest(value = "2400000"))

        verify(deliveryScheduleManager).reschedule(DeliverySettingKeys.REPO_REFRESH_INTERVAL_MS)
    }

    /** An organization's row goes to the open organization: with none open there is nowhere to put it. */
    @Test
    fun `an organization's setting is not added with no organization open`() {
        tenant = null

        val refusal =
            assertThrows(IllegalArgumentException::class.java) {
                settingsService.put(DeliverySettingKeys.GITHUB_ORG, SettingLevel.ORG, SettingEntryRequest(value = "acme-org"))
            }

        assertEquals("Open an organization to add its settings", refusal.message)
        verify(repository, never()).save(anyOfType(SettingsEntry::class.java))
    }

    /** A project's row goes to the open project: an organization open with no project in it is not enough. */
    @Test
    fun `a project's setting is not added with only an organization open`() {
        tenant = Tenant(SeedTenancy.ORG_ID, null)

        val refusal =
            assertThrows(IllegalArgumentException::class.java) {
                settingsService.put(DeliverySettingKeys.REVIEWERS_BOTS, SettingLevel.PROJECT, SettingEntryRequest(value = "helper-bot"))
            }

        assertEquals("Open a project to add its settings", refusal.message)
        verify(repository, never()).save(anyOfType(SettingsEntry::class.java))
    }

    @Test
    fun `a row is read back with its secret masked`() {
        val entry =
            SettingsEntry(
                key = "TOKEN",
                value = "c2VjcmV0", // base64 of "secret"
                category = SettingsCategory.INTEGRATION_TOKEN,
                encrypted = true,
                orgId = SeedTenancy.ORG_ID,
            )

        assertEquals("••••••••", settingsService.getById(stored(entry)).value)
    }

    @Test
    fun `a row that is no secret is read back as it is`() {
        val entry =
            SettingsEntry(
                key = "FLAG",
                value = "true",
                category = SettingsCategory.SYSTEM_SETTING,
                encrypted = false,
                orgId = SeedTenancy.ORG_ID,
            )

        assertEquals("true", settingsService.getById(stored(entry)).value)
    }

    // Who may do what, and who sees what: each refusal below goes if the check behind it goes.

    private fun signedInAs(vararg roles: String) {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("someone@acme.example", null, roles.map { SimpleGrantedAuthority("ROLE_$it") })
    }

    /** A server setting no changelog seeds: a manager who could add it would set it for every organization. */
    private fun serverRow() = SettingsEntry(key = DeliverySettingKeys.CODEX_BINARY, value = "codex", category = SettingsCategory.DELIVERY_SETTING)

    /** The seed organization's GitHub organization, as seeded. */
    private fun organizationRow() =
        SettingsEntry(
            key = DeliverySettingKeys.GITHUB_ORG,
            value = "acme-org",
            category = SettingsCategory.DELIVERY_SETTING,
            orgId = SeedTenancy.ORG_ID,
        )

    /** The seed project's bot reviewers, as seeded. */
    private fun projectRow() =
        SettingsEntry(
            key = DeliverySettingKeys.REVIEWERS_BOTS,
            value = "helper-bot",
            category = SettingsCategory.DELIVERY_SETTING,
            orgId = SeedTenancy.ORG_ID,
            projectId = SeedTenancy.PROJECT_ID,
        )

    /** [row] stored under a new id, which is returned. */
    private fun stored(row: SettingsEntry): UUID = UUID.randomUUID().also { `when`(repository.findById(it)).thenReturn(Optional.of(row)) }

    /** The settings API sets no server setting for anyone: the platform admin panel does. */
    @Test
    fun `nobody sets a server setting on the settings API, a platform admin included`() {
        for (roles in listOf(arrayOf("MANAGER"), arrayOf("MANAGER", "ADMIN"))) {
            signedInAs(*roles)

            val set =
                assertThrows(AccessDeniedException::class.java) {
                    settingsService.put(DeliverySettingKeys.CODEX_BINARY, SettingLevel.PLATFORM, SettingEntryRequest("codex"))
                }

            assertEquals(SERVER_SETTINGS_MOVED, set.message)
        }
        verify(repository, never()).save(anyOfType(SettingsEntry::class.java))
    }

    @Test
    fun `the admin panel sets a server setting on the platform's row, for a platform admin alone`() {
        val saved = mutableListOf<SettingsEntry>()
        `when`(repository.save(anyOfType(SettingsEntry::class.java))).thenAnswer { (it.arguments[0] as SettingsEntry).also(saved::add) }
        tenant = null

        settingsService.putPlatform(DeliverySettingKeys.CODEX_BINARY, SettingEntryRequest("/opt/codex"))

        assertEquals(
            listOf(Triple(SettingLevel.PLATFORM, DeliverySettingKeys.CODEX_BINARY, "/opt/codex")),
            saved.map { Triple(it.level, it.key, it.value) },
        )
        signedInAs("MANAGER")
        val refusal =
            assertThrows(
                AccessDeniedException::class.java,
            ) { settingsService.putPlatform(DeliverySettingKeys.CODEX_BINARY, SettingEntryRequest("x")) }
        assertEquals("Only the platform's administrator may change the server setting 'delivery.codex-binary'", refusal.message)
    }

    @Test
    fun `the admin panel refuses an organization's key and one the catalog does not know`() {
        for (key in listOf(DeliverySettingKeys.GITHUB_ORG, DeliverySettingKeys.REVIEWERS_BOTS, "no.such.key")) {
            val refusal = assertThrows(NotAServerSetting::class.java) { settingsService.putPlatform(key, SettingEntryRequest("x")) }
            assertEquals("'$key' is not a server setting: an organization's settings are its managers'", refusal.message)
        }
        verify(repository, never()).save(anyOfType(SettingsEntry::class.java))
    }

    @Test
    fun `the admin panel changes a platform row by id, and finds no organization's or project's row`() {
        `when`(repository.save(anyOfType(SettingsEntry::class.java))).thenAnswer { it.arguments[0] as SettingsEntry }
        val server = serverRow()
        val serverId = stored(server)

        assertEquals(DeliverySettingKeys.CODEX_BINARY, settingsService.updatePlatformRow(serverId, UpdateSettingsRequest(value = "/opt/codex")).key)
        assertEquals("/opt/codex", server.value)
        for (row in listOf(organizationRow(), projectRow())) {
            val id = stored(row)
            assertThrows(NotFoundException::class.java) { settingsService.updatePlatformRow(id, UpdateSettingsRequest(value = "x")) }
        }
        signedInAs("MANAGER")
        assertThrows(AccessDeniedException::class.java) { settingsService.updatePlatformRow(serverId, UpdateSettingsRequest(value = "x")) }
    }

    @Test
    fun `an admin who manages no organization does not set an organization's or a project's setting`() {
        signedInAs("ADMIN")

        for ((key, level, who) in listOf(
            Triple(DeliverySettingKeys.GITHUB_ORG, SettingLevel.ORG, "a manager of the organization"),
            Triple(
                DeliverySettingKeys.REVIEWERS_BOTS,
                SettingLevel.PROJECT,
                "a manager of the organization, or a Project Manager or Lead of the project,",
            ),
        )) {
            val refusal = assertThrows(AccessDeniedException::class.java) { settingsService.put(key, level, SettingEntryRequest("x")) }
            assertEquals("Only $who may change the setting '$key'", refusal.message)
        }
        verify(repository, never()).save(anyOfType(SettingsEntry::class.java))
    }

    /**
     * A server setting is not there for a manager who is no platform admin — its value is the server's own (the
     * repositories' base path, say) — so it is neither read nor changed by id: not found.
     */
    @Test
    fun `a manager who is no platform admin does not find a server setting, to read or change it`() {
        signedInAs("MANAGER")
        val id = stored(serverRow())

        assertThrows(NotFoundException::class.java) { settingsService.getById(id) }
        assertThrows(NotFoundException::class.java) { settingsService.update(id, UpdateSettingsRequest(value = "/opt/codex")) }
        verify(repository, never()).save(anyOfType(SettingsEntry::class.java))
    }

    /** An organization's row is not there for a platform admin who does not manage it: not found, so not changed. */
    @Test
    fun `an admin who manages no organization does not find its setting to change`() {
        signedInAs("ADMIN")
        val id = stored(organizationRow())

        assertThrows(NotFoundException::class.java) { settingsService.update(id, UpdateSettingsRequest(value = "acme")) }

        verify(repository, never()).save(anyOfType(SettingsEntry::class.java))
    }

    // A row two saves made at once, a secret's mask, an override saved empty. The race itself runs against the database
    // (SettingsPagesIntegrationTest).

    /** Neither of two saves at the same moment saw the other's row: the second meets the first's at its flush, not a 500 at its commit. */
    @Test
    fun `a row another save made at the same moment is a conflict`() {
        doThrow(violation("uq_settings_level_key")).`when`(repository).flush()

        val refusal =
            assertThrows(IllegalStateException::class.java) {
                settingsService.put(DeliverySettingKeys.BASE_BRANCH, SettingLevel.PROJECT, SettingEntryRequest("develop"))
            }

        assertEquals("The setting was saved by someone else at the same moment: reload and try again", refusal.message)
    }

    @Test
    fun `any other broken constraint is let through as it is`() {
        for (broken in listOf(violation("settings_org_id_fkey"), DataIntegrityViolationException("no constraint named"))) {
            doThrow(broken).`when`(repository).flush()

            val thrown =
                assertThrows(DataIntegrityViolationException::class.java) {
                    settingsService.put(DeliverySettingKeys.BASE_BRANCH, SettingLevel.PROJECT, SettingEntryRequest("develop"))
                }

            assertSame(broken, thrown)
        }
    }

    /** A page shows a secret as its mask: sent back as the value, the mask itself would be stored as the secret. */
    @Test
    fun `a secret's mask is refused as its value, on its own level and as a project's override`() {
        for (level in listOf(SettingLevel.ORG, SettingLevel.PROJECT)) {
            val refusal =
                assertThrows(IllegalArgumentException::class.java) {
                    settingsService.put(IntegrationKeys.GITHUB_TOKEN, level, SettingEntryRequest(" $MASKED_VALUE "))
                }
            assertEquals("Send the new value, not the masked one", refusal.message)
        }

        verify(repository, never()).save(anyOfType(SettingsEntry::class.java))
    }

    /**
     * A project's row of its organization's setting, saved empty, reads as the default in code — not as the organization's
     * value. Empty stays a value on the key's own level, and for a project's key whose empty value is a choice.
     */
    @Test
    fun `an override saved empty is refused, an empty value on the key's own level is stored as before`() {
        val refusal =
            assertThrows(IllegalArgumentException::class.java) {
                settingsService.put(DeliverySettingKeys.GITHUB_ORG, SettingLevel.PROJECT, SettingEntryRequest(" "))
            }
        assertEquals("Reset to organization instead of saving it empty", refusal.message)
        verify(repository, never()).save(anyOfType(SettingsEntry::class.java))

        val saved = mutableListOf<SettingsEntry>()
        `when`(repository.save(anyOfType(SettingsEntry::class.java))).thenAnswer { (it.arguments[0] as SettingsEntry).also(saved::add) }
        settingsService.put(DeliverySettingKeys.GITHUB_ORG, SettingLevel.ORG, SettingEntryRequest(""))
        settingsService.put(DeliverySettingKeys.REVIEWERS_BOTS, SettingLevel.PROJECT, SettingEntryRequest(""))

        assertEquals(
            listOf(
                Triple(DeliverySettingKeys.GITHUB_ORG, SettingLevel.ORG, ""),
                Triple(DeliverySettingKeys.REVIEWERS_BOTS, SettingLevel.PROJECT, ""),
            ),
            saved.map { Triple(it.key, it.level, it.value) },
        )
    }

    /**
     * A Claude token pasted with a space or a line break around it would make every Claude run of the organization fail to
     * sign in: the settings pages store it without them, on the organization's level and as a project's override.
     */
    @Test
    fun `a Claude token is saved without the whitespace around it`() {
        val saved = mutableListOf<SettingsEntry>()
        `when`(repository.save(anyOfType(SettingsEntry::class.java))).thenAnswer { (it.arguments[0] as SettingsEntry).also(saved::add) }

        for (level in listOf(SettingLevel.ORG, SettingLevel.PROJECT)) {
            settingsService.put(IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN, level, SettingEntryRequest(" sk-ant-oat01-pasted-token \n"))
        }

        assertEquals(
            listOf(
                SettingLevel.ORG to "sk-ant-oat01-pasted-token",
                SettingLevel.PROJECT to "sk-ant-oat01-pasted-token",
            ),
            saved.map { it.level to settingsService.decrypted(it) },
        )
    }

    /**
     * A pasted trailing space in the SMTP password broke the mail server's sign-in (535). Every secret the catalog
     * knows is saved without the whitespace around it — by key, by row and on the admin panel — and a value
     * that is no secret keeps what its own checks keep.
     */
    @Test
    fun `a secret the catalog knows is saved without the whitespace around it, however it is saved`() {
        val saved = mutableListOf<SettingsEntry>()
        `when`(repository.save(anyOfType(SettingsEntry::class.java))).thenAnswer { (it.arguments[0] as SettingsEntry).also(saved::add) }
        val smtp =
            SettingsEntry(key = PlatformSettingKeys.EMAIL_SMTP_USERNAME, value = "", category = SettingsCategory.DELIVERY_SETTING, encrypted = true)
        `when`(repository.findById(anyOfType(UUID::class.java))).thenReturn(Optional.of(smtp))

        settingsService.putPlatform(PlatformSettingKeys.EMAIL_SMTP_PASSWORD, SettingEntryRequest("md-api-key "))
        settingsService.updatePlatformRow(UUID.randomUUID(), UpdateSettingsRequest(value = " apikey\n"))
        settingsService.put(IntegrationKeys.JIRA_TOKEN, SettingLevel.ORG, SettingEntryRequest("\tjira-token "))
        settingsService.put(DeliverySettingKeys.REVIEWERS_BOTS, SettingLevel.PROJECT, SettingEntryRequest("helper-bot"))

        assertEquals(
            listOf("md-api-key", "apikey", "jira-token", "helper-bot"),
            saved.map { settingsService.decrypted(it) },
        )
    }

    /**
     * Whether a row is a secret is the catalog's word on every write. A secret's row that a raw create
     * stored in the clear before that rule — `"encrypted": false` — is encrypted at its next change, by id or by key.
     */
    @Test
    fun `a secret's row stored in the clear is encrypted at its next change, by id or by key`() {
        val byId =
            SettingsEntry(
                key = PlatformSettingKeys.EMAIL_SMTP_PASSWORD,
                value = "a password in the clear",
                category = SettingsCategory.DELIVERY_SETTING,
            )
        val byKey =
            SettingsEntry(
                key = IntegrationKeys.GITHUB_TOKEN,
                value = "ghp_in_the_clear",
                category = SettingsCategory.INTEGRATION_TOKEN,
                orgId = SeedTenancy.ORG_ID,
            )
        `when`(repository.findById(anyOfType(UUID::class.java))).thenReturn(Optional.of(byId))
        `when`(repository.findAllByKey(IntegrationKeys.GITHUB_TOKEN)).thenReturn(listOf(byKey))
        `when`(repository.save(anyOfType(SettingsEntry::class.java))).thenAnswer { it.arguments[0] as SettingsEntry }

        settingsService.updatePlatformRow(UUID.randomUUID(), UpdateSettingsRequest(value = "a new smtp password"))
        settingsService.put(IntegrationKeys.GITHUB_TOKEN, SettingLevel.ORG, SettingEntryRequest("ghp_a_new_token"))

        for ((row, value) in listOf(byId to "a new smtp password", byKey to "ghp_a_new_token")) {
            assertEquals(true, row.encrypted, row.key)
            assertEquals(false, row.value.contains(value), "${row.key}: stored as its cipher text")
            assertEquals(value, settingsService.decrypted(row), row.key)
        }
    }

    /** What the repository throws when [constraint] is broken at a flush: Spring's translation of Hibernate's exception. */
    private fun violation(constraint: String) =
        DataIntegrityViolationException(
            "could not execute statement",
            ConstraintViolationException(
                "could not execute statement",
                SQLException("ERROR: duplicate key value violates unique constraint \"$constraint\"", "23505"),
                constraint,
            ),
        )
}
