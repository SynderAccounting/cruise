package com.synder.cruise.delivery.domain

/** Dispatch/run lifecycle: a local run starts RUNNING; an external agent's waits PENDING until an agent has CLAIMED it. */
enum class ExecutionState { PENDING, CLAIMED, RUNNING, COMPLETED, FAILED, ABANDONED }
