package com.synder.cruise.delivery.process.dto

import com.synder.cruise.delivery.process.SandboxStatus

/** A path the sandbox would show and does not, and why ([SandboxStatus.notMounted]). */
data class SandboxPathLeftOut(
    val path: String,
    val reason: String,
)
