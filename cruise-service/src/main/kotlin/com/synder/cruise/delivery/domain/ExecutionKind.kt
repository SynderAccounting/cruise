package com.synder.cruise.delivery.domain

/** What kind of work an execution runs — mirrors the seven launch sites. */
enum class ExecutionKind { PHASE, BUGFIX, REVIEW_REWORK, QA_REWORK, QA_HANDOVER }
