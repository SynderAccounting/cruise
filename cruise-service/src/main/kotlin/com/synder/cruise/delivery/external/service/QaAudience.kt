package com.synder.cruise.delivery.external.service

internal object QaAudience {
    const val PO = "PO"

    const val MENTOR = "MENTOR"
    val ALL: List<String> = listOf(PO, MENTOR)
}
