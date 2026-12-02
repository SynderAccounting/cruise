package com.synder.cruise.skills.controller

import com.synder.cruise.security.Caller
import com.synder.cruise.skills.domain.CollectionAccess
import com.synder.cruise.skills.service.SkillRefusal
import com.synder.cruise.skills.service.UploadedArchive
import com.synder.cruise.tenancy.TenantContext
import java.util.UUID
import org.springframework.web.multipart.MultipartFile

/** How much of an address, a file name or a refused value an audit note or a refusal of the Skills page repeats. */
internal const val SHOWN = 200

/** The form part an archive of skills is uploaded in. */
internal const val FILE = "file"

/**
 * The request's organization, when the caller manages its skills: its MANAGERs only, as for every page of the organization
 * — a platform admin who is a plain member of it is no manager of it. The tenant names the organization, never the client.
 */
internal fun requireSkillsManager(): UUID {
    val orgId = TenantContext.get()?.takeUnless { it.isPlatform }?.orgId ?: throw SkillRefusal.noOrganization()
    if (!Caller.isManager()) throw SkillRefusal.notManager()
    return orgId
}

/** [file] as an archive of skills; refused when none was uploaded. */
internal fun uploadOf(file: MultipartFile?): UploadedArchive {
    if (file == null || file.isEmpty) throw SkillRefusal.noArchive()
    return UploadedArchive(file.originalFilename, file.size) { file.inputStream }
}

/**
 * The projects a request names a collection for: all of the organization's unless [allProjects] is false, then [projectIds]
 * — a null among them is none.
 */
internal fun accessOf(
    allProjects: Boolean?,
    projectIds: List<String?>?,
): CollectionAccess {
    if (allProjects != false) return CollectionAccess.ALL_PROJECTS
    val ids =
        projectIds.orEmpty().filterNotNull().map {
            runCatching { UUID.fromString(it.trim()) }.getOrNull()
                ?: throw SkillRefusal.unknownProject(it.take(SHOWN))
        }
    return CollectionAccess(allProjects = false, projectIds = ids.toSet())
}

/** An upload form's project ids: one part of them, comma-separated, or a part each; an empty one is none. */
internal fun formIdsOf(parts: Array<String>?): List<String> =
    parts
        .orEmpty()
        .flatMap { it.split(',') }
        .map { it.trim() }
        .filter { it.isNotEmpty() }
