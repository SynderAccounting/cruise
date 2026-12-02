package com.synder.cruise.skills.service

import java.nio.file.Path

/** A plugin marketplace's repository copied into a staging directory ([dir]) at [commit], and what its list holds. */
data class MarketplaceRead(
    val dir: Path,
    val commit: String,
    val marketplace: Marketplace,
)
