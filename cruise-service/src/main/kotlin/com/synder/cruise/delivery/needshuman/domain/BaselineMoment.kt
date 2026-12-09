package com.synder.cruise.delivery.needshuman.domain

/** When Cruise took a pull request's baseline ([PrFileBaseline]); [words] say it in the detail of a stop for its growth. */
enum class BaselineMoment(
    val words: String,
) {
    /** Implement was approved: the files of every pull request the task entered Review with. */
    IMPLEMENT_APPROVED("Implement was approved"),

    /** Cruise's first look at a pull request that was in Review already. */
    FIRST_LOOK("Cruise first looked at it in Review"),

    /** A person let Cruise go on past the pull request's growth. */
    LET_GO_ON("a person let Cruise go on"),
}
