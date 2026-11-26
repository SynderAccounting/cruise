package com.synder.cruise.tenancy.repository

import java.util.UUID

/** Who was given a project, without the roles: [ProjectMemberRepository.findAccessByProjectIdIn]. */
interface ProjectAccessRef {
    val projectId: UUID
    val memberId: UUID
}
