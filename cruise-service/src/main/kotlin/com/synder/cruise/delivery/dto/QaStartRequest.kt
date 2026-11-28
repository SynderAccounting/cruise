package com.synder.cruise.delivery.dto

/**
 * Optional body for the agent's own Start QA; omit the number to let the QA application pick. A field it does not know is
 * refused, not read past ([NamedFieldsOnly]).
 */
data class QaStartRequest(
    val testServerNumber: Int? = null,
) : NamedFieldsOnly()
