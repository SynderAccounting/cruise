package com.synder.cruise.skills.service

/**
 * The most one collection holds, whatever it came from: on disk [maxFiles] files of [maxBytes] bytes in all, in [maxFolders]
 * folders nested [maxDepth] deep — a folder costs the disk as a file does, so it is counted too, an empty one included — and
 * [maxSkills] skills, which every read of the library lists. Each limit says in a sentence that [what] — "The repository",
 * "The archive" — is past it.
 */
data class CollectionLimits(
    val maxFiles: Int = MAX_FILES,
    val maxBytes: Long = MAX_BYTES,
    val maxFolders: Int = MAX_FOLDERS,
    val maxDepth: Int = MAX_DEPTH,
    val maxSkills: Int = MAX_SKILLS,
) {
    fun tooManyFiles(what: String) = "$what holds more than $maxFiles files: a collection holds $maxFiles at most"

    fun tooManySkills(what: String) = "$what holds more than $maxSkills skills: a collection holds $maxSkills at most"

    fun tooManyBytes(what: String) = "$what holds more than ${size()}: a collection holds ${size()} at most"

    /** Past [maxBytes] before a file of it is written: git's own copy of a repository, still being fetched. */
    fun tooLarge(what: String) = "$what is larger than ${size()}: a collection holds ${size()} at most"

    fun tooManyFolders(what: String) = "$what holds more than $maxFolders folders: a collection holds $maxFolders at most"

    fun tooDeep(what: String) = "$what nests folders more than $maxDepth deep: a collection's folders are $maxDepth deep at most"

    /** [maxBytes] as a person reads it: whole megabytes where it is some. */
    fun size(): String = SkillArchive.sizeText(maxBytes)

    companion object {
        /** The room an organization's skills take on the server at most: the files of all its collections together. */
        const val ORGANIZATION_ROOM: Long = 1024L * 1024 * 1024

        /** [bytes] as the Skills page and a refusal say them: megabytes, rounded up, or whole gigabytes. */
        fun sizeText(bytes: Long): String {
            val megabyte = 1024L * 1024
            val gigabyte = 1024 * megabyte
            return if (bytes >= gigabyte && bytes % gigabyte == 0L) "${bytes / gigabyte} GB" else "${(bytes + megabyte - 1) / megabyte} MB"
        }

        const val MAX_FILES = 20_000

        const val MAX_BYTES: Long = 200L * 1024 * 1024

        const val MAX_FOLDERS = 10_000

        const val MAX_DEPTH = 32

        const val MAX_SKILLS = 200

        /** The most collections an organization holds. */
        const val MAX_COLLECTIONS = 50
    }
}
