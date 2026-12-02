package com.synder.cruise.skills.service

import com.synder.cruise.skills.domain.SkillSourceType
import java.io.File

/** The skills of an uploaded `.zip`, [upload]: made only of an upload checked to be one ([of]). */
class ArchiveSource private constructor(
    val upload: UploadedArchive,
) : SkillSource {
    override val type: SkillSourceType = SkillSourceType.ARCHIVE

    override val defaultName: String = DEFAULT_NAME

    override fun fetch(
        fetcher: SkillFetcher,
        stage: File,
    ): FetchedCollection = fetcher.fromArchive(upload, stage)

    companion object {
        /** What an uploaded collection is called unless its installer names it. */
        const val DEFAULT_NAME = "Your own"

        /** [upload] as a source of skills; refused when it is empty, larger than an archive of skills may be, or no `.zip`. */
        fun of(upload: UploadedArchive): ArchiveSource {
            val limit = SkillFetcher.MAX_ARCHIVE_BYTES
            if (upload.size <= 0) throw SkillRefusal.noArchive()
            if (upload.size > limit) throw SkillRefusal.archiveTooLarge(SkillArchive.sizeText(limit))
            if (upload.fileName?.lowercase()?.endsWith(".zip") == false) throw SkillRefusal.notAZip()
            return ArchiveSource(upload)
        }
    }
}
