package com.synder.cruise.sources.collector

import com.fasterxml.jackson.databind.JsonNode
import com.synder.cruise.integration.dataapi.DataApiClient
import com.synder.cruise.sources.DataApiRecipe
import com.synder.cruise.sources.DataApiSourceConfig
import com.synder.cruise.sources.RecipeStep
import com.synder.cruise.sources.collector.domain.SourceItemKind
import com.synder.cruise.sources.render.JsonMarkdown
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import org.springframework.stereotype.Component
import org.springframework.web.util.UriUtils

/**
 * A source of the data API → `sources/data-api/<recipe>-<id>.md`: its recipe's calls made in order through the API's
 * client, each answer a section of the file under the title the recipe gives it. A call whose placeholder has no value is skipped and
 * named; an optional call that fails is a note; any other failure leaves the source not loaded, with the reason. What a
 * recipe follows is loaded after it, as a source of its own.
 */
@Component
class DataApiRecipes(
    private val dataApi: DataApiClient,
    private val folder: SnapshotFolder,
) {
    fun load(
        link: TicketLink,
        reason: String,
        dir: Path,
        recorder: SnapshotRecorder,
        config: DataApiSourceConfig,
        followed: Boolean = false,
    ) {
        val (name, id) = idsOf(link.sourceId)
        val recipe = config.recipes[name]
        if (recipe == null || !recipe.idRegex.matches(id)) {
            recorder.notLoaded(link.sourceId, SourceItemKind.DATA_API, link.ref, link.ref, reason, "no recipe $name loads $id")
            return
        }
        val render = JsonMarkdown(config.render.json())
        val run = Run(id, render)
        for (step in recipe.steps) {
            val failure = run.step(step) ?: continue
            recorder.notLoaded(link.sourceId, SourceItemKind.DATA_API, link.ref, link.ref, reason, failure)
            return
        }
        val title = run.values().title(recipe.title)
        val follows = if (followed) emptyList() else follows(recipe, run, config)
        val lines =
            mutableListOf(
                "# $title",
                "",
                "> Loaded from the data API by the collector on ${MINUTE.format(Instant.now())}: $reason",
                "",
            )
        if (link.ref.startsWith("http")) lines += listOf("Link: <${link.ref}>", "")
        run.sections.forEach { lines += it }
        if (follows.isNotEmpty()) {
            lines += listOf("## Follows", "")
            lines +=
                follows.map { (recipeName, followedId) ->
                    "- $recipeName $followedId: [${file(recipeName, followedId)}](<${file(recipeName, followedId)}>)"
                }
            lines += ""
        }
        if (run.notes.isNotEmpty()) lines += listOf("## Not loaded", "") + run.notes.map { "- $it" } + ""
        val path = folder.writeText(dir, "sources/data-api/${file(name, id)}", JsonMarkdown.cap(lines.joinToString("\n"), config.render.fileChars))
        recorder.loaded(link.sourceId, SourceItemKind.DATA_API, title, link.ref, path, reason)
        for ((recipeName, followedId) in follows) {
            val sourceId = "$PREFIX$recipeName:$followedId"
            if (recorder.known(sourceId)) continue
            load(TicketLink(recipeName, followedId, sourceId, link.where), "followed from $title", dir, recorder, config, followed = true)
        }
    }

    /** The recipes [recipe] follows, each on the id its answers hold — those whose id has a value and is one of its kind. */
    private fun follows(
        recipe: DataApiRecipe,
        run: Run,
        config: DataApiSourceConfig,
    ): List<Pair<String, String>> =
        recipe.follow.mapNotNull { follow ->
            val id = run.values().text(follow.id) ?: return@mapNotNull null
            follow.recipe.takeIf { config.recipes[it]?.idRegex?.matches(id) == true }?.let { it to id }
        }

    /** One load of a recipe: the answers kept so far, the file's sections, and its notes. */
    private inner class Run(
        private val id: String,
        private val render: JsonMarkdown,
    ) {
        val answers = mutableMapOf<String, JsonNode>()
        val sections = mutableListOf<List<String>>()
        val notes = mutableListOf<String>()

        fun values(item: JsonNode? = null) = RecipeValues(id, answers, item)

        /** Makes [step] — once, or once per item of its `each`; answers why the source fails, or null. */
        fun step(step: RecipeStep): String? {
            val each = step.each
            if (each == null) return call(step, values())
            val list = values().node(each.within)
            if (list == null || !list.isArray) {
                return skipped(step, values().title(step.title), "${each.within} is not a list")
            }
            list.take(each.max).forEach { item -> call(step, values(item))?.let { return it } }
            if (list.size() >
                each.max
            ) {
                notes += "${values().title(step.title)}: ${list.size() - each.max} more not loaded — the recipe takes ${each.max}"
            }
            return null
        }

        private fun call(
            step: RecipeStep,
            values: RecipeValues,
        ): String? {
            val title = values.title(step.title)
            val missing =
                values.missing(step.path)
                    ?: step.query.values.firstNotNullOfOrNull { values.missing(it) }
                    ?: step.body?.let { values.missingIn(it) }
            if (missing != null) return skipped(step, title, "nothing answered {$missing}")
            val path = values.text(step.path) { UriUtils.encodePathSegment(it, Charsets.UTF_8) }!!
            val query = step.query.mapValues { (_, template) -> values.text(template)!! }
            val body = step.body?.let { values.json(it)!! }
            val answer =
                try {
                    dataApi.call(step.method, path, query, body)
                } catch (e: Exception) {
                    if (step.optional) {
                        notes += "$title: ${e.message}"
                        return null
                    }
                    return "The data API refused ${step.method} $path: ${e.message}"
                }
            if (!step.optional && !JsonMarkdown.present(answer)) return "The data API has nothing at ${step.method} $path"
            if (step.each == null) step.name?.let { answers[it] = answer }
            sections += listOf("## $title", "") + listOfNotNull(step.about, step.about?.let { "" }) + render.render(answer) + ""
            return null
        }

        private fun skipped(
            step: RecipeStep,
            title: String,
            why: String,
        ): String? {
            if (!step.optional) return "$title could not be called: $why"
            notes += "$title: not called — $why"
            return null
        }
    }

    companion object {
        /** A source of the data API: `data-api:<recipe>:<id>`. */
        const val PREFIX = "data-api:"
        private val MINUTE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC)

        /** `data-api:<recipe>:<id>` → the recipe and the id. */
        fun idsOf(sourceId: String): Pair<String, String> {
            val rest = sourceId.removePrefix(PREFIX)
            return rest.substringBefore(':') to rest.substringAfter(':')
        }

        /** The file a source of [recipe] [id] is saved as, under `sources/data-api/`. */
        fun file(
            recipe: String,
            id: String,
        ): String = SnapshotFolder.safeName("$recipe-$id.md", "$recipe.md")
    }
}
