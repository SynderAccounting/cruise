package com.synder.cruise.delivery.docs

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.ConnectionClients
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantSource
import java.io.File
import mu.KotlinLogging
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client

private val logger = KotlinLogging.logger {}

/**
 * Builds the one [PhaseDocumentStore] bean from Settings.
 *
 * Nothing is decided at startup any more: a manager can change where documents go without a restart, so both
 * the target list and the S3 connection are read per call. The S3 client is the one expensive part, so it is
 * kept per connection and built only for a connection not seen before.
 */
@Configuration
class PhaseDocumentStoreConfig {
    /**
     * One client holder for the whole application. A bean rather than a local, because both the store and the
     * health check need it and two holders would mean two connection pools for one bucket.
     */
    @Bean
    fun cachedS3Store(
        settings: DeliverySettingsResolver,
        credentials: CredentialResolver,
        tenants: TenantSource,
    ): CachedS3Store = CachedS3Store(settings, credentials, tenants)

    @Bean
    fun phaseDocumentStore(
        targets: DocumentStorageTargets,
        settings: DeliverySettingsResolver,
        cachedS3Store: CachedS3Store,
    ): PhaseDocumentStore {
        val localRoot = { File(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos"), LOCAL_DIR) }
        return RoutingPhaseDocumentStore(targets, { cachedS3Store.current() }, { LocalPhaseDocumentStore(localRoot) })
    }

    @Bean
    fun documentStorageHealth(
        targets: DocumentStorageTargets,
        settings: DeliverySettingsResolver,
        cachedS3Store: CachedS3Store,
        tenants: TenantSource,
    ): DocumentStorageHealth =
        DocumentStorageHealth(
            targets,
            { cachedS3Store.current() },
            { File(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos"), LOCAL_DIR) },
            tenants,
        )

    /**
     * The S3 store for whatever the settings currently say, or null when they do not say enough to connect.
     *
     * One client per connection rather than one per call: an `S3Client` owns a connection pool, and a phase writes several
     * documents in a row. Kept per connection rather than one at a time: a project with an S3 connection of its own would
     * otherwise rebuild the client each time the work alternates between projects, and leave the old one's pool open.
     */
    class CachedS3Store(
        private val settings: DeliverySettingsResolver,
        private val credentials: CredentialResolver,
        /** Whose documents a call reads and writes: the project of the work running now, per call — one client serves them all. */
        private val tenants: TenantSource,
        /** A new client for a configuration; a test hands its own. */
        private val newClient: (S3StorageConfig) -> S3Client = ::s3Client,
    ) {
        private class Built(
            val client: S3Client,
            val store: S3PhaseDocumentStore,
        )

        private val built = ConnectionClients<S3StorageConfig, Built>(CONNECTIONS_KEPT) { it.client.close() }

        fun current(): S3PhaseDocumentStore? {
            val config = readConfig()
            if (!config.usable()) return null
            return built
                .get(config) { connection ->
                    val client = newClient(connection)
                    val store = S3PhaseDocumentStore(client, connection) { projectFolder(tenants.current()) }
                    logger.info { "docs: S3 client built for s3://${connection.bucket}/${connection.normalizedFolder()}" }
                    Built(client, store)
                }.store
        }

        /**
         * The folder of [tenant]'s project: its storage key — empty for the root project's, whose documents sit at the folder's root.
         * Work with no project — no tenant, the platform, an organization alone — is refused rather than given that root:
         * it would read and write the root project's documents.
         */
        private fun projectFolder(tenant: Tenant?): String {
            check(tenant != null && !tenant.isPlatform && tenant.projectId != null) { "No project is open: phase documents belong to a project" }
            return tenant.storageKey
        }

        /** Closes the clients as the application stops: Spring calls a bean's `close` by itself. */
        fun close() = built.closeAll()

        /**
         * The credentials come through [CredentialResolver], which decrypts; everything else through the
         * settings resolver, which does not. Reading an encrypted row through the settings resolver yields
         * base64 ciphertext and a client that fails every request on a signature error naming nothing useful.
         */
        private fun readConfig(): S3StorageConfig =
            S3StorageConfig(
                accessKey = credentials.resolveOrNull(DeliverySettingKeys.S3_ACCESS_KEY).orEmpty(),
                secretKey = credentials.resolveOrNull(DeliverySettingKeys.S3_SECRET_KEY).orEmpty(),
                // No region in the code: the setting holds it (seeded us-west-2), and without one S3 is not configured.
                region = settings.getString(DeliverySettingKeys.S3_REGION, ""),
                bucket = settings.getString(DeliverySettingKeys.S3_BUCKET, ""),
                folder = settings.getString(DeliverySettingKeys.S3_FOLDER, "delivery-docs"),
            )
    }

    companion object {
        /** Beside the worktrees but inside no repository, so `git clean` and the janitor never reach it. */
        const val LOCAL_DIR = ".phase-docs"

        /** S3 connections whose clients are kept: more than an organization's projects use at once. */
        const val CONNECTIONS_KEPT = 8
    }
}

/** An S3 client — and its connection pool — for [config]'s region and key pair. */
private fun s3Client(config: S3StorageConfig): S3Client =
    S3Client
        .builder()
        .region(Region.of(config.region))
        .credentialsProvider(
            StaticCredentialsProvider.create(AwsBasicCredentials.create(config.accessKey, config.secretKey)),
        ).build()
