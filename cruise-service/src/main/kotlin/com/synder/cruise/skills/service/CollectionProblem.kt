package com.synder.cruise.skills.service

/**
 * Why a collection's files could not be fetched or read — the clone failed, the archive is unsafe, the files are over the
 * limits, nothing was found — as one sentence the install's refusal repeats ([SkillRefusal.installFailed]).
 */
class CollectionProblem(
    override val message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)
