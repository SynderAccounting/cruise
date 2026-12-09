package com.synder.cruise.skills.service

import com.synder.cruise.security.Caller
import com.synder.cruise.skills.domain.SkillCollection
import com.synder.cruise.skills.domain.SkillSourceType
import com.synder.cruise.skills.dto.CheckProblemResponse
import com.synder.cruise.skills.dto.SkillLibraryResponse
import com.synder.cruise.skills.repository.SkillCollectionRepository
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import mu.KotlinLogging
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

private val logger = KotlinLogging.logger {}

/**
 * Check for updates: the newest commit the source of each of an organization's collections fetched from GitHub — a
 * repository, or a plugin's marketplace read at its newest commit and the plugin's own repository as its entry names it now
 * — would install now, read without installing anything and kept on the collection ([SkillCollection.newestCommit]). An
 * archive has no source to read. Only a manager's ask checks: nothing checks by itself.
 *
 * The check holds no lock of the library, so an install or an update goes on beside it — but an organization has one check
 * at a time: each reads repositories on the request's own thread, so a second one asked for meanwhile is refused
 * ([SkillRefusal.checkUnderWay]), not run beside the first. It keeps to its request's time: each collection is read within
 * [PER_COLLECTION], none is started past [START_UNTIL], and none runs past [FINISH_BY] — under the 100 s a proxy in front of
 * the portal waits. A collection not read says why.
 */
@Service
class SkillCheckService(
    private val collections: SkillCollectionRepository,
    private val directories: SkillDirectories,
    private val repositories: RepositoryGit,
    private val plugins: PluginFetcher,
    private val skillLibraryService: SkillLibraryService,
    transactionManager: PlatformTransactionManager,
) {
    private val transaction = TransactionTemplate(transactionManager)

    /** The organizations a check runs for now. */
    private val checking = ConcurrentHashMap.newKeySet<UUID>()

    /**
     * Checks each of [orgId]'s collections fetched from a source, in the order they were installed; the library as it is then.
     * A marketplace several plugins come from is read once. Refused while another check of the organization runs.
     */
    fun check(orgId: UUID): SkillLibraryResponse {
        Caller.refuseDemo()
        if (!checking.add(orgId)) throw SkillRefusal.checkUnderWay()
        try {
            return checked(orgId)
        } finally {
            checking.remove(orgId)
        }
    }

    private fun checked(orgId: UUID): SkillLibraryResponse {
        val started = System.nanoTime()
        val problems = mutableListOf<CheckProblemResponse>()
        val markets = mutableMapOf<String, Result<MarketplaceRead>>()
        for (collection in collections.findByOrgIdOrderByInstalledAtAsc(orgId).filter { it.sourceType != SkillSourceType.ARCHIVE }) {
            val elapsed = Duration.ofNanos(System.nanoTime() - started)
            if (elapsed > START_UNTIL) {
                problems += CheckProblemResponse(collection.id.toString(), NOT_REACHED)
                continue
            }
            try {
                val timeout = minOf(PER_COLLECTION, FINISH_BY - elapsed)
                val newest = directories.staged(orgId) { stage -> newestOf(collection, stage, timeout, markets) }
                transaction.executeWithoutResult { collections.recordCheck(collection.id, newest, Instant.now()) }
            } catch (e: CollectionProblem) {
                logger.info { "Could not check collection ${collection.name} (${collection.id}) of organization $orgId: ${e.message}" }
                problems += CheckProblemResponse(collection.id.toString(), e.message)
            }
        }
        return skillLibraryService.list(orgId).copy(checkProblems = problems)
    }

    /**
     * The newest commit [collection]'s source would install now, read within [timeout] — a plugin's marketplace as read before
     * in [markets], else read now and kept there; throws [CollectionProblem] saying why it cannot.
     */
    private fun newestOf(
        collection: SkillCollection,
        stage: File,
        timeout: Duration,
        markets: MutableMap<String, Result<MarketplaceRead>>,
    ): String {
        val deadline = System.nanoTime() + timeout.toNanos()
        return when (val source = SkillSource.of(collection, archive = null)) {
            is GitHubSource -> repositories.newestCommit(source.repository, stage, timeout)
            is PluginSource -> {
                val market =
                    markets.getOrPut(source.marketplace.address) {
                        try {
                            Result.success(plugins.readMarketplace(source.marketplace, stage, timeout))
                        } catch (e: CollectionProblem) {
                            Result.failure(e)
                        }
                    }
                plugins.newestCommit(market.getOrThrow(), source, stage, Duration.ofNanos(deadline - System.nanoTime()).coerceAtLeast(MIN_READ))
            }
            is ArchiveSource -> throw CollectionProblem("An archive has no source to read")
        }
    }

    companion object {
        /** The longest one collection's source is read. */
        val PER_COLLECTION: Duration = Duration.ofSeconds(20)

        /** No collection's read starts later in the check. */
        val START_UNTIL: Duration = Duration.ofSeconds(80)

        /** No read runs later in the check. */
        val FINISH_BY: Duration = Duration.ofSeconds(95)

        /** The least time a plugin's own repository is given to answer, once its marketplace is read. */
        private val MIN_READ: Duration = Duration.ofSeconds(1)

        /** Why a collection the check did not get to has no newer commit read. */
        const val NOT_REACHED = "Not checked: the check ran out of time before it got to this collection. Check again to read it"
    }
}
