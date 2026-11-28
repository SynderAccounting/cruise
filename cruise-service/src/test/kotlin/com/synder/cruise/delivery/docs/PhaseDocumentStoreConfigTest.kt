package com.synder.cruise.delivery.docs

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantSource
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.PutObjectRequest

class PhaseDocumentStoreConfigTest {
    private val config = PhaseDocumentStoreConfig()
    private val settings: DeliverySettingsResolver = mock(DeliverySettingsResolver::class.java)
    private val credentials: CredentialResolver = mock(CredentialResolver::class.java)
    private val targets: DocumentStorageTargets = mock(DocumentStorageTargets::class.java)
    private var tenant: Tenant? = null
    private val tenants = TenantSource { tenant }
    private val saved = mutableMapOf<String, String>()

    init {
        `when`(settings.getString(anyString(), anyString())).thenAnswer { invocation ->
            saved[invocation.getArgument<String>(0)] ?: invocation.getArgument<String>(1)
        }
    }

    @Test
    fun `without S3 settings there is no S3 store to route to`() {
        assertThat(config.cachedS3Store(settings, credentials, tenants).current()).isNull()
    }

    @Test
    fun `the S3 client is kept until its settings change`() {
        `when`(credentials.resolveOrNull(DeliverySettingKeys.S3_ACCESS_KEY)).thenReturn("a")
        `when`(credentials.resolveOrNull(DeliverySettingKeys.S3_SECRET_KEY)).thenReturn("s")
        saved[DeliverySettingKeys.S3_REGION] = "us-west-2"
        saved[DeliverySettingKeys.S3_BUCKET] = "acme-cruise"
        val cached = config.cachedS3Store(settings, credentials, tenants)

        val first = cached.current()
        assertThat(first).isNotNull()
        assertThat(cached.current()).isSameAs(first)

        saved[DeliverySettingKeys.S3_BUCKET] = "another-bucket"
        assertThat(cached.current()).isNotSameAs(first)
    }

    /** One client for every project of the organization: the project is read per call, never part of the client's configuration. */
    @Test
    fun `the S3 client is not rebuilt for another project`() {
        `when`(credentials.resolveOrNull(DeliverySettingKeys.S3_ACCESS_KEY)).thenReturn("a")
        `when`(credentials.resolveOrNull(DeliverySettingKeys.S3_SECRET_KEY)).thenReturn("s")
        saved[DeliverySettingKeys.S3_REGION] = "us-west-2"
        saved[DeliverySettingKeys.S3_BUCKET] = "acme-cruise"
        val cached = config.cachedS3Store(settings, credentials, tenants)

        tenant = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-web")
        val first = cached.current()
        tenant = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-api")

        assertThat(cached.current()).isSameAs(first)
    }

    /** The one client writes each project's documents under that project's own folder: its storage key, read per call. */
    @Test
    fun `each project's documents are written under its own folder`() {
        `when`(credentials.resolveOrNull(DeliverySettingKeys.S3_ACCESS_KEY)).thenReturn("a")
        `when`(credentials.resolveOrNull(DeliverySettingKeys.S3_SECRET_KEY)).thenReturn("s")
        saved[DeliverySettingKeys.S3_REGION] = "us-west-2"
        saved[DeliverySettingKeys.S3_BUCKET] = "acme-cruise"
        val s3 = mock(S3Client::class.java)
        val cached = PhaseDocumentStoreConfig.CachedS3Store(settings, credentials, tenants) { s3 }

        tenant = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-web")
        cached.current()!!.save("ACME-1", "web", "plan.md", "the plan")
        tenant = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-api")
        cached.current()!!.save("ACME-2", "api", "plan.md", "the plan")

        val written = ArgumentCaptor.forClass(PutObjectRequest::class.java)
        verify(s3, times(2)).putObject(written.capture(), any(RequestBody::class.java))
        assertThat(written.allValues.map { it.key() })
            .containsExactly("delivery-docs/acme-web/ACME-1/web/plan.md", "delivery-docs/acme-api/ACME-2/api/plan.md")
    }

    /**
     * Work with no project is refused rather than given the folder's root — the seed project's documents: no
     * tenant, the platform, an organization alone. The seed project itself keeps its empty storage key and its documents at the root.
     */
    @Test
    fun `work with no project is refused, and the seed project's documents stay at the folder's root`() {
        `when`(credentials.resolveOrNull(DeliverySettingKeys.S3_ACCESS_KEY)).thenReturn("a")
        `when`(credentials.resolveOrNull(DeliverySettingKeys.S3_SECRET_KEY)).thenReturn("s")
        saved[DeliverySettingKeys.S3_REGION] = "us-west-2"
        saved[DeliverySettingKeys.S3_BUCKET] = "acme-cruise"
        val s3 = mock(S3Client::class.java)
        val store = PhaseDocumentStoreConfig.CachedS3Store(settings, credentials, tenants) { s3 }.current()!!

        for (noProject in listOf(null, Tenant.PLATFORM, Tenant(UUID.randomUUID(), null))) {
            tenant = noProject
            assertThatThrownBy { store.save("ACME-1", "core", "plan.md", "the plan") }
                .describedAs("as %s", noProject)
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessage("No project is open: phase documents belong to a project")
        }
        verify(s3, never()).putObject(any(PutObjectRequest::class.java), any(RequestBody::class.java))

        tenant = Tenant(UUID.randomUUID(), UUID.randomUUID(), "")
        store.save("ACME-1", "core", "plan.md", "the plan")

        val written = ArgumentCaptor.forClass(PutObjectRequest::class.java)
        verify(s3).putObject(written.capture(), any(RequestBody::class.java))
        assertThat(written.value.key()).isEqualTo("delivery-docs/ACME-1/core/plan.md")
    }

    /** A project with a bucket of its own: each connection keeps its client, and the work going back and forth closes none. */
    @Test
    fun `two S3 connections in turn each keep their client`() {
        `when`(credentials.resolveOrNull(DeliverySettingKeys.S3_ACCESS_KEY)).thenReturn("a")
        `when`(credentials.resolveOrNull(DeliverySettingKeys.S3_SECRET_KEY)).thenReturn("s")
        saved[DeliverySettingKeys.S3_REGION] = "us-west-2"
        saved[DeliverySettingKeys.S3_BUCKET] = "acme-cruise"
        val made = mutableListOf<S3Client>()
        val cached = PhaseDocumentStoreConfig.CachedS3Store(settings, credentials, tenants) { mock(S3Client::class.java).also(made::add) }

        val seed = cached.current()
        saved[DeliverySettingKeys.S3_BUCKET] = "acme-docs"
        val acme = cached.current()
        saved[DeliverySettingKeys.S3_BUCKET] = "acme-cruise"

        assertThat(cached.current()).isSameAs(seed)
        assertThat(acme).isNotSameAs(seed)
        assertThat(made).hasSize(2)
        made.forEach { verify(it, never()).close() }
    }

    /** A connection nobody reads any more — a bucket renamed in the settings — does not keep its connection pool open. */
    @Test
    fun `the client of a connection past those kept is closed`() {
        `when`(credentials.resolveOrNull(DeliverySettingKeys.S3_ACCESS_KEY)).thenReturn("a")
        `when`(credentials.resolveOrNull(DeliverySettingKeys.S3_SECRET_KEY)).thenReturn("s")
        saved[DeliverySettingKeys.S3_REGION] = "us-west-2"
        val made = mutableListOf<S3Client>()
        val cached = PhaseDocumentStoreConfig.CachedS3Store(settings, credentials, tenants) { mock(S3Client::class.java).also(made::add) }

        (0..PhaseDocumentStoreConfig.CONNECTIONS_KEPT).forEach { bucket ->
            saved[DeliverySettingKeys.S3_BUCKET] = "bucket-$bucket"
            cached.current()
        }

        verify(made.first()).close()
        made.drop(1).forEach { verify(it, never()).close() }
        cached.close()
        made.drop(1).forEach { verify(it).close() }
    }

    @Test
    fun `without a region in the settings there is no S3 client - the code has none to fall back to`() {
        `when`(credentials.resolveOrNull(DeliverySettingKeys.S3_ACCESS_KEY)).thenReturn("a")
        `when`(credentials.resolveOrNull(DeliverySettingKeys.S3_SECRET_KEY)).thenReturn("s")
        saved[DeliverySettingKeys.S3_BUCKET] = "acme-cruise"

        assertThat(config.cachedS3Store(settings, credentials, tenants).current()).isNull()
    }

    @Test
    fun `the bean is the router, and it is off while only the branch is selected`() {
        `when`(targets.anyContentStore()).thenReturn(false)

        val store = config.phaseDocumentStore(targets, settings, config.cachedS3Store(settings, credentials, tenants))

        assertThat(store).isInstanceOf(RoutingPhaseDocumentStore::class.java)
        assertThat(store.enabled()).isFalse()
    }
}
