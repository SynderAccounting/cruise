package com.synder.cruise.delivery.execution

import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.prompts.TemplateUse
import com.synder.cruise.skills.domain.RunSkills
import java.util.UUID

/**
 * Everything a launch site declares about one agent run. It feeds the run record and
 * passes the launch arguments through, and is the payload a remote worker could claim, which is why it carries no live objects —
 * only values.
 */
data class ExecutionSpec(
    val kind: ExecutionKind,
    val taskId: UUID,
    val issueKey: String,
    /** Engine-resolution key: a phase name (RESEARCH…REVIEW, QA) or the literal "BugFix". */
    val phaseKey: String,
    val prompt: String,
    /** Subdir under repos-base-path to run in — same contract as SessionSink.workingDir. */
    val workingDir: String?,
    val repo: String? = null,
    val branch: String? = null,
    val bugFixId: UUID? = null,
    /**
     * The run takes over the session slot reserved for [taskId] when its start was accepted, rather than looking for a
     * free one now. Only the start that holds that reservation sets it.
     */
    val reserved: Boolean = false,
    /**
     * Set by a side session — a run on the task that is not its phase's own work: a PR comment round, a CI fix, the review
     * summary, a merge of the base branch, a QA rework. The status the task goes back to when the run is lost, to a restart
     * or to the idle watchdog, instead of the phase being run again in its place
     * ([com.synder.cruise.delivery.service.SideSessionRecovery]). Null for a phase's own run, which recovery resumes.
     */
    val returnStatus: PhaseStatus? = null,
    /**
     * The run may read the repository and run read-only git commands, nothing else — a QA hand-over, which answers a
     * question about the code and must not change it ([com.synder.cruise.delivery.engine.AgentEngine.buildReadOnlyCommand]).
     */
    val readOnly: Boolean = false,
    /**
     * Directories the run reads besides its working directory: a [readOnly] run's repositories it answers about, any run's
     * snapshot of its task's sources.
     */
    val readDirs: List<String> = emptyList(),
    /**
     * Which template of each key [prompt] was rendered with — `{KEY: {source, version}}`, kept with the prompt for the run
     * ([SessionPrompts]); empty for a prompt no template went into.
     */
    val promptTemplates: Map<String, TemplateUse> = emptyMap(),
    /**
     * The project's mapping [prompt] was written with, read once for the run: its skill links and sandbox are made from it
     * too ([com.synder.cruise.delivery.process.AgentRuns.open]). Null: they are read when the run opens.
     */
    val skills: RunSkills? = null,
)
