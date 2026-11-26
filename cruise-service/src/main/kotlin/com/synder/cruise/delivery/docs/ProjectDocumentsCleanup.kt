package com.synder.cruise.delivery.docs

import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import org.springframework.stereotype.Component

/**
 * A deleted project's phase documents in S3: every object under its own prefix in its document store,
 * `{folder}/{storage key}/` ([S3PhaseDocumentStore.projectFolderKeys]). The store is found ([locate]) while the project's
 * row — and its settings rows — still exist, as the project's explicit [Tenant]: a project with an S3 connection of its own
 * is cleaned in its own bucket, not in its organization's. Its keys are listed once the row is gone, and only those are
 * deleted, later ([ProjectDocuments.delete]).
 */
@Component
class ProjectDocumentsCleanup(
    private val s3: PhaseDocumentStoreConfig.CachedS3Store,
) {
    /**
     * The document store of the project [tenant] names, as its settings say now; null when it has no S3 connection, so there
     * is nothing to delete there. Refused for a project with no folder of its own (the root project's): its prefix would be every
     * project's.
     */
    fun locate(tenant: Tenant): ProjectDocuments? {
        require(!tenant.isPlatform && tenant.projectId != null && tenant.storageKey.isNotEmpty()) {
            "A project's documents are deleted under its own folder: ${Tenant.describe(tenant)} has none"
        }
        return TenantContext.run(tenant) { s3.current() }?.let { ProjectDocuments(it, tenant) }
    }

    /** A deleted project's documents in the store [locate] found for it. */
    class ProjectDocuments internal constructor(
        private val store: S3PhaseDocumentStore,
        private val tenant: Tenant,
    ) {
        /** The keys of its documents now, every page of the listing; throws when S3 refuses it. */
        fun keys(): List<String> = TenantContext.run(tenant) { store.projectFolderKeys() }

        /** Deletes [keys], and nothing else, in batches; never throws. */
        fun delete(keys: List<String>): S3PhaseDocumentStore.KeysDeletion = store.deleteKeys(keys)
    }
}
