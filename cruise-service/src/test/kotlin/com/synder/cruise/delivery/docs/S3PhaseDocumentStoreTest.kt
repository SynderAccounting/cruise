package com.synder.cruise.delivery.docs

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import software.amazon.awssdk.core.ResponseBytes
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.GetObjectResponse
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.S3Error
import software.amazon.awssdk.services.s3.model.S3Object

class S3PhaseDocumentStoreTest {
    private val s3: S3Client = mock(S3Client::class.java)
    private val config =
        S3StorageConfig(
            accessKey = "a",
            secretKey = "s",
            region = "us-west-2",
            bucket = "acme-cruise",
            folder = "delivery-docs",
        )
    private val store = S3PhaseDocumentStore(s3, config) { "acme-web" }

    @Test
    fun `is enabled`() {
        assertThat(store.enabled()).isTrue()
    }

    @Test
    fun `a saved document lands under the folder, the project's folder, issue key and repo`() {
        store.save("CRUISE-123", "backend", "plan.md", "the plan")

        val request = ArgumentCaptor.forClass(PutObjectRequest::class.java)
        verify(s3).putObject(request.capture(), any(RequestBody::class.java))
        assertThat(request.value.bucket()).isEqualTo("acme-cruise")
        assertThat(request.value.key()).isEqualTo("delivery-docs/acme-web/CRUISE-123/backend/plan.md")
        assertThat(request.value.contentType()).isEqualTo("text/markdown; charset=utf-8")
    }

    @Test
    fun `a task's documents are written, listed and deleted under the project's own folder`() {
        `when`(s3.listObjectsV2(any(ListObjectsV2Request::class.java)))
            .thenReturn(ListObjectsV2Response.builder().contents(S3Object.builder().key("delivery-docs/acme-web/ACME-1/web/plan.md").build()).build())

        store.save("ACME-1", "web", "plan.md", "the plan")
        store.deleteAll("ACME-1")

        val written = ArgumentCaptor.forClass(PutObjectRequest::class.java)
        verify(s3).putObject(written.capture(), any(RequestBody::class.java))
        assertThat(written.value.key()).isEqualTo("delivery-docs/acme-web/ACME-1/web/plan.md")
        val listed = ArgumentCaptor.forClass(ListObjectsV2Request::class.java)
        verify(s3).listObjectsV2(listed.capture())
        assertThat(listed.value.prefix()).isEqualTo("delivery-docs/acme-web/ACME-1/")
        val deleted = ArgumentCaptor.forClass(DeleteObjectRequest::class.java)
        verify(s3).deleteObject(deleted.capture())
        assertThat(deleted.value.key()).isEqualTo("delivery-docs/acme-web/ACME-1/web/plan.md")
    }

    @Test
    fun `reading a document returns its text`() {
        `when`(s3.getObjectAsBytes(any(GetObjectRequest::class.java)))
            .thenReturn(
                ResponseBytes.fromByteArray(GetObjectResponse.builder().build(), "the plan".toByteArray()),
            )

        assertThat(store.read("CRUISE-123", "backend", "plan.md")).isEqualTo("the plan")
    }

    @Test
    fun `a document that was never stored reads as null, not as an error`() {
        `when`(s3.getObjectAsBytes(any(GetObjectRequest::class.java)))
            .thenThrow(NoSuchKeyException.builder().message("nope").build())

        assertThat(store.read("CRUISE-123", "backend", "plan.md")).isNull()
    }

    @Test
    fun `listing returns bare file names, not keys`() {
        `when`(s3.listObjectsV2(any(ListObjectsV2Request::class.java)))
            .thenReturn(
                ListObjectsV2Response
                    .builder()
                    .contents(
                        S3Object.builder().key("delivery-docs/acme-web/CRUISE-123/backend/plan.md").build(),
                        S3Object.builder().key("delivery-docs/acme-web/CRUISE-123/backend/qa-results.md").build(),
                    ).build(),
            )

        assertThat(store.list("CRUISE-123", "backend")).containsExactly("plan.md", "qa-results.md")
    }

    @Test
    fun `deleting a whole task removes every key it listed`() {
        `when`(s3.listObjectsV2(any(ListObjectsV2Request::class.java)))
            .thenReturn(
                ListObjectsV2Response
                    .builder()
                    .contents(
                        S3Object.builder().key("delivery-docs/acme-web/CRUISE-123/backend/plan.md").build(),
                        S3Object.builder().key("delivery-docs/acme-web/CRUISE-123/accounting/plan.md").build(),
                    ).build(),
            )

        store.deleteAll("CRUISE-123")

        verify(s3, times(2)).deleteObject(any(DeleteObjectRequest::class.java))
    }

    /** S3 answers a listing 1000 keys at a time; a task with more kept the rest of them after its deletion. */
    @Test
    fun `deleting a whole task follows the listing past its first page`() {
        pagedListing(
            listOf("delivery-docs/acme-web/CRUISE-123/backend/plan.md", "delivery-docs/acme-web/CRUISE-123/backend/ACME-1/fix-report.md"),
            listOf("delivery-docs/acme-web/CRUISE-123/backend/ACME-2/fix-report.md"),
        )

        store.deleteAll("CRUISE-123")

        val deleted = ArgumentCaptor.forClass(DeleteObjectRequest::class.java)
        verify(s3, times(3)).deleteObject(deleted.capture())
        assertThat(deleted.allValues.map { it.key() }).contains("delivery-docs/acme-web/CRUISE-123/backend/ACME-2/fix-report.md")
    }

    @Test
    fun `listing a repository follows the listing past its first page`() {
        pagedListing(
            listOf("delivery-docs/acme-web/CRUISE-123/backend/ACME-1/fix-report.md", "delivery-docs/acme-web/CRUISE-123/backend/design.md"),
            listOf("delivery-docs/acme-web/CRUISE-123/backend/plan.md"),
        )

        assertThat(store.list("CRUISE-123", "backend")).containsExactly("design.md", "plan.md")
    }

    /** A listing S3 answers in two pages: [first], then — asked with the token the first one ends with — [second]. */
    private fun pagedListing(
        first: List<String>,
        second: List<String>,
    ) {
        `when`(s3.listObjectsV2(any(ListObjectsV2Request::class.java))).thenAnswer { call ->
            val request = call.getArgument<ListObjectsV2Request>(0)
            val page =
                if (request.continuationToken() == null) {
                    ListObjectsV2Response
                        .builder()
                        .isTruncated(
                            true,
                        ).nextContinuationToken("page-2")
                        .contents(first.map { S3Object.builder().key(it).build() })
                } else {
                    check(request.continuationToken() == "page-2") { "unexpected token ${request.continuationToken()}" }
                    ListObjectsV2Response.builder().isTruncated(false).contents(second.map { S3Object.builder().key(it).build() })
                }
            page.build()
        }
    }

    @Test
    fun `reaching the bucket means listing, writing and deleting a probe`() {
        `when`(s3.listObjectsV2(any(ListObjectsV2Request::class.java)))
            .thenReturn(ListObjectsV2Response.builder().build())

        assertThat(store.reachabilityProblem()).isNull()

        val put = ArgumentCaptor.forClass(PutObjectRequest::class.java)
        verify(s3).putObject(put.capture(), any(RequestBody::class.java))
        assertThat(put.value.key()).isEqualTo("delivery-docs/.cruise-storage-check")
        val deleted = ArgumentCaptor.forClass(DeleteObjectRequest::class.java)
        verify(s3).deleteObject(deleted.capture())
        assertThat(deleted.value.key()).isEqualTo("delivery-docs/.cruise-storage-check")
    }

    /** The case that prompted this: list access granted, `s3:PutObject` denied — every document would be lost. */
    @Test
    fun `a bucket that refuses the write is not reachable`() {
        `when`(s3.listObjectsV2(any(ListObjectsV2Request::class.java)))
            .thenReturn(ListObjectsV2Response.builder().build())
        `when`(s3.putObject(any(PutObjectRequest::class.java), any(RequestBody::class.java)))
            .thenThrow(RuntimeException("not authorized to perform: s3:PutObject"))

        assertThat(store.reachabilityProblem()).contains("Cannot write to", "s3:PutObject")
        verify(s3, never()).deleteObject(any(DeleteObjectRequest::class.java))
    }

    @Test
    fun `a bucket that cannot even be listed is not reachable`() {
        `when`(s3.listObjectsV2(any(ListObjectsV2Request::class.java)))
            .thenThrow(RuntimeException("not authorized to perform: s3:ListBucket"))

        assertThat(store.reachabilityProblem()).contains("Cannot list", "s3:ListBucket")
        verify(s3, never()).putObject(any(PutObjectRequest::class.java), any(RequestBody::class.java))
    }

    @Test
    fun `a document in a folder below the repository is keyed under it`() {
        store.save("CRUISE-123", "backend", "ACME-2/fix-report.md", "the report")

        val request = ArgumentCaptor.forClass(PutObjectRequest::class.java)
        verify(s3).putObject(request.capture(), any(RequestBody::class.java))
        assertThat(request.value.key()).isEqualTo("delivery-docs/acme-web/CRUISE-123/backend/ACME-2/fix-report.md")
    }

    @Test
    fun `listing a repository leaves out the documents in folders below it`() {
        `when`(s3.listObjectsV2(any(ListObjectsV2Request::class.java)))
            .thenReturn(
                ListObjectsV2Response
                    .builder()
                    .contents(
                        S3Object.builder().key("delivery-docs/acme-web/CRUISE-123/backend/plan.md").build(),
                        S3Object.builder().key("delivery-docs/acme-web/CRUISE-123/backend/ACME-2/fix-report.md").build(),
                    ).build(),
            )

        assertThat(store.list("CRUISE-123", "backend")).containsExactly("plan.md")
    }

    @Test
    fun `deleting a whole task takes the documents in folders below its repositories too`() {
        `when`(s3.listObjectsV2(any(ListObjectsV2Request::class.java)))
            .thenReturn(
                ListObjectsV2Response
                    .builder()
                    .contents(
                        S3Object.builder().key("delivery-docs/acme-web/CRUISE-123/backend/plan.md").build(),
                        S3Object.builder().key("delivery-docs/acme-web/CRUISE-123/backend/ACME-2/fix-report.md").build(),
                    ).build(),
            )

        store.deleteAll("CRUISE-123")

        val deleted = ArgumentCaptor.forClass(DeleteObjectRequest::class.java)
        verify(s3, times(2)).deleteObject(deleted.capture())
        assertThat(deleted.allValues.map { it.key() }).contains("delivery-docs/acme-web/CRUISE-123/backend/ACME-2/fix-report.md")
    }

    @Test
    fun `a folder that could escape the prefix is refused`() {
        assertThatThrownBy { store.save("CRUISE-123", "backend", "ACME-2/../../x.md", "x") }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { store.save("CRUISE-123", "backend", "ACME-2//fix-report.md", "x") }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { store.save("CRUISE-123", "backend", "./x.md", "x") }
            .isInstanceOf(IllegalArgumentException::class.java)
        verify(s3, never()).putObject(any(PutObjectRequest::class.java), any(RequestBody::class.java))
    }

    @Test
    fun `a segment that could escape the prefix is refused`() {
        assertThatThrownBy { store.save("CRUISE-123", "backend", "../../etc/passwd", "x") }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { store.read("..", "backend", "plan.md") }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { store.list("CRUISE-123", "") }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    /**
     * A deleted project's documents: exactly the keys under `{folder}/{storage key}/` — the
     * trailing slash keeps a sibling whose key only starts the same out — listed on every page of the listing.
     */
    @Test
    fun `a project's folder is listed under its own prefix only, page after page`() {
        val acme = S3PhaseDocumentStore(s3, config) { "acme-web" }
        `when`(s3.listObjectsV2(any(ListObjectsV2Request::class.java))).thenAnswer { call ->
            val request = call.getArgument<ListObjectsV2Request>(0)
            if (request.continuationToken() == null) {
                ListObjectsV2Response
                    .builder()
                    .contents(S3Object.builder().key("delivery-docs/acme-web/ACME-1/web/plan.md").build())
                    .isTruncated(true)
                    .nextContinuationToken("page-2")
                    .build()
            } else {
                ListObjectsV2Response
                    .builder()
                    .contents(
                        S3Object.builder().key("delivery-docs/acme-web/ACME-2/web/review.md").build(),
                        S3Object.builder().key("delivery-docs/acme-web2/ACME-1/web/plan.md").build(),
                    ).build()
            }
        }

        val keys = acme.projectFolderKeys()

        assertThat(keys).containsExactly("delivery-docs/acme-web/ACME-1/web/plan.md", "delivery-docs/acme-web/ACME-2/web/review.md")
        val listed = ArgumentCaptor.forClass(ListObjectsV2Request::class.java)
        verify(s3, times(2)).listObjectsV2(listed.capture())
        assertThat(listed.allValues.map { it.prefix() }).containsOnly("delivery-docs/acme-web/")
        verify(s3, never()).deleteObject(any(DeleteObjectRequest::class.java))
    }

    @Test
    fun `with no folder configured a project's prefix is its storage key alone`() {
        val acme = S3PhaseDocumentStore(s3, config.copy(folder = " / ")) { "acme-web" }
        `when`(s3.listObjectsV2(any(ListObjectsV2Request::class.java))).thenReturn(ListObjectsV2Response.builder().build())

        assertThat(acme.projectFolderKeys()).isEmpty()

        val listed = ArgumentCaptor.forClass(ListObjectsV2Request::class.java)
        verify(s3).listObjectsV2(listed.capture())
        assertThat(listed.value.prefix()).isEqualTo("acme-web/")
    }

    /** A blank project folder would be the folder that holds every project's: it is refused before anything is listed or written. */
    @Test
    fun `a blank project folder is refused, nothing listed or written`() {
        for (blank in listOf("", " ")) {
            val nameless = S3PhaseDocumentStore(s3, config) { blank }

            assertThatThrownBy { nameless.projectFolderKeys() }.isInstanceOf(IllegalArgumentException::class.java)
            assertThatThrownBy { nameless.save("ACME-1", "web", "plan.md", "the plan") }.isInstanceOf(IllegalArgumentException::class.java)
        }
        verify(s3, never()).listObjectsV2(any(ListObjectsV2Request::class.java))
        verify(s3, never()).putObject(any(PutObjectRequest::class.java), any(RequestBody::class.java))
    }

    /**
     * The keys listed are deleted a thousand to a `DeleteObjects` request; the keys S3 names as not deleted, and a whole batch
     * it refuses, are counted and passed over — the next batch goes on.
     */
    @Test
    fun `listed keys are deleted in batches of a thousand, a failure counted and passed over`() {
        val keys = (1..2500).map { "delivery-docs/acme-web/ACME-$it/web/plan.md" }
        var batch = 0
        `when`(s3.deleteObjects(any(DeleteObjectsRequest::class.java))).thenAnswer { call ->
            val request = call.getArgument<DeleteObjectsRequest>(0)
            when (++batch) {
                1 ->
                    DeleteObjectsResponse
                        .builder()
                        .errors(
                            S3Error
                                .builder()
                                .key(request.delete().objects()[0].key())
                                .code("AccessDenied")
                                .build(),
                        ).build()
                2 -> throw RuntimeException("Slow down")
                else -> DeleteObjectsResponse.builder().build()
            }
        }

        val done = store.deleteKeys(keys)

        val sent = ArgumentCaptor.forClass(DeleteObjectsRequest::class.java)
        verify(s3, times(3)).deleteObjects(sent.capture())
        assertThat(sent.allValues.map { it.delete().objects().size }).containsExactly(1000, 1000, 500)
        assertThat(sent.allValues.flatMap { request -> request.delete().objects().map { it.key() } }).containsExactlyElementsOf(keys)
        assertThat(sent.allValues.map { it.bucket() }).containsOnly("acme-cruise")
        assertThat(done.deleted to done.failed).isEqualTo(1499 to 1001)
        verify(s3, never()).deleteObject(any(DeleteObjectRequest::class.java))
    }

    @Test
    fun `no keys, no request`() {
        assertThat(store.deleteKeys(emptyList())).isEqualTo(S3PhaseDocumentStore.KeysDeletion(deleted = 0, failed = 0))

        verify(s3, never()).deleteObjects(any(DeleteObjectsRequest::class.java))
    }
}
