package com.synder.cruise.skills.service

import com.synder.cruise.skills.domain.RunSkills
import com.synder.cruise.tenancy.Tenant

/** The skills a project's sessions get from its organization's library: those its phases are given. */
fun interface MappedSkills {
    /** [tenant]'s mapping, read once for a run: every phase's skills with their state as its sessions can use them. */
    fun forRun(tenant: Tenant): RunSkills
}
