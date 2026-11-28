package com.synder.cruise.delivery.service

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.security.Caller
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.settings.service.SettingValidator
import org.springframework.stereotype.Component

/**
 * Who may close a task as done, and in which of its phases ([DeliverySettingKeys.CLOSE_BY_ROLE]): a JSON object of project
 * role to phases, `{"LEAD": ["REVIEW", "TESTING"]}`. The organization's manager always may; a holder of a role the setting
 * names may in the phases listed for it; unset or empty, nobody else. Checked as it is saved: an unknown role or phase is
 * refused.
 */
@Component
class CloseByRole : SettingValidator {
    override fun validate(
        key: String,
        value: String,
    ): String {
        if (key != DeliverySettingKeys.CLOSE_BY_ROLE || value.isBlank()) return value
        return MAPPER.writeValueAsString(parse(value).mapValues { (_, phases) -> phases.map { it.name } })
    }

    companion object {
        private val MAPPER = ObjectMapper()

        /** The roles a project may let close a task, in the order the settings page lists them. */
        val ROLES: List<String> = listOf(Roles.DEVELOPER, Roles.QA, Roles.LEAD, Roles.PROJECT_MANAGER, Roles.PRODUCT_OWNER)

        /** The phases a task may be closed in: every phase before Done. */
        val PHASES: List<DeliveryPhase> = DeliveryPhase.entries.filter { it != DeliveryPhase.DONE }

        private const val EXAMPLE = """{"LEAD": ["REVIEW", "TESTING"]}"""

        /**
         * [value] read as role to phases, roles and phases in their own order and each named once; refused with what is accepted
         * when it is not a JSON object of known roles to lists of known phases.
         */
        fun parse(value: String): Map<String, List<DeliveryPhase>> {
            val tree =
                runCatching { MAPPER.readTree(value) }.getOrNull()?.takeIf { it.isObject }
                    ?: throw IllegalArgumentException("Who may close a task is a JSON object of roles to phases, e.g. $EXAMPLE")
            val byRole = mutableMapOf<String, List<DeliveryPhase>>()
            tree.properties().forEach { (name, phases) ->
                val role = name.trim().uppercase()
                require(role in ROLES) {
                    "\"${name.take(
                        SHOWN,
                    )}\" is not a role that may close a task: use ${ROLES.joinToString(", ")} — the organization's manager always may"
                }
                byRole[role] = phasesOf(role, phases)
            }
            return ROLES.filter { it in byRole }.associateWith { byRole.getValue(it) }
        }

        private fun phasesOf(
            role: String,
            phases: JsonNode,
        ): List<DeliveryPhase> {
            require(phases.isArray && phases.all { it.isTextual }) { "$role's phases are a list of phase names, e.g. [\"REVIEW\", \"TESTING\"]" }
            val named =
                phases.map { node ->
                    val phase = node.asText().trim().uppercase()
                    PHASES.firstOrNull { it.name == phase }
                        ?: throw IllegalArgumentException(
                            "\"${node.asText().take(SHOWN)}\" is not a phase a task can be closed in: use ${PHASES.joinToString(", ") { it.name }}",
                        )
                }
            return PHASES.filter { it in named }
        }

        /** The project's setting as role to phases; unset or unreadable, nobody's. */
        fun of(settings: DeliverySettingsResolver): Map<String, Set<DeliveryPhase>> =
            settings
                .getStringListMap(DeliverySettingKeys.CLOSE_BY_ROLE, emptyMap())
                .mapKeys { (role, _) -> role.trim().uppercase() }
                .filterKeys { it in ROLES }
                .mapValues { (_, phases) -> phases.mapNotNull { name -> PHASES.firstOrNull { it.name == name.trim().uppercase() } }.toSet() }

        /** The roles the project lets close a task in [phase], in the page's order. */
        fun rolesFor(
            settings: DeliverySettingsResolver,
            phase: DeliveryPhase,
        ): List<String> {
            val matrix = of(settings)
            return ROLES.filter { phase in matrix[it].orEmpty() }
        }

        /** Whether the caller may close a task in [phase]: the organization's manager, or a holder of a role the project lets. */
        fun callerMay(
            settings: DeliverySettingsResolver,
            phase: DeliveryPhase,
        ): Boolean {
            if (phase == DeliveryPhase.DONE) return false
            if (Caller.isManager()) return true
            return rolesFor(settings, phase).any { Caller.hasRole(it) }
        }

        /** How much of a refused name its refusal repeats. */
        private const val SHOWN = 40
    }
}
