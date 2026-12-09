package com.synder.cruise.delivery.needshuman.domain

/** How a [NeedsHumanFlag] was settled. */
enum class NeedsHumanDecision {
    /** A person let Cruise go on, with a note for the agent when they gave one. */
    CONTINUE,

    /** A person took the task over: it is closed in Cruise and goes on by hand. */
    TAKE_OVER,

    /** Cruise saw the reason go away by itself — a silent QA agent heard again. */
    CLEARED_BY_CRUISE,
}
