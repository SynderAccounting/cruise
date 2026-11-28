package com.synder.cruise.sources.collector

import com.synder.cruise.integration.Integration
import com.synder.cruise.integration.confluence.ConfluenceLinks
import com.synder.cruise.integration.figma.FigmaLinks
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.sources.CloudWatchSourceConfig
import com.synder.cruise.sources.ConfluenceSourceConfig
import com.synder.cruise.sources.DataApiSourceConfig
import com.synder.cruise.sources.LinkRule
import com.synder.cruise.sources.SourceSettings
import com.synder.cruise.sources.collector.domain.SourceItemKind
import java.nio.file.Path
import mu.KotlinLogging
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.server.ResponseStatusException

private val logger = KotlinLogging.logger {}

/**
 * Every kind of source the collector loads, in one place: which links in a ticket are sources of which kind, what an
 * agent's request names, how many of a kind a collection takes from the ticket, and what loads each. The collection
 * and the agents' requests both go through here, so a kind is known to both or to neither — and each connector's part
 * comes from its section under Settings → Sources: a connector that is off has no kind.
 *
 * A source's id says which connector loads it — `jira:`, `figma:`, `confluence:`, `data-api:<recipe>:`, `logs:<source>:` —
 * and its kind is what an agent asks for: `jira`, `figma`, `confluence`, a recipe's name, or a log source's. A name both a
 * recipe and a log source take is the recipe's. An integration the organization may not use has no kind either: its
 * connector is off ([SourceSettings]), and the collector's Figma links are no sources without Figma.
 */
@Component
class SourceKinds(
    private val sources: SourceSettings,
    private val jira: JiraClient,
    private val linked: LinkedSourceLoader,
    private val confluencePages: ConfluencePages,
    private val dataApiRecipes: DataApiRecipes,
    private val logSources: LogSources,
) {
    /**
     * What [TicketLinks.find] reads a ticket of [taskKey] with: the collector's link rules — issues on the portal's Jira,
     * Figma designs — and then each connector that is on: a page of the Confluence site, a link a rule of the data API knows.
     */
    fun matcher(taskKey: String): (url: String, where: String) -> TicketLink? {
        val figmaOn = figma()
        val rules = sources.collector().links.filter { it.kind != LinkRule.FIGMA || figmaOn }
        val jiraHost = TicketLinks.hostOf(jira.browseBaseUrl())
        val confluence = confluence()
        val dataApi = dataApi()
        return { url, where ->
            TicketLinks.byRules(url, where, rules, jiraHost, taskKey)
                ?: confluence?.takeIf { ConfluenceLinks.onSite(url, it.siteUrl) }?.let { confluencePage(url, where) }
                ?: dataApi?.let { recipeLink(it, url, where, recipe = null) }
        }
    }

    /** The source an agent's request for [kind] [ref] names — refused, saying why, when the collector cannot load it. */
    fun requested(
        kind: String?,
        ref: String,
        taskKey: String,
    ): TicketLink =
        when (kind) {
            LinkRule.JIRA -> {
                if (!ISSUE_KEY.matches(ref)) throw bad("ref must be a Jira issue key, like ACME-123")
                if (ref == taskKey) throw bad("$ref is the task itself — its ticket is ticket.md")
                TicketLink(LinkRule.JIRA, ref, "jira:$ref", REQUEST)
            }
            LinkRule.FIGMA -> {
                if (!figma()) throw bad("Figma is not available for this organization")
                val rules = runCatching { sources.collector().links }.getOrDefault(emptyList()).filter { it.kind == LinkRule.FIGMA }
                val id = rules.firstNotNullOfOrNull { idOf(it, ref) } ?: throw bad("ref is not a Figma link the collector can read")
                TicketLink(LinkRule.FIGMA, ref, "figma:$id:${FigmaLinks.nodeIdOf(ref) ?: "file"}", REQUEST)
            }
            CONFLUENCE -> {
                val site = confluence()?.siteUrl ?: throw bad("Confluence is off on this portal")
                if (!DIGITS.matches(ref) && !ConfluenceLinks.onSite(ref, site)) throw bad("ref must be a page link on $site, or a page id")
                confluencePage(ref, REQUEST) ?: throw bad("ref names no Confluence page")
            }
            else -> recipeRequest(kind, ref)
        }

    /** How many sources of [link]'s kind a collection loads from the ticket's links; past it a link is named, not tried. */
    fun preloadLimit(link: TicketLink): Int =
        when (connectorOf(link)) {
            LinkRule.JIRA -> sources.collector().jira.linkedIssues
            LinkRule.FIGMA -> sources.collector().figma.links
            CONFLUENCE -> confluence()?.pagesPerSnapshot ?: 0
            DATA_API -> dataApi()?.recipes?.get(link.kind)?.preload ?: 0
            // No ticket's link is a query: lines come along with a link of the recipe their source preloads with.
            LOGS ->
                cloudwatch()
                    ?.logs
                    ?.get(link.kind)
                    ?.preload
                    ?.max ?: 0
            else -> 0
        }

    /**
     * What comes along with [link] in a collection: for a source of a data API's recipe — a job — the lines of each log source
     * that preloads with that recipe, its id one the log source takes.
     */
    fun alongside(link: TicketLink): List<TicketLink> {
        if (connectorOf(link) != DATA_API) return emptyList()
        val id = DataApiRecipes.idsOf(link.sourceId).second
        return cloudwatch()
            ?.logs
            .orEmpty()
            .filter { (_, source) -> source.preload?.with == link.kind && source.idRegex.matches(id) && LogSources.SAFE_ID.matches(id) }
            .map { (name, _) -> TicketLink(name, id, "${LogSources.PREFIX}$name:$id", link.where) }
    }

    /** How many sources of [link]'s kind one run may ask for, when its connector caps them on top of the run's budget. */
    fun perRun(link: TicketLink): Int? = if (connectorOf(link) == LOGS) cloudwatch()?.limits?.perExecution ?: 0 else null

    /** What [link] becomes in the snapshot. */
    fun itemKind(link: TicketLink): SourceItemKind =
        when (connectorOf(link)) {
            LinkRule.JIRA -> SourceItemKind.JIRA_LINKED_ISSUE
            CONFLUENCE -> SourceItemKind.CONFLUENCE_PAGE
            DATA_API -> SourceItemKind.DATA_API
            LOGS -> SourceItemKind.LOGS
            else -> SourceItemKind.FIGMA
        }

    /** Loads [link] into the snapshot folder [dir]; what cannot be loaded is recorded on its item, with the reason. */
    fun load(
        link: TicketLink,
        reason: String,
        dir: Path,
        recorder: SnapshotRecorder,
    ) {
        fun off(connector: String) {
            recorder.notLoaded(link.sourceId, itemKind(link), link.ref, link.ref, reason, "$connector is off on this portal")
        }
        when (connectorOf(link)) {
            LinkRule.JIRA -> linked.jiraIssue(link, reason, dir, recorder)
            LinkRule.FIGMA -> linked.figma(link, reason, dir, recorder, sources.collector().figma)
            CONFLUENCE -> confluence()?.let { confluencePages.load(link, reason, dir, recorder, it) } ?: off("Confluence")
            DATA_API -> dataApi()?.let { dataApiRecipes.load(link, reason, dir, recorder, it) } ?: off("The data API")
            LOGS -> cloudwatch()?.let { logSources.load(link, reason, dir, recorder, it) } ?: off("CloudWatch")
            else -> recorder.notLoaded(link.sourceId, itemKind(link), link.ref, link.ref, reason, "no connector loads ${link.kind}")
        }
    }

    /** The kinds an agent's run may ask for now. */
    fun available(): List<SourceKind> =
        listOfNotNull(
            SourceKind(LinkRule.JIRA, "an issue key, like ACME-123"),
            SourceKind(LinkRule.FIGMA, "a Figma link").takeIf { figma() },
            confluence()?.let { SourceKind(CONFLUENCE, "a page link on ${it.siteUrl}, or a page id") },
        ) + dataApi()?.recipes.orEmpty().map { (name, recipe) -> SourceKind(name, "an id matching ${recipe.id}, or a link to one") } +
            cloudwatch()
                ?.logs
                .orEmpty()
                .filterKeys { dataApi()?.recipes?.containsKey(it) != true }
                .map { (name, source) ->
                    SourceKind(name, "an id matching ${source.id}: its lines from ${source.logGroup}, over the window the data API gives")
                }

    /** A request for a recipe's source — an id of its kind, or a link one of its rules knows — or for a log source's lines. */
    private fun recipeRequest(
        kind: String?,
        ref: String,
    ): TicketLink {
        val dataApi = dataApi()
        val recipe = kind?.let { dataApi?.recipes?.get(it) } ?: return logsRequest(kind, ref)
        if (recipe.idRegex.matches(ref)) return TicketLink(kind, ref, "${DataApiRecipes.PREFIX}$kind:$ref", REQUEST)
        return recipeLink(dataApi!!, ref, REQUEST, recipe = kind) ?: throw bad("ref must be an id of $kind (${recipe.id}) or a link to one")
    }

    /** A request for the lines of one id of the log source [kind]. */
    private fun logsRequest(
        kind: String?,
        ref: String,
    ): TicketLink {
        val source = kind?.let { cloudwatch()?.logs?.get(it) } ?: throw bad("kind must be one of ${available().joinToString(", ") { it.kind }}")
        if (!source.idRegex.matches(ref) || !LogSources.SAFE_ID.matches(ref)) throw bad("ref must be an id of $kind (${source.id})")
        return TicketLink(kind, ref, "${LogSources.PREFIX}$kind:$ref", REQUEST)
    }

    /** The connector that loads [link], by its source id. */
    private fun connectorOf(link: TicketLink): String = link.sourceId.substringBefore(':')

    /** Whether the organization may use Figma: without it, the collector takes no Figma link. */
    private fun figma(): Boolean = sources.available(Integration.FIGMA)

    /** Confluence when it is on; a section the portal cannot read is off, and says so in the log. */
    private fun confluence(): ConfluenceSourceConfig? = optional { sources.confluence() }

    private fun dataApi(): DataApiSourceConfig? = optional { sources.dataApi() }

    private fun cloudwatch(): CloudWatchSourceConfig? = optional { sources.cloudwatch() }

    private fun <T> optional(read: () -> T?): T? =
        try {
            read()
        } catch (e: IllegalStateException) {
            logger.warn { "sources: ${e.message}" }
            null
        }

    /** The page [ref] names — a link or an id — as a source, or null when it names none. */
    private fun confluencePage(
        ref: String,
        where: String,
    ): TicketLink? = ConfluenceLinks.pageIdOf(ref)?.let { TicketLink(CONFLUENCE, ref, ConfluencePages.PREFIX + it, where) }

    /** The recipe source [url] links to by the data API's link rules — of [recipe] only, when one is named — or null. */
    private fun recipeLink(
        dataApi: DataApiSourceConfig,
        url: String,
        where: String,
        recipe: String?,
    ): TicketLink? =
        dataApi.links
            .filter { recipe == null || it.recipe == recipe }
            .firstNotNullOfOrNull { rule ->
                rule.regex
                    .find(url)
                    ?.groupValues
                    ?.getOrNull(1)
                    ?.takeIf { id -> id.isNotEmpty() && dataApi.recipes[rule.recipe]?.idRegex?.matches(id) == true }
                    ?.let { id -> TicketLink(rule.recipe, url, "${DataApiRecipes.PREFIX}${rule.recipe}:$id", where) }
            }

    /** The id [rule] finds in [ref] — its first group — or null. */
    private fun idOf(
        rule: LinkRule,
        ref: String,
    ): String? =
        rule.regex
            .find(ref)
            ?.let { it.groupValues.getOrNull(1) }
            ?.ifEmpty { null }

    private fun bad(message: String) = ResponseStatusException(HttpStatus.BAD_REQUEST, message)

    companion object {
        const val CONFLUENCE = LinkRule.CONFLUENCE

        /** The connector part of a recipe source's id, and of a log source's. */
        private const val DATA_API = "data-api"
        private const val LOGS = "logs"

        /** Where a requested source is said to come from. */
        private const val REQUEST = "a request"
        private val DIGITS = Regex("""\d+""")

        /** What a Jira issue key looks like — Jira's protocol, not a fact about one Jira. */
        private val ISSUE_KEY = Regex("[A-Z][A-Z0-9_]*-\\d+")
    }
}
