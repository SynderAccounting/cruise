package com.synder.cruise.security.service

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.TextNode
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.engine.EngineSubscriptionPolicy
import com.synder.cruise.delivery.external.service.PhaseExecutorPolicyService
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.OutboundAddressSettings
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.settings.domain.SettingFeature
import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.settings.domain.SettingsCatalog
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.service.SettingDeleteGuard
import com.synder.cruise.settings.service.SettingValidator
import com.synder.cruise.sources.SourceSettingKeys
import mu.KotlinLogging
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Component
import org.springframework.web.server.ResponseStatusException

private val logger = KotlinLogging.logger {}

/**
 * The settings a new organization starts with: `platform.new-organization-settings`, a JSON object of setting keys and the
 * value each new organization's own row gets ([OrganizationOnboardingService]), seeded with neutral values so the facts stay in
 * settings, not in code. A project-level key still becomes the organization's row, which every project follows until it
 * sets its own ([com.synder.cruise.settings.service.SettingsLookup]). Existing organizations keep the rows they were made with.
 *
 * Checked when saved, so a broken template is refused there rather than met by a new organization: only organization or
 * project keys, never the server's; no secrets (each organization sets its own tokens), no QA keys and none of [OWN]; each
 * value as its own save would check it, with every address https whoever saves it (a new organization is never exempt,
 * [OutboundAddressSettings]); and every [REQUIRED] key given a value. Its row cannot be deleted.
 */
@Component
class NewOrganizationTemplate(
    private val settings: DeliverySettingsResolver,
    /** Every value check, this one among them; resolved when a template is checked, since they are this bean's peers. */
    private val validators: ObjectProvider<SettingValidator>,
    private val addresses: OutboundAddressSettings,
) : SettingValidator,
    SettingDeleteGuard {
    private val mapper = ObjectMapper()

    /**
     * The rows a new organization gets now, in the template's order, checked again as a save would. A broken template is
     * refused (409) with a sentence naming nothing of it, since the person is not the administrator; the details are logged.
     */
    fun rows(): Map<String, String> =
        try {
            checked(settings.getString(KEY, "")).mapValues { (_, value) -> value.stored }
        } catch (e: IllegalArgumentException) {
            logger.warn { "New organizations can't be created until $PLACE is fixed: ${e.message}" }
            throw IllegalStateException(UNAVAILABLE)
        }

    /** The template stored compact, each value as its own save would store it. */
    override fun validate(
        key: String,
        value: String,
    ): String {
        if (key != KEY) return value
        val template = JsonNodeFactory.instance.objectNode()
        checked(value).forEach { (name, checked) -> template.set<JsonNode>(name, checked.node) }
        return mapper.writeValueAsString(template)
    }

    override fun checkDeletable(entry: SettingsEntry) {
        require(entry.key != KEY) { "$KEY cannot be deleted: every new organization starts with it. Edit it under $PLACE instead" }
    }

    /** One value of the template: as its row stores it, and as the template holds it (a JSON value stays one). */
    private data class Checked(
        val stored: String,
        val node: JsonNode,
    )

    /** [value]'s settings, each checked; throws [IllegalArgumentException] naming every problem at once. */
    private fun checked(value: String): Map<String, Checked> {
        require(value.isNotBlank()) { "$KEY cannot be empty: ${REQUIRED.joinToString(", ")} have no value without it" }
        val tree =
            runCatching { mapper.readTree(value) }.getOrNull()?.takeIf { it.isObject }
                ?: throw IllegalArgumentException("$KEY is a JSON object: each setting and the value a new organization starts with")
        val problems = mutableListOf<String>()
        val values = linkedMapOf<String, Checked>()
        tree.properties().forEach { (name, node) ->
            val problem = problemWith(name, node)
            if (problem != null) {
                problems += problem
                return@forEach
            }
            try {
                values[name] = checkedValue(name, node)
            } catch (e: IllegalArgumentException) {
                problems += refusalOf(name, e.message)
            } catch (e: ResponseStatusException) {
                problems += refusalOf(name, e.reason ?: e.message)
            }
        }
        REQUIRED.filterNot { tree.has(it) }.forEach { problems += missing(it) }
        require(problems.isEmpty()) { "$KEY: ${problems.joinToString("; ")}" }
        return values
    }

    private fun refusalOf(
        name: String,
        reason: String?,
    ): String = reason?.takeIf { it.startsWith(name) } ?: "$name: $reason"

    private fun problemWith(
        name: String,
        node: JsonNode,
    ): String? {
        val entry = SettingsCatalog.entry(name) ?: return "$name is not a setting"
        val empty = node.isNull || (node.isTextual && node.asText().isBlank())
        val forProjects = SettingsCatalog.mayBeProjectDefault(name)
        val organizationValue = PhaseExecutorPolicyService.organizationDefaultProblem(name, if (node.isTextual) node.asText() else node.toString())
        return when {
            entry.homeLevel == SettingLevel.PLATFORM -> "$name is the server's own setting, not an organization's or a project's"
            entry.encrypted -> "$name is a secret: each organization sets its own"
            entry.feature == SettingFeature.QA -> "$name is a QA setting: a new organization has no QA, so its pages would hide it and refuse it"
            name in OWN -> "$name ${OWN.getValue(name)}: each organization sets its own"
            name in SEEDED -> "$name is given to each project as it is made: an organization's value would never apply"
            entry.homeLevel == SettingLevel.PROJECT && !forProjects -> "$name is not one an organization sets for its projects"
            empty && name in REQUIRED -> missing(name)
            empty -> "$name is empty: leave it out instead"
            else -> organizationValue
        }
    }

    private fun missing(name: String) = "$name is missing: a new organization cannot do without it"

    /** [node], the template's value of [name], as a save of [name] would store it: a text as it is, any other JSON as JSON. */
    private fun checkedValue(
        name: String,
        node: JsonNode,
    ): Checked {
        val raw = if (node.isTextual) node.asText() else mapper.writeValueAsString(node)
        val stored =
            validators
                .orderedStream()
                .filter { it !== this }
                .toList()
                .fold(raw) { v, validator -> validator.validate(name, v) }
        addresses.requireHttps(name, stored)
        if (name == DeliverySettingKeys.ENGINE_AUTH) {
            // Checked with no organization, whoever's tenant asks: a new organization starts not allowed Codex and Gemini by subscription.
            validators
                .orderedStream()
                .toList()
                .filterIsInstance<EngineSubscriptionPolicy>()
                .firstNotNullOfOrNull { it.problemIn(stored, orgId = null) }
                ?.let { throw IllegalArgumentException(it) }
        }
        val held = if (node.isTextual) TextNode(stored) else runCatching { mapper.readTree(stored) }.getOrNull() ?: TextNode(stored)
        return Checked(stored, held)
    }

    companion object {
        private const val KEY = PlatformSettingKeys.NEW_ORGANIZATION_SETTINGS

        /** The project settings each project gets a row of as it is made: no organization's value of one is ever read. */
        private val SEEDED = SettingsCatalog.SEEDED_IN_EVERY_PROJECT

        private const val PLACE = "Settings → Server → Sign-up → New organization settings"

        /** What a person making an organization is told while the template is broken: nothing of the template itself. */
        const val UNAVAILABLE = "Cruise can't create organizations right now — the Cruise team has been told."

        /**
         * Settings naming who the organization is or what its projects work on, each with what it names: never another's to start
         * with. Beyond these, secrets and QA keys, [SettingsCatalog.mayBeProjectDefault] decides which project settings may be here.
         */
        private val OWN: Map<String, String> =
            mapOf(
                DeliverySettingKeys.GITHUB_ORG to "is the organization's own GitHub organization",
                DeliverySettingKeys.BOT_GITHUB_LOGIN to "is the GitHub login of the organization's own bot",
                IntegrationKeys.CLAUDE_SUBSCRIPTION_OWNER to "names the person whose Claude subscription the organization's sessions draw on",
            ) + SettingsCatalog.PROJECTS_OWN

        /** Source connector keys with no default in code (`SourceSettings`): Jira, GitHub, Figma. Each must be in the template. */
        val REQUIRED: List<String> =
            SettingsCatalog
                .of(SettingLevel.ORG)
                .map { it.key }
                .filter { it in SourceSettingKeys.ALL && it !in SourceSettingKeys.OPTIONAL }
    }
}
