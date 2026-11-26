package com.synder.cruise.integration.dataapi

import com.fasterxml.jackson.databind.JsonNode
import com.synder.cruise.sources.DataApiSourceConfig
import java.net.URI

/** What the recipes call that the API's OpenAPI document does not have — protocol: OpenAPI's paths and methods. */
internal object DataApiSpec {
    private val PARAMETER = Regex("""\{[^{}]*}""")

    /** `GET /jobs/{}` — the method and the path, every parameter alike, of each recipe call the [spec] has no operation for. */
    fun missing(
        spec: JsonNode,
        config: DataApiSourceConfig,
    ): List<String> {
        // The document names its paths from the host or from the API address; either way they are compared under it.
        val prefix = URI(config.apiUrl).path.orEmpty().trimEnd('/')
        val operations =
            spec
                .path("paths")
                .properties()
                .flatMap { (path, item) ->
                    val relative = normalized(if (prefix.isNotEmpty() && path.startsWith("$prefix/")) path.removePrefix(prefix) else path)
                    item.properties().map { it.key.uppercase() to relative }
                }.toSet()
        val calls = config.recipes.flatMap { (name, recipe) -> recipe.steps.map { Triple(name, it.method, normalized(it.path)) } }
        return calls
            .filter { (_, method, path) -> (method to path) !in operations }
            .map { (name, method, path) -> "$method $path (recipe $name)" }
            .distinct()
    }

    private fun normalized(path: String): String = PARAMETER.replace(path, "{}")
}
