package com.synder.cruise.delivery.docs

import com.synder.cruise.tenancy.Tenant
import java.io.File
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class DocumentStorageHealthTest {
    private val targets: DocumentStorageTargets = mock(DocumentStorageTargets::class.java)
    private val store: S3PhaseDocumentStore = mock(S3PhaseDocumentStore::class.java)
    private val organization = UUID.randomUUID()

    /** A project's test, as its settings run it. */
    private val project = Tenant(organization, UUID.randomUUID(), "acme-web")

    @TempDir lateinit var root: File

    private fun health(reachable: Boolean = true) =
        DocumentStorageHealth(targets, { if (reachable) store else null }, { File(root, ".phase-docs") }, { project })

    @Test
    fun `with only the branch selected there is nothing to reach`() {
        `when`(targets.s3()).thenReturn(false)
        `when`(targets.local()).thenReturn(false)

        assertThat(health().check()).isTrue()
    }

    @Test
    fun `S3 selected, configured and reachable is healthy`() {
        `when`(targets.s3()).thenReturn(true)
        `when`(store.reachabilityProblem()).thenReturn(null)

        assertThat(health(reachable = true).check()).isTrue()
    }

    /** Filled-in settings are not working settings — a wrong secret or somebody else's bucket looks identical. */
    @Test
    fun `S3 configured but unreachable is not healthy`() {
        `when`(targets.s3()).thenReturn(true)
        `when`(store.reachabilityProblem())
            .thenReturn("Cannot write to s3://acme-cruise/delivery-docs/.cruise-storage-check — s3:PutObject denied")

        // The reason has to reach the admin's screen: the health controller renders `false` as a useless
        // "Health check returned false" and an exception's message verbatim.
        assertThatThrownBy { health(reachable = true).check() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("s3:PutObject denied")
    }

    @Test
    fun `S3 selected but not configured is not healthy`() {
        `when`(targets.s3()).thenReturn(true)

        assertThatThrownBy { health(reachable = false).check() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("settings are incomplete")
    }

    @Test
    fun `local selected is healthy when its root can be written`() {
        `when`(targets.s3()).thenReturn(false)
        `when`(targets.local()).thenReturn(true)

        assertThat(health().check()).isTrue()
        assertThat(File(root, ".phase-docs")).isDirectory()
    }

    /**
     * Organization settings → Files tests the organization's own, with no project open. The local folder is a project's —
     * the settings resolver refuses the repositories' base with no project open, which failed every such test while Local
     * was selected — so that test reaches S3 alone.
     */
    @Test
    fun `an organization's test reaches S3 and leaves the local folder to its projects`() {
        `when`(targets.s3()).thenReturn(true)
        `when`(targets.local()).thenReturn(true)
        `when`(store.reachabilityProblem()).thenReturn(null)
        val organizations =
            DocumentStorageHealth(
                targets,
                { store },
                { error("No project is open: the repositories' base belongs to a project") },
                { Tenant(organization, null) },
            )

        assertThat(organizations.check()).isTrue()
        verify(store).reachabilityProblem()
    }
}
