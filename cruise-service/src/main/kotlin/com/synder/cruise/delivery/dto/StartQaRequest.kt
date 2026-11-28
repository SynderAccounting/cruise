package com.synder.cruise.delivery.dto

/** Body of POST /{id}/qa/start. A field it does not know is refused, not read past ([NamedFieldsOnly]). */
data class StartQaRequest(
    val mode: String, // MANUAL | AUTO
    val testServerNumber: Int? = null,
) : NamedFieldsOnly()
