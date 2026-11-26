package com.synder.cruise.delivery.service

/** A delete or full rework refused because a start cancelled before (Stop, idle watchdog) still has its worker in the git work. A 409. */
class CancelledStartWindingDown(
    issueKey: String,
) : IllegalStateException("A cancelled start of $issueKey is still winding down; try again in a minute.")
