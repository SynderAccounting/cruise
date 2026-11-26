package com.synder.cruise.delivery.service

/** A start refused because a delete or full rework is tearing down the worktrees it would prepare ([PhaseStarts.closing]). */
class TaskBeingTornDown(
    issueKey: String,
) : StartRefusedForNow("A delete or a full rework of $issueKey is under way; try again once it is done.")
