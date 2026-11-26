package com.synder.cruise.delivery.docs

import com.synder.cruise.tenancy.TenantSource
import java.io.File
import mu.KotlinLogging

private val logger = KotlinLogging.logger {}

/**
 * What the Settings **Test** button answers for the Files section: can the portal actually reach the targets
 * it has been told to use.
 *
 * Worth having rather than leaving the button inert: "are these credentials right" is the one thing a manager
 * wants to know immediately after typing a key pair, and the only other way to find out is to start a phase
 * and read the log.
 */
class DocumentStorageHealth(
    private val targets: DocumentStorageTargets,
    private val s3: () -> S3PhaseDocumentStore?,
    private val localRoot: () -> File,
    /** Whose test it is: a project's, or an organization's with no project open (Organization settings → Files). */
    private val tenants: TenantSource,
) {
    /**
     * True when every selected target is usable; otherwise **throws with the reason**.
     *
     * Throwing rather than returning false is what puts the cause on screen: the health controller renders a
     * `false` as "Health check returned false" and an exception's message verbatim. A manager looking at a red
     * badge needs to read "s3:PutObject denied", not be sent to the server log to find out.
     */
    fun check(): Boolean {
        if (targets.s3()) {
            val store =
                s3() ?: throw IllegalStateException(
                    "S3 is selected but its settings are incomplete — Access key, Secret key, Region and Bucket must all be set",
                )
            store.reachabilityProblem()?.let {
                logger.warn { "docs: $it" }
                throw IllegalStateException(it)
            }
        }
        if (targets.local() && !organizationsOwn()) {
            val root = localRoot()
            root.mkdirs()
            if (!root.isDirectory || !root.canWrite()) {
                throw IllegalStateException("Local storage folder ${root.path} is not writable by the portal")
            }
        }
        // The branch needs nothing reached: GitHub has its own health check.
        return true
    }

    /**
     * Whether this is an organization's test, run with no project open. The local folder is a project's own — under its
     * repositories' base, which no organization has — so that test reaches S3 alone and leaves the folder to each
     * project's.
     */
    private fun organizationsOwn(): Boolean = tenants.current()?.let { !it.isPlatform && it.projectId == null } ?: false
}
