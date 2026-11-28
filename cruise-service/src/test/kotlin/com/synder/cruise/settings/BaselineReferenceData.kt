package com.synder.cruise.settings

/**
 * The platform settings a new installation starts with, read from the baseline's own file
 * (`db/changelog/baseline/002-reference-data.sql`): what a test of a shipped value checks is the value that ships.
 */
internal object BaselineReferenceData {
    private const val FILE = "db/changelog/baseline/002-reference-data.sql"
    private const val INSERT = "INSERT INTO public.settings (key, value, category, encrypted, description) VALUES ("

    /** Setting key → the value the baseline inserts for the platform. */
    val settings: Map<String, String> by lazy {
        val sql =
            requireNotNull(BaselineReferenceData::class.java.classLoader.getResource(FILE)) { "$FILE is not on the classpath" }
                .readText(Charsets.UTF_8)
        generateSequence(sql.indexOf(INSERT)) { at -> sql.indexOf(INSERT, at + 1).takeIf { it >= 0 } }
            .takeWhile { it >= 0 }
            .associate { at ->
                val (key, afterKey) = literal(sql, at + INSERT.length)
                val (value, _) = literal(sql, sql.indexOf(',', afterKey) + 1)
                key to value
            }
    }

    fun value(key: String): String = settings[key] ?: error("The baseline inserts no platform setting $key")

    /**
     * The string literal that starts at or after [from] — `'…'` with `''` for a quote, or `E'…'` where a backslash escapes
     * the character after it — and the position right after it.
     */
    private fun literal(
        sql: String,
        from: Int,
    ): Pair<String, Int> {
        var at = from
        while (sql[at] == ' ') at++
        val escapes = sql[at] == 'E'
        if (escapes) at++
        check(sql[at] == '\'') { "A string literal was expected at $at of $FILE" }
        at++
        val text = StringBuilder()
        while (true) {
            val c = sql[at]
            when {
                c == '\'' && sql.getOrNull(at + 1) == '\'' -> {
                    text.append('\'')
                    at += 2
                }
                c == '\'' -> return text.toString() to at + 1
                escapes && c == '\\' -> {
                    text.append(sql[at + 1])
                    at += 2
                }
                else -> {
                    text.append(c)
                    at++
                }
            }
        }
    }
}
