package com.synder.cruise.skills.service

import org.springframework.http.HttpStatus

/**
 * Why a request about skills was refused — who may not, what is wrong with it, what it conflicts with, or why the files
 * could not be installed — with the reason's [code] for the pages and a sentence they show as it is. Answered in the coded
 * refusal shape, `{message, code}`, by the skills controllers.
 */
class SkillRefusal(
    val status: HttpStatus,
    val code: String,
    override val message: String,
) : RuntimeException(message) {
    companion object {
        const val NO_ORGANIZATION = "NO_ORGANIZATION"
        const val NO_PROJECT = "NO_PROJECT"
        const val NOT_MANAGER = "NOT_MANAGER"
        const val NOT_PROJECT_EDITOR = "NOT_PROJECT_EDITOR"
        const val BAD_ADDRESS = "BAD_ADDRESS"
        const val BAD_NAME = "BAD_NAME"
        const val NAME_TAKEN = "NAME_TAKEN"
        const val NOT_FOUND = "NOT_FOUND"
        const val BUSY = "BUSY"
        const val NO_ARCHIVE = "NO_ARCHIVE"
        const val NOT_A_ZIP = "NOT_A_ZIP"
        const val ARCHIVE_TOO_LARGE = "ARCHIVE_TOO_LARGE"
        const val NO_SOURCE = "NO_SOURCE"
        const val FROM_GITHUB = "FROM_GITHUB"
        const val INSTALL_FAILED = "INSTALL_FAILED"
        const val READ_FAILED = "READ_FAILED"
        const val SOURCE_CHANGED = "SOURCE_CHANGED"
        const val UPDATE_FAILED = "UPDATE_FAILED"
        const val BAD_MAPPING = "BAD_MAPPING"
        const val UNKNOWN_SKILL = "UNKNOWN_SKILL"
        const val SKILL_NOT_READY = "SKILL_NOT_READY"
        const val SKILLS_CHANGED = "SKILLS_CHANGED"
        const val UNKNOWN_PROJECT = "UNKNOWN_PROJECT"
        const val NOT_FOR_PROJECT = "NOT_FOR_PROJECT"
        const val BAD_MARK = "BAD_MARK"
        const val NO_REF = "NO_REF"
        const val BAD_PLUGIN = "BAD_PLUGIN"
        const val CLAUDE_NOT_SET_UP = "CLAUDE_NOT_SET_UP"

        fun noOrganization() = SkillRefusal(HttpStatus.FORBIDDEN, NO_ORGANIZATION, "Open an organization first: skills are an organization's")

        fun noProject() = SkillRefusal(HttpStatus.FORBIDDEN, NO_PROJECT, "Open a project first: its phases are the project's")

        fun notManager() =
            SkillRefusal(HttpStatus.FORBIDDEN, NOT_MANAGER, "Only the organization's managers see, install, update and remove its skills")

        fun notProjectEditor() =
            SkillRefusal(
                HttpStatus.FORBIDDEN,
                NOT_PROJECT_EDITOR,
                "Only the project's Leads and Project Managers, and the organization's managers, change the skills of its phases",
            )

        fun badAddress() =
            SkillRefusal(
                HttpStatus.BAD_REQUEST,
                BAD_ADDRESS,
                "Skills are installed from a public GitHub repository's address, https://github.com/<owner>/<repository>",
            )

        fun badName() = SkillRefusal(HttpStatus.BAD_REQUEST, BAD_NAME, "A collection's name is 1 to 80 characters, with no line breaks or tabs")

        fun nameTaken(name: String) =
            SkillRefusal(
                HttpStatus.CONFLICT,
                NAME_TAKEN,
                "The organization has a collection called $name already: give this one another name, or update that one",
            )

        fun notFound(id: Any) = SkillRefusal(HttpStatus.NOT_FOUND, NOT_FOUND, "The organization has no collection of skills $id")

        fun busy() =
            SkillRefusal(
                HttpStatus.CONFLICT,
                BUSY,
                "Another install, update or removal of the organization's skills is under way: try again once it is done",
            )

        fun checkUnderWay() =
            SkillRefusal(
                HttpStatus.CONFLICT,
                BUSY,
                "A check for updates of the organization's skills is under way: check again once it is done",
            )

        fun noArchive() = SkillRefusal(HttpStatus.BAD_REQUEST, NO_ARCHIVE, "Choose a .zip archive of skills to upload")

        fun notAZip() = SkillRefusal(HttpStatus.BAD_REQUEST, NOT_A_ZIP, "Skills are uploaded as a .zip archive")

        fun archiveTooLarge(limit: String) = SkillRefusal(HttpStatus.CONTENT_TOO_LARGE, ARCHIVE_TOO_LARGE, "An archive of skills is $limit at most")

        fun noSource(name: String) =
            SkillRefusal(
                HttpStatus.CONFLICT,
                NO_SOURCE,
                "$name was uploaded as an archive, so there is nothing to fetch again: upload the fixed archive to update it",
            )

        fun fromGitHub(name: String) =
            SkillRefusal(
                HttpStatus.BAD_REQUEST,
                FROM_GITHUB,
                "$name is fetched again from its GitHub repository: update it with no file",
            )

        fun installFailed(reason: String) = SkillRefusal(HttpStatus.UNPROCESSABLE_CONTENT, INSTALL_FAILED, "Nothing was installed. $reason")

        fun readFailed(reason: String) = SkillRefusal(HttpStatus.UNPROCESSABLE_CONTENT, READ_FAILED, "The skills could not be read. $reason")

        fun sourceChanged(address: String) =
            SkillRefusal(
                HttpStatus.CONFLICT,
                SOURCE_CHANGED,
                "Nothing was installed: $address has a newer commit than the one read. Read it again to see what it holds now",
            )

        fun updateFailed(reason: String) = SkillRefusal(HttpStatus.UNPROCESSABLE_CONTENT, UPDATE_FAILED, "The collection stays as it was. $reason")

        fun badMapping(why: String) = SkillRefusal(HttpStatus.BAD_REQUEST, BAD_MAPPING, why)

        fun unknownSkill(id: Any) = SkillRefusal(HttpStatus.BAD_REQUEST, UNKNOWN_SKILL, "The organization has no skill $id")

        fun skillNotReady(name: String) =
            SkillRefusal(
                HttpStatus.CONFLICT,
                SKILL_NOT_READY,
                "$name is not installed, so no phase can be given it: the organization's Skills page says why",
            )

        fun unknownProject(id: Any) = SkillRefusal(HttpStatus.BAD_REQUEST, UNKNOWN_PROJECT, "The organization has no live project $id")

        fun notForProject(
            skill: String,
            collection: String,
        ) = SkillRefusal(
            HttpStatus.CONFLICT,
            NOT_FOR_PROJECT,
            "$skill is of $collection, which is not for this project: the organization's managers choose the projects a collection is for",
        )

        fun skillsChanged() =
            SkillRefusal(
                HttpStatus.CONFLICT,
                SKILLS_CHANGED,
                "The organization's skills changed while this was saved: the page shows them as they are now, so save again",
            )

        fun badMark(why: String) = SkillRefusal(HttpStatus.BAD_REQUEST, BAD_MARK, why)

        fun noRef(name: String) =
            SkillRefusal(
                HttpStatus.BAD_REQUEST,
                NO_REF,
                "An update of $name installs the commit its preview read: preview the update, then update to that commit",
            )

        fun badPlugin() =
            SkillRefusal(
                HttpStatus.BAD_REQUEST,
                BAD_PLUGIN,
                "Choose a plugin the marketplace lists, by its name: 1 to 120 characters, no line breaks",
            )

        fun claudeNotSetUp(problem: String) = SkillRefusal(HttpStatus.CONFLICT, CLAUDE_NOT_SET_UP, problem)

        fun updateSourceChanged(address: String) =
            SkillRefusal(
                HttpStatus.CONFLICT,
                SOURCE_CHANGED,
                "The collection stays as it was: $address has a newer commit than the one read. Preview the update again to see what it brings now",
            )
    }
}
