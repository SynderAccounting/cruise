package com.synder.cruise.delivery.snapshot

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.prompts.PromptSource
import com.synder.cruise.delivery.prompts.TemplateUse
import com.synder.cruise.delivery.snapshot.domain.TaskSettingsSnapshot
import com.synder.cruise.delivery.snapshot.repository.TaskSettingsSnapshotRepository
import com.synder.cruise.delivery.snapshot.service.TaskSettingsSnapshotsService
import com.synder.cruise.settings.dto.SettingSource
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * What a task keeps from its settings snapshot: its current version, read back — the engine and model of each phase
 * (`delivery.models-by-phase`) and the prompt templates its sessions run on, whatever the project has saved since.
 *
 * It reads the table itself, not through [TaskSettingsSnapshotsService]: the engine choice and the prompt templates read what a task
 * keeps, and a snapshot is taken with the prompt templates — so this sits below both, and neither depends on the other.
 *
 * Every read runs in a transaction of its own ([OwnTransaction]) and is caught outside it: a version that cannot be read is
 * logged and answered as nothing kept, and the task runs on its project's settings — it never fails the start, the claim or
 * the run that asked.
 */
@Component
class KeptSettings(
    private val snapshots: TaskSettingsSnapshotRepository,
    private val mapper: ObjectMapper,
    private val own: OwnTransaction,
) {
    /** [taskId]'s current snapshot version, in a transaction of its own; null before its first start, and when it cannot be read. */
    fun current(taskId: UUID): TaskSettingsSnapshot? =
        try {
            own.now { snapshots.findFirstByTaskIdOrderByVersionDesc(taskId) }
        } catch (e: Exception) {
            logger.warn { "task-settings: what task $taskId keeps could not be read — it runs on its project's settings: ${e.message}" }
            null
        }

    /**
     * `delivery.models-by-phase` as [snapshot] keeps it, read as the engine choice reads the setting: its raw value, and `{}`
     * for one the version recorded unset or empty — the setting's own default. Null when the version does not hold the key.
     */
    fun modelsByPhase(snapshot: TaskSettingsSnapshot): String? {
        val kept = valuesOf(snapshot)[DeliverySettingKeys.MODELS_BY_PHASE] ?: return null
        return kept.value?.takeIf { it.isNotBlank() } ?: NO_MODELS
    }

    /** [snapshot]'s values read back, `{key: {value, from}}`; what cannot be read is left out. */
    fun valuesOf(snapshot: TaskSettingsSnapshot): Map<String, SettingValue> =
        try {
            mapper
                .readTree(snapshot.settingValues)
                .properties()
                .mapNotNull { (key, node) ->
                    val from = SettingSource.entries.firstOrNull { it.name == node.path("from").asText() } ?: return@mapNotNull null
                    key to
                        SettingValue(
                            value = node.path("value").takeIf { it.isTextual }?.asText(),
                            from = from,
                        )
                }.toMap()
        } catch (e: Exception) {
            logger.warn { "task-settings: unreadable values of task ${snapshot.taskId} v${snapshot.version}: ${e.message}" }
            emptyMap()
        }

    /** [snapshot]'s templates read back, `{KEY: {source, version, hash}}`; what cannot be read is left out. */
    fun promptsOf(snapshot: TaskSettingsSnapshot): Map<String, TemplateUse> =
        try {
            mapper
                .readTree(snapshot.prompts)
                .properties()
                .mapNotNull { (key, node) ->
                    val source = PromptSource.entries.firstOrNull { it.name == node.path("source").asText() } ?: return@mapNotNull null
                    key to
                        TemplateUse(
                            source,
                            node.path("version").takeIf { it.isInt }?.asInt(),
                            node.path("hash").takeIf { it.isTextual }?.asText(),
                        )
                }.toMap()
        } catch (e: Exception) {
            logger.warn { "task-settings: unreadable prompts of task ${snapshot.taskId} v${snapshot.version}: ${e.message}" }
            emptyMap()
        }

    private companion object {
        /** `delivery.models-by-phase` unset: no phase named, every phase on Claude's default. */
        const val NO_MODELS = "{}"
    }
}
