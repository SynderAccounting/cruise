package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.jira.JiraAttachment
import com.synder.cruise.integration.jira.JiraClient
import java.io.File
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class JiraImageStoreTest {
    @Mock
    lateinit var jiraClient: JiraClient

    @Mock
    lateinit var deliverySettingsResolver: DeliverySettingsResolver

    @field:TempDir
    lateinit var base: File

    private lateinit var store: JiraImageStore

    @BeforeEach
    fun setUp() {
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos"))
            .thenReturn(base.absolutePath)
        store = JiraImageStore(jiraClient, deliverySettingsResolver)
    }

    private fun attachment(
        name: String,
        url: String,
        size: Long = 4,
    ) = JiraAttachment(name, "image/png", size, url)

    @Test
    fun `writes each image into the named dir under the root, index-prefixed`() {
        `when`(jiraClient.getImageAttachments("ACME-2")).thenReturn(listOf(attachment("shot.png", "https://x/att/1")))
        `when`(jiraClient.downloadAttachment("https://x/att/1")).thenReturn(byteArrayOf(1, 2, 3, 4))

        val result = store.download("ACME-2", root = ".jira-scratch", name = "ACME-2")

        assertThat(result.paths).hasSize(1)
        val file = File(result.paths[0])
        assertThat(file).exists()
        assertThat(file.name).isEqualTo("0-shot.png")
        assertThat(file.absolutePath).contains(".jira-scratch/ACME-2")
        assertThat(file.length()).isEqualTo(4)
    }

    /** A phase start must not re-download the same megabytes for every repo target and every phase. */
    @Test
    fun `an image already on disk with the same size is reused, not downloaded again`() {
        `when`(jiraClient.getImageAttachments("ACME-2")).thenReturn(listOf(attachment("shot.png", "https://x/att/1")))
        `when`(jiraClient.downloadAttachment("https://x/att/1")).thenReturn(byteArrayOf(1, 2, 3, 4))

        val first = store.download("ACME-2", root = ".jira-scratch", name = "ACME-2")
        val second = store.download("ACME-2", root = ".jira-scratch", name = "ACME-2")

        assertThat(second.paths).isEqualTo(first.paths)
        verify(jiraClient, org.mockito.Mockito.times(1)).downloadAttachment("https://x/att/1")
    }

    /** A file whose size no longer matches Jira's is a changed attachment — fetch it again. */
    @Test
    fun `an image whose size no longer matches is downloaded again`() {
        `when`(jiraClient.getImageAttachments("ACME-2")).thenReturn(listOf(attachment("shot.png", "https://x/att/1", size = 9)))
        `when`(jiraClient.downloadAttachment("https://x/att/1")).thenReturn(ByteArray(9) { 7 })
        val dir = store.dirFor(".jira-scratch", "ACME-2").apply { mkdirs() }
        File(dir, "0-shot.png").writeBytes(byteArrayOf(1)) // stale, wrong size

        val result = store.download("ACME-2", root = ".jira-scratch", name = "ACME-2")

        assertThat(File(result.paths[0]).length()).isEqualTo(9)
        verify(jiraClient).downloadAttachment("https://x/att/1")
    }

    @Test
    fun `an empty download is skipped rather than written as a zero-byte image`() {
        `when`(jiraClient.getImageAttachments("ACME-2")).thenReturn(listOf(attachment("shot.png", "https://x/att/1")))
        `when`(jiraClient.downloadAttachment("https://x/att/1")).thenReturn(ByteArray(0))

        val result = store.download("ACME-2", root = ".jira-scratch", name = "ACME-2")

        assertThat(result.paths).isEmpty()
        assertThat(result.listed).isEqualTo(1)
        assertThat(result.note()).contains("1 could not be downloaded")
    }

    @Test
    fun `duplicate filenames both survive`() {
        `when`(jiraClient.getImageAttachments("ACME-2"))
            .thenReturn(listOf(attachment("shot.png", "https://x/att/1"), attachment("shot.png", "https://x/att/2")))
        `when`(jiraClient.downloadAttachment("https://x/att/1")).thenReturn(byteArrayOf(1, 2, 3, 4))
        `when`(jiraClient.downloadAttachment("https://x/att/2")).thenReturn(byteArrayOf(5, 6, 7, 8))

        val result = store.download("ACME-2", root = ".jira-scratch", name = "ACME-2")

        assertThat(result.paths).hasSize(2)
        assertThat(result.paths.map { File(it).name }).containsExactly("0-shot.png", "1-shot.png")
    }

    @Test
    fun `a hostile filename cannot escape the dir`() {
        `when`(jiraClient.getImageAttachments("ACME-2")).thenReturn(listOf(attachment("../../etc/passwd", "https://x/att/1")))
        `when`(jiraClient.downloadAttachment("https://x/att/1")).thenReturn(byteArrayOf(1, 2, 3, 4))

        val result = store.download("ACME-2", root = ".jira-scratch", name = "ACME-2")

        assertThat(File(result.paths[0]).absolutePath)
            .startsWith(store.dirFor(".jira-scratch", "ACME-2").absolutePath)
    }

    /** Jira being unreachable must read as "unknown", never as "the ticket has no images". */
    @Test
    fun `a listing failure is reported as unknown, not as none`() {
        `when`(jiraClient.getImageAttachments("ACME-2")).thenThrow(RuntimeException("502 Bad Gateway"))

        val result = store.download("ACME-2", root = ".jira-scratch", name = "ACME-2")

        assertThat(result.paths).isEmpty()
        assertThat(result.listFailed).isTrue()
        assertThat(result.note()).contains("could not be listed")
        assertThat(result.note()).doesNotContain("none")
    }

    @Test
    fun `no attachments says none on the ticket`() {
        `when`(jiraClient.getImageAttachments("ACME-2")).thenReturn(emptyList())

        val result = store.download("ACME-2", root = ".jira-scratch", name = "ACME-2")

        assertThat(result.listed).isEqualTo(0)
        assertThat(result.listFailed).isFalse()
        assertThat(result.note()).contains("none on the ticket")
    }

    @Test
    fun `sweepStale drops dirs older than a day and keeps fresh ones`() {
        val old = File(base, ".jira-scratch/ACME-9").apply { mkdirs() }
        old.setLastModified(System.currentTimeMillis() - 25L * 60 * 60 * 1000)
        val fresh = File(base, ".jira-scratch/ACME-8").apply { mkdirs() }

        store.sweepStale(".jira-scratch")

        assertThat(old).doesNotExist()
        assertThat(fresh).exists()
    }

    @Test
    fun `nothing is downloaded when the ticket has no images`() {
        `when`(jiraClient.getImageAttachments("ACME-2")).thenReturn(emptyList())

        store.download("ACME-2", root = ".jira-scratch", name = "ACME-2")

        verify(jiraClient, never()).downloadAttachment(org.mockito.ArgumentMatchers.anyString())
    }
}
