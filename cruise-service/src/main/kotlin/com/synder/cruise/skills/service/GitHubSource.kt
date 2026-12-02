package com.synder.cruise.skills.service

import com.synder.cruise.skills.domain.SkillSourceType
import java.io.File

/**
 * The skills of a public GitHub repository, read at its default branch's head. With [ref] — the commit a preview read — an
 * install or an update takes that commit only: it is refused once the repository has moved on since
 * ([SkillSource.movedOn]), so what is installed is what the manager looked at.
 */
class GitHubSource(
    val repository: GitHubSkillRepository,
    override val ref: String? = null,
) : SkillSource {
    override val type: SkillSourceType = SkillSourceType.GITHUB

    override val defaultName: String = repository.repo.take(SkillSource.MAX_NAME)

    override fun fetch(
        fetcher: SkillFetcher,
        stage: File,
    ): FetchedCollection = fetcher.fromGitHub(repository, stage)

    companion object {
        /** The repository at [url], at commit [ref] when given; refused when [url] is no public GitHub repository's address. */
        fun of(
            url: String,
            ref: String? = null,
        ): GitHubSource = GitHubSource(GitHubSkillRepository.parse(url) ?: throw SkillRefusal.badAddress(), ref)
    }
}
