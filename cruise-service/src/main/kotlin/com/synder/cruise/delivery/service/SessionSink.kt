package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.ClaudePauseKind
import java.util.UUID

/** Target for a session's status and log side-effects: a task phase, or another unit of work such as a QA bug fix. */
interface SessionSink {
    /** Key of the session: its concurrency slot and thread name. */
    val key: UUID

    /** Repo subdir under repos-base-path to run in; null = the repos-base-path root. */
    val workingDir: String?

    /** WebSocket channel id for live log streaming; null = no live updates (UI polls instead). */
    val wsChannelId: String?

    /** The task the session works for, if any; names a pause the watch finds ([AgentEngine.watch]). */
    val taskId: UUID? get() = null

    fun onStart()

    fun onStartFailure()

    fun appendLog(text: String)

    fun onFinish(success: Boolean)

    /**
     * The session failed after the watch recorded that Claude's credential hit its limit ([kind]; null when unsaid).
     * A task's session then waits for the subscription instead of failing ([AgentSessionManager.startSession]);
     * any other sink ends as a failed session does.
     */
    fun onLimitReached(kind: ClaudePauseKind? = null) = onFinish(false)

    /** The agent's final answer, for a sink that asked a question ([AgentEngine.resultText]). */
    fun onResultText(text: String) {}
}
