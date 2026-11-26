package com.synder.cruise.integration.figma

import com.fasterxml.jackson.databind.JsonNode

data class FigmaNode(
    val id: String,
    val tree: JsonNode,
)
