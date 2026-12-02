package com.synder.cruise.skills.dto

/** Read a public GitHub repository's skills, installing nothing: its [url]. */
data class PreviewSkillsRequest(
    val url: String? = null,
)
