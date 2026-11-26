package com.synder.cruise.delivery.external

import com.synder.cruise.delivery.domain.PhaseGroup
import org.springframework.stereotype.Component

/**
 * The briefs an external agent works from — what its work order means and how to report, one per family of phases — served
 * by the portal rather than copied off a page. An agent reads its own with its token ([forPhases], `GET /api/agent/brief`)
 * and people read them under Settings → Agents ([render]); both get the text this portal was built with, with this portal's
 * address in it. The copy an operator used to save fell behind with every release that changed the contract, and
 * "re-copy the brief" became a line of every release note.
 *
 * The texts live in `resources/agent-briefs/<key>.md`, with [PLACEHOLDER] where the portal's address goes.
 */
@Component
class AgentBriefs {
    /** One family of phases, and the brief written for an agent that serves any of them. In pipeline order. */
    enum class Brief(
        val key: String,
        val group: PhaseGroup,
    ) {
        ANALYST("analyst", PhaseGroup.ANALYSIS),
        IMPLEMENT("implement", PhaseGroup.DEVELOPMENT),
        QA("qa", PhaseGroup.QA),
        ;

        companion object {
            fun byKey(key: String): Brief? = entries.find { it.key == key }
        }
    }

    private val sources: Map<Brief, String> = Brief.entries.associateWith(::load)

    /** [brief] with this portal's address — [portalUrl], such as `https://cruise.example.com` — where it names the API. */
    fun render(
        brief: Brief,
        portalUrl: String,
    ): String = sources.getValue(brief).replace(PLACEHOLDER, portalUrl.trimEnd('/'))

    /** The brief of every family [phases] touch, one after another in pipeline order; empty when no brief covers them. */
    fun forPhases(
        phases: Set<String>,
        portalUrl: String,
    ): String =
        Brief.entries
            .filter { brief -> brief.group.phases.any { it.name in phases } }
            .joinToString(SEPARATOR) { render(it, portalUrl) }

    private fun load(brief: Brief): String =
        checkNotNull(javaClass.getResource("/agent-briefs/${brief.key}.md")) { "agent-briefs/${brief.key}.md is missing from the build" }
            .readText()

    companion object {
        /** Where a brief names the portal's address. */
        const val PLACEHOLDER = "{{PORTAL_URL}}"

        private const val SEPARATOR = "\n\n---\n\n"
    }
}
