package com.synder.cruise.delivery.service

/** The sortable columns of the pipeline table. */
enum class DeliverySortKey {
    CREATED,
    ASSIGNEE,
    PHASE,
    STATUS,
    ;

    companion object {
        /** Permissive like the filters: an unknown key falls back to the default instead of failing the request. */
        fun from(raw: String?): DeliverySortKey = entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: CREATED
    }
}
