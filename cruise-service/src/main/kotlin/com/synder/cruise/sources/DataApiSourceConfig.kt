package com.synder.cruise.sources

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper

/**
 * Where the portal reads the organization's own data — an HTTP + JSON API of its product — and what it reads there. Off until
 * [enabled]; the token is `DATA_API_TOKEN`, sent as a bearer token.
 *
 * Nothing about the API is in the code: which links are sources of which kind ([links]), and which calls make up each —
 * in what order, which answer feeds the next — are recipes here ([recipes]), every call checked against the [allow] list
 * before it is sent. [check] is a cheap GET a connection test makes; [spec] is the OpenAPI document the recipes are
 * checked against by the same test. [name] is what the prompts call the product whose data this is — `Acme` makes its
 * sources "Acme data"; left out, they are "API data".
 */
data class DataApiSourceConfig(
    val enabled: Boolean,
    val apiUrl: String,
    val check: String,
    val spec: String?,
    val allow: PathAllowList,
    val links: List<RecipeLink>,
    val recipes: Map<String, DataApiRecipe>,
    val render: RenderLimits,
    val retry: RetryPolicy,
    val name: String? = null,
) {
    internal fun toJson(): Map<String, Any> =
        linkedMapOf<String, Any>("enabled" to enabled).apply {
            name?.let { put("name", it) }
            put("apiUrl", apiUrl)
            put("check", check)
            spec?.let { put("spec", it) }
            put("allow", allow.toJson())
            put("links", links.map { it.toJson() })
            put("recipes", recipes.mapValues { it.value.toJson() })
            put("render", render.toJson())
            put("retry", retry.toJson())
        }

    internal companion object {
        /** A recipe's name — also the kind an agent asks for and a source id's part. */
        private val RECIPE_NAME = Regex("[a-z][a-z0-9-]{0,39}")

        /** The name a step's answer is kept under, for the steps after it. */
        private val ANSWER_NAME = Regex("[A-Za-z][A-Za-z0-9_]{0,39}")

        /** The two names a template may use besides the answers: the recipe's id, and the item of an `each`. */
        private val RESERVED = setOf("id", "each")

        /** What the prompts may call the product: a short name on one line. */
        private val PRODUCT_NAME = Regex("""[\p{L}\p{N}][\p{L}\p{N} .&'-]{0,39}""")

        fun parse(
            json: String,
            mapper: ObjectMapper,
        ): DataApiSourceConfig =
            ConfigReader.read(SourceSettingKeys.DATA_API, json, mapper) {
                val allow = obj("allow") { readAllow() }
                val config =
                    DataApiSourceConfig(
                        enabled = bool("enabled"),
                        apiUrl = url("apiUrl"),
                        check = text("check"),
                        spec = optional("spec") { text(it) },
                        allow = allow,
                        links = list("links") { RecipeLink(recipe = text("recipe"), match = pattern("match")) },
                        recipes = map("recipes") { name -> obj(name) { readRecipe(allow) } },
                        render =
                            obj("render") {
                                RenderLimits(
                                    stringChars = int("stringChars", 100..100_000),
                                    listItems = int("listItems", 1..10_000),
                                    fileChars = int("fileChars", 1_000..10_000_000),
                                    labelKeys = texts("labelKeys"),
                                )
                            },
                        retry = obj("retry") { RetryPolicy.read(this) },
                        name = optional("name") { matching(it, PRODUCT_NAME, "Acme") },
                    )
                if (config.check.isNotEmpty() && !allowedPath(config.check, "GET", allow)) {
                    problem("check", "must be a path the allow list lets GET reach")
                }
                config.spec?.let {
                    if (!allowedPath(
                            it,
                            "GET",
                            allow,
                        )
                    ) {
                        problem("spec", "must be a path the allow list lets GET reach, like /spec/openapi.json")
                    }
                }
                for ((name, recipe) in config.recipes) {
                    if (!RECIPE_NAME.matches(name) || name in LinkRule.BUILT_IN) {
                        problem(
                            "recipes.$name",
                            "must be named in lowercase letters, digits and dashes, and not ${LinkRule.BUILT_IN.joinToString("/")}",
                        )
                    }
                    recipe.follow.forEachIndexed { index, follow ->
                        if (follow.recipe !in config.recipes || follow.recipe == name) {
                            problem("recipes.$name.follow[$index].recipe", "must name another recipe")
                        }
                    }
                }
                config.links.forEachIndexed { index, link ->
                    if (link.recipe !in config.recipes) problem("links[$index].recipe", "must name a recipe")
                }
                config
            }

        private fun ConfigReader.readAllow(): PathAllowList {
            val allow = PathAllowList(get = texts("GET"), post = texts("POST"))
            (allow.get + allow.post)
                .filterNot {
                    it.startsWith(
                        "/",
                    )
                }.forEach { problem("allow", "has $it, which is not a path glob like /accounts/**") }
            return allow
        }

        private fun ConfigReader.readRecipe(allow: PathAllowList): DataApiRecipe {
            val idPattern = text("id")
            if (idPattern.isNotEmpty() &&
                runCatching { Regex(idPattern) }.isFailure
            ) {
                problem("id", "must be a regular expression an id matches whole")
            }
            val known = mutableSetOf<String>()
            val steps =
                list("steps") {
                    val step = readStep()
                    checkStep(step, known, allow)
                    step.name?.let { known += it }
                    step
                }
            if (steps.isEmpty()) problem("steps", "must hold at least one call")
            val title = text("title")
            templateProblems(title, known, each = false).forEach { problem("title", it) }
            val follow = optional("follow") { list(it) { RecipeFollow(recipe = text("recipe"), id = text("id")) } }.orEmpty()
            follow.forEachIndexed { index, it -> templateProblems(it.id, known, each = false).forEach { what -> problem("follow[$index].id", what) } }
            return DataApiRecipe(title = title, id = idPattern, preload = int("preload", 0..100), steps = steps, follow = follow)
        }

        private fun ConfigReader.readStep(): RecipeStep =
            RecipeStep(
                title = text("title"),
                call = text("call"),
                about = optional("about") { text(it) },
                query = optional("query") { map(it) { key -> text(key) } }.orEmpty(),
                body = optional("body") { json(it) },
                name = optional("as") { matching(it, ANSWER_NAME, "job") },
                optional = optional("optional") { bool(it) } ?: false,
                each = optional("each") { obj(it) { RecipeEach(within = text("in"), max = int("max", 1..100)) } },
            )

        /** What is wrong with [step], given the answers [known] before it; each problem added on this step's reader. */
        private fun ConfigReader.checkStep(
            step: RecipeStep,
            known: Set<String>,
            allow: PathAllowList,
        ) {
            val each = step.each != null
            if (step.call.isNotEmpty()) {
                val method = step.method
                when {
                    method !in METHODS -> problem("call", "must be GET or POST and a path, like GET /jobs/{id}")
                    !step.path.startsWith("/") || '?' in step.path || '#' in step.path ->
                        problem("call", "must be a path without a query — the query goes in query")
                    !allowedPath(step.path, method, allow) -> problem("call", "is not on the allow list")
                }
                templateProblems(step.path, known, each).forEach { problem("call", it) }
                if (step.body != null && method != "POST") problem("body", "goes with a POST only")
            }
            step.body?.let { body -> if (!body.isContainerNode) problem("body", "must be an object or a list") }
            step.body?.let { body ->
                templates(body)
                    .flatMap { templateProblems(it, known, each, whole = RecipeTemplates.PLACEHOLDER.matches(it)) }
                    .forEach { problem("body", it) }
            }
            step.query.forEach { (key, value) -> templateProblems(value, known, each).forEach { problem("query.$key", it) } }
            templateProblems(step.title, known, each).forEach { problem("title", it) }
            step.each?.let {
                val answer = it.within.substringBefore('.')
                if (answer !in known) problem("each.in", "must name the answer of an earlier step, like job.items")
            }
            step.name?.let { if (it in known || it in RESERVED) problem("as", "must be a name no earlier step took, and not id or each") }
        }

        /** Whether [path], its placeholders standing for one segment each, is one the allow list lets [method] reach. */
        private fun allowedPath(
            path: String,
            method: String,
            allow: PathAllowList,
        ): Boolean = allow.permits(method, RecipeTemplates.PLACEHOLDER.replace(path, "x"))

        /** The strings of a body that hold a placeholder. */
        private fun templates(node: JsonNode): List<String> =
            when {
                node.isTextual -> listOf(node.asText()).filter { RecipeTemplates.PLACEHOLDER.containsMatchIn(it) }
                node.isContainerNode -> node.flatMap { templates(it) }
                else -> emptyList()
            }

        /**
         * What is wrong with the placeholders of [template]: each names the id, a path into an earlier answer, or into the
         * item of an `each`. Only a body value that is one placeholder ([whole]) may name a whole answer or item — a list or
         * an object goes into JSON, never into a path, a query or a title.
         */
        private fun templateProblems(
            template: String,
            known: Set<String>,
            each: Boolean,
            whole: Boolean = false,
        ): List<String> =
            RecipeTemplates.references(template).mapNotNull { reference ->
                val head = reference.substringBefore('.')
                when {
                    reference == "id" -> null
                    !RecipeTemplates.REFERENCE.matches(reference) -> "has {$reference}, which is not a name or a path like job.account.id"
                    head == "each" && !each -> "uses {$reference} outside a step with each"
                    head == "each" || head in known ->
                        if ('.' in reference || whole) null else "names all of {$reference}: only a value fits here, like {$reference.id}"
                    else -> "names {$reference}, which is neither the id nor a path into an earlier step's answer"
                }
            }

        private val METHODS = setOf("GET", "POST")
    }
}
