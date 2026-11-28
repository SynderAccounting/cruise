package com.synder.cruise.sources

import com.fasterxml.jackson.databind.ObjectMapper

/**
 * Where the portal reads log lines — CloudWatch Logs Insights — and which lines: named log sources ([logs]), each a log
 * group, the query for one id and the window to run it in, read from the data API and never from whoever asks. Off until
 * [enabled]; the keys are `CLOUDWATCH_ACCESS_KEY_ID` and `CLOUDWATCH_SECRET_ACCESS_KEY`, allowed to start, read and stop
 * queries and nothing else. Every line kept is passed through [masks] first.
 */
data class CloudWatchSourceConfig(
    val enabled: Boolean,
    val region: String,
    val logs: Map<String, LogSource>,
    val limits: LogLimits,
    val masks: List<LogMask>,
) {
    internal fun toJson(): Map<String, Any> =
        linkedMapOf(
            "enabled" to enabled,
            "region" to region,
            "logs" to logs.mapValues { it.value.toJson() },
            "limits" to limits.toJson(),
            "masks" to masks.map { it.toJson() },
        )

    internal companion object {
        private val REGION = Regex("[a-z]{2}(-[a-z]+)+-\\d+")
        private val LOG_GROUP = Regex("[A-Za-z0-9_#./-]{1,512}")
        private val LOG_NAME = Regex("[a-z][a-z0-9-]{0,39}")
        private val GROUP_REFERENCE = Regex("""\$(\d+)""")

        fun parse(
            json: String,
            mapper: ObjectMapper,
        ): CloudWatchSourceConfig =
            ConfigReader.read(SourceSettingKeys.CLOUDWATCH, json, mapper) {
                val config =
                    CloudWatchSourceConfig(
                        enabled = bool("enabled"),
                        region = matching("region", REGION, "us-west-2"),
                        logs = map("logs") { name -> obj(name) { readLog() } },
                        limits =
                            obj("limits") {
                                LogLimits(
                                    windowMinutes = int("windowMinutes", 1..1_440),
                                    lines = int("lines", 1..10_000),
                                    lineChars = int("lineChars", 100..1_000_000),
                                    fileChars = int("fileChars", 10_000..10_000_000),
                                    timeoutSeconds = int("timeoutSeconds", 5..900),
                                    perExecution = int("perExecution", 0..100),
                                )
                            },
                        masks = list("masks") { readMask() },
                    )
                config.logs.keys.filter { !LOG_NAME.matches(it) || it in LinkRule.BUILT_IN }.forEach {
                    problem("logs.$it", "must be named in lowercase letters, digits and dashes, and not ${LinkRule.BUILT_IN.joinToString("/")}")
                }
                config
            }

        private fun ConfigReader.readLog(): LogSource {
            val id = text("id")
            if (id.isNotEmpty() && runCatching { Regex(id) }.isFailure) problem("id", "must be a regular expression an id matches whole")
            val window =
                obj("window") {
                    LogWindow(
                        api = text("api"),
                        start = matching("start", RecipeTemplates.REFERENCE, "job.startedAt"),
                        end = matching("end", RecipeTemplates.REFERENCE, "job.finishedAt"),
                        padSeconds = int("padSeconds", 0..3_600),
                        openMinutes = int("openMinutes", 1..1_440),
                    )
                }
            if (window.api.isNotEmpty() && (!window.api.startsWith("/") || RecipeTemplates.references(window.api).any { it != "id" })) {
                problem("window.api", "must be a path of the data API whose only placeholder is {id}, like /jobs/{id}")
            }
            val title = text("title")
            if (RecipeTemplates.references(title).any { it != "id" }) problem("title", "may use {id} and no other placeholder")
            return LogSource(
                title = title,
                logGroup = matching("logGroup", LOG_GROUP, "app-worker"),
                id = id,
                query = template("query", setOf("id", "limit")),
                window = window,
                preload = optional("preload") { obj(it) { LogPreload(with = matching("with", LOG_NAME, "jobs"), max = int("max", 1..20)) } },
            )
        }

        private fun ConfigReader.readMask(): LogMask {
            val match = text("match")
            val regex = runCatching { Regex(match) }.getOrNull()
            if (match.isNotEmpty() && regex == null) problem("match", "must be a regular expression")
            val replace = text("replace")
            val groups = regex?.toPattern()?.matcher("")?.groupCount() ?: 0
            if (GROUP_REFERENCE.findAll(replace).any { it.groupValues[1].toInt() > groups }) {
                problem("replace", "names a group the expression does not have")
            }
            return LogMask(match, replace)
        }
    }
}
