package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.engine.EngineChoice
import com.synder.cruise.skills.domain.RunSkills

/**
 * What the opener of a run's record resolved for the launch it hands to [AgentSessionManager]
 * ([com.synder.cruise.delivery.execution.LocalPhaseExecutor]): the [choice] the record is stamped with, which the launch runs
 * on instead of resolving it a second time — so the record and the session never disagree — the project's mapping its prompt
 * was written with ([skills]), which its skill links and sandbox are made from, and [onReportedModel], told once the model
 * the run's CLI reports ([com.synder.cruise.delivery.engine.AgentEngine.reportedModel]), on the session's reader thread.
 */
class SessionLaunch(
    val choice: EngineChoice,
    val skills: RunSkills? = null,
    val onReportedModel: ((String) -> Unit)? = null,
)
