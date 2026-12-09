package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.HandoverField

/** What a QA hand-over made: the text of each field it writes, null for a field Settings has switched off. */
data class JiraHandoverTexts(
    val notes: String?,
    val migration: String?,
    /** The fields left as a person wrote them on the issue ([HandoverFieldKeeper]): their text here is Cruise's, not written. */
    val kept: Set<HandoverField> = emptySet(),
)
