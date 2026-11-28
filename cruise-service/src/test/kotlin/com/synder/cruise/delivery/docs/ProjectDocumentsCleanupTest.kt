package com.synder.cruise.delivery.docs

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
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
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response
import software.amazon.awssdk.services.s3.model.S3Object

/**
 * A deleted project's documents in its S3 store: the store
 * found as the project's explicit tenant while its rows exist — its own connection when it has one — the keys listed once,
 * and only those deleted. With a stub client, as the store's own tests have it, and settings read as the tenant reading them.
 */
class ProjectDocumentsCleanupTest {
    private val settings: DeliverySettingsResolver = mock(DeliverySettingsResolver::class.java)
    private val credentials: CredentialResolver = mock(CredentialResolver::class.java)
    private val s3: S3Client = mock(S3Client::class.java)
    private val acmeWeb = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-web")

    /** The organization's rows, which every project of it reads. */
    private val organizationRows = mutableMapOf<String, String>()

    /** acmeWeb's own rows, read only as acmeWeb — and gone once its row is deleted. */
    private val projectRows = mutableMapOf<String, String>()
    private val cleanup =
        ProjectDocumentsCleanup(PhaseDocumentStoreConfig.CachedS3Store(settings, credentials, TenantSource { TenantContext.get() }) { s3 })

    init {
        `when`(settings.getString(anyString(), anyString())).thenAnswer { invocation ->
            val key = invocation.getArgument<String>(0)
            val own = if (TenantContext.get()?.projectId == acmeWeb.projectId) projectRows[key] else null
            own ?: organizationRows[key] ?: invocation.getArgument<String>(1)
        }
        `when`(s3.deleteObjects(any(DeleteObjectsRequest::class.java))).thenReturn(DeleteObjectsResponse.builder().build())
    }

    private fun connected() {
        `when`(credentials.resolveOrNull(DeliverySettingKeys.S3_ACCESS_KEY)).thenReturn("a")
        `when`(credentials.resolveOrNull(DeliverySettingKeys.S3_SECRET_KEY)).thenReturn("s")
        organizationRows[DeliverySettingKeys.S3_REGION] = "us-west-2"
        organizationRows[DeliverySettingKeys.S3_BUCKET] = "acme-docs"
        organizationRows[DeliverySettingKeys.S3_FOLDER] = "cruise"
    }

    private fun listing(vararg keys: String) = ListObjectsV2Response.builder().contents(keys.map { S3Object.builder().key(it).build() }).build()

    @Test
    fun `a project with an S3 connection of its own is cleaned in its own bucket, though its rows are gone by then`() {
        connected()
        projectRows[DeliverySettingKeys.S3_BUCKET] = "acme-web-own"
        projectRows[DeliverySettingKeys.S3_FOLDER] = "web-docs"
        `when`(s3.listObjectsV2(any(ListObjectsV2Request::class.java))).thenReturn(listing("web-docs/acme-web/ACME-1/web/plan.md"))

        val documents = cleanup.locate(acmeWeb)!!
        projectRows.clear() // the delete's cascade
        val keys = documents.keys()
        documents.delete(keys)

        val listed = ArgumentCaptor.forClass(ListObjectsV2Request::class.java)
        verify(s3).listObjectsV2(listed.capture())
        assertThat(listed.value.bucket() to listed.value.prefix()).isEqualTo("acme-web-own" to "web-docs/acme-web/")
        val deleted = ArgumentCaptor.forClass(DeleteObjectsRequest::class.java)
        verify(s3).deleteObjects(deleted.capture())
        assertThat(deleted.value.bucket()).isEqualTo("acme-web-own")
        assertThat(
            deleted.value
                .delete()
                .objects()
                .map { it.key() },
        ).containsExactly("web-docs/acme-web/ACME-1/web/plan.md")
        assertThat(TenantContext.get()).describedAs("the thread's own tenant put back").isNull()
    }

    @Test
    fun `a project with no connection of its own is cleaned in its organization's store, under its own folder`() {
        connected()
        `when`(s3.listObjectsV2(any(ListObjectsV2Request::class.java))).thenReturn(listing("cruise/acme-web/ACME-1/web/plan.md"))

        assertThat(cleanup.locate(acmeWeb)!!.keys()).containsExactly("cruise/acme-web/ACME-1/web/plan.md")

        val listed = ArgumentCaptor.forClass(ListObjectsV2Request::class.java)
        verify(s3).listObjectsV2(listed.capture())
        assertThat(listed.value.bucket() to listed.value.prefix()).isEqualTo("acme-docs" to "cruise/acme-web/")
    }

    /** A project made again with the same key writes under the same prefix: what it writes after the listing stays. */
    @Test
    fun `only the keys listed are deleted, so a project made again with the same key keeps what it writes`() {
        connected()
        `when`(s3.listObjectsV2(any(ListObjectsV2Request::class.java)))
            .thenReturn(listing("cruise/acme-web/ACME-1/web/plan.md"))
            .thenReturn(listing("cruise/acme-web/ACME-1/web/plan.md", "cruise/acme-web/NEW-1/web/plan.md"))
        val documents = cleanup.locate(acmeWeb)!!
        val keys = documents.keys()

        val done = documents.delete(keys)

        val deleted = ArgumentCaptor.forClass(DeleteObjectsRequest::class.java)
        verify(s3).deleteObjects(deleted.capture())
        assertThat(
            deleted.value
                .delete()
                .objects()
                .map { it.key() },
        ).containsExactly("cruise/acme-web/ACME-1/web/plan.md")
        assertThat(done.deleted to done.failed).isEqualTo(1 to 0)
    }

    @Test
    fun `a project with no S3 connection has nothing to delete there`() {
        assertThat(cleanup.locate(acmeWeb)).isNull()

        verify(s3, never()).listObjectsV2(any(ListObjectsV2Request::class.java))
    }

    @Test
    fun `a tenant with no folder of its own is refused before anything is listed`() {
        connected()

        for (tenant in listOf(Tenant(acmeWeb.orgId, acmeWeb.projectId, ""), Tenant(acmeWeb.orgId, null, "acme-web"), Tenant.PLATFORM)) {
            assertThatThrownBy { cleanup.locate(tenant) }.describedAs("%s", tenant).isInstanceOf(IllegalArgumentException::class.java)
        }
        verify(s3, never()).listObjectsV2(any(ListObjectsV2Request::class.java))
    }
}
