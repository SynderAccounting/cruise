package com.synder.cruise.sources

/** The placeholders of a recipe's templates: `{id}`, `{job.account.id}`, alternatives `{a.b|c.d}`, `{each.id}`. */
object RecipeTemplates {
    val PLACEHOLDER = Regex("""\{([^{}]*)}""")

    /** A name, or a name and a path into it: segments of letters, digits, `_`, `$` and `-`, joined by dots. */
    val REFERENCE = Regex("""[A-Za-z_$][A-Za-z0-9_$-]*(\.[A-Za-z0-9_$-]+)*""")

    /** Every alternative of every placeholder of [template]. */
    fun references(template: String): List<String> =
        PLACEHOLDER
            .findAll(template)
            .flatMap { match -> match.groupValues[1].split('|').map { it.trim() } }
            .toList()
}
