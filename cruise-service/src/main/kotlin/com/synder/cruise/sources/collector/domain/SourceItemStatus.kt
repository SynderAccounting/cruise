package com.synder.cruise.sources.collector.domain

/** Whether the snapshot holds the item, or only knows it wanted it. */
enum class SourceItemStatus {
    LOADED,
    NOT_LOADED,
}
