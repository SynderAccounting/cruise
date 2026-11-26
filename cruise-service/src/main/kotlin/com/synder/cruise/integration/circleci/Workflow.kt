package com.synder.cruise.integration.circleci

data class Workflow(
    val id: String,
    val name: String,
    val status: String,
    val pipelineId: String,
)
