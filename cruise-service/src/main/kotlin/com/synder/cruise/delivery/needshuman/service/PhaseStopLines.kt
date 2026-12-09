package com.synder.cruise.delivery.needshuman.service

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.PrimaryRepo
import com.synder.cruise.delivery.docs.PhaseDocumentReader
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseDocuments
import com.synder.cruise.delivery.dto.AgentDocument
import com.synder.cruise.delivery.service.SessionWorkspaceManager
import com.synder.cruise.shared.files.AgentFiles
import java.io.File
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Reads the stop lines an agent leaves when a phase or a round of review comments ends ([StopLines]) and raises their flags
 * ([AgentStopLineFlags]): from the phase's document in every repository in scope after a local session, from the review
 * document after a local round, from the documents and the summary an external agent reports. A line once raised is not
 * raised again, however often its document is read. Never throws: a document that cannot be read stops nothing, and the
 * server's log says why.
 */
@Component
class PhaseStopLines(
    private val reader: PhaseDocumentReader,
    private val workspace: SessionWorkspaceManager,
    private val settings: DeliverySettingsResolver,
    private val stopLineFlags: AgentStopLineFlags,
) {
    /** After the last local session of [task]'s phase: its document in each repository in scope. True when it stopped the task. */
    fun afterLocalPhase(task: DeliveryTask): Boolean =
        safely(task) {
            val document = PhaseDocuments.of(task.phase) ?: return@safely false
            val texts = scoped(task).mapNotNull { target -> localDocument(task, target, document)?.let { target.repo to it } }
            stopLineFlags.raise(task, texts, LOCAL)
        }

    /** After a local round of review comments on [repo]: the review document, where the round's prompt asks for its lines. */
    fun afterLocalRound(
        task: DeliveryTask,
        repo: String,
    ): Boolean =
        safely(task) {
            val target = task.repoTargets.firstOrNull { it.repo == repo } ?: return@safely false
            val document = PhaseDocuments.of(DeliveryPhase.REVIEW) ?: return@safely false
            val text = localDocument(task, target, document) ?: return@safely false
            stopLineFlags.raise(task, listOf(repo to text), LOCAL)
        }

    /**
     * After an external agent's result on [task]: the [documents] it reported, each about its repository (none named: the
     * first of the work order), and its [summary], about the task. True when they stopped the task.
     */
    fun afterExternal(
        task: DeliveryTask,
        documents: List<AgentDocument>,
        summary: String?,
        agent: String?,
    ): Boolean =
        safely(task) {
            val first = scoped(task).firstOrNull()?.repo
            val texts = documents.map { (it.repo?.takeIf(String::isNotBlank) ?: first) to it.content } + listOfNotNull(summary?.let { null to it })
            stopLineFlags.raise(task, texts, agent ?: AGENT)
        }

    private fun localDocument(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        document: String,
    ): String? {
        val written =
            workspace
                .sessionDirOrNull(target.repo, target.branch)
                ?.let { workingCopy -> AgentFiles.readText(File(workingCopy, "docs/${task.issueKey}/$document"), workingCopy) }
        if (written != null) return written
        return runCatching { reader.read(task.issueKey, target.repo, target.branch, listOf(document))[document] }
            .onFailure { logger.warn { "${task.issueKey}: could not read $document of ${target.repo} for its stop lines: ${it.message}" } }
            .getOrNull()
    }

    private fun scoped(task: DeliveryTask) = task.scopedTargets(PrimaryRepo.orderOf(settings))

    private fun safely(
        task: DeliveryTask,
        work: () -> Boolean,
    ): Boolean =
        try {
            work()
        } catch (e: Exception) {
            logger.error(e) { "${task.issueKey}: the agent's stop lines could not be read" }
            false
        }

    private companion object {
        const val LOCAL = "the local session"
        const val AGENT = "the agent"
    }
}
