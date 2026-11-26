package com.synder.cruise.delivery.service

/**
 * A delete or full rework refused because the start it cancelled is still in its git work, which prepares the worktree
 * they tear down. A 409; the start stays cancelled, so trying again a little later succeeds.
 */
class StillPreparingAStart(
    issueKey: String,
) : IllegalStateException("$issueKey is still preparing a start; try again in a minute.")
