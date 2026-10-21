package kr.co.gscode.deployment.project.dto

import kr.co.gscode.deployment.gitlab.GitLabBranch
import kr.co.gscode.deployment.gitlab.GitLabProject
import java.time.OffsetDateTime

/** 프로젝트의 저장소입니다(REPO-01). `repoUrl`은 Base URL을 뺀 GitLab 경로입니다. */
data class ProjectRepoResponse(
    val projectId: Long,
    val repoUrl: String,
    val webUrl: String,
    val httpCloneUrl: String,
    val defaultBranch: String?,
) {
    companion object {
        fun of(
            projectId: Long,
            project: GitLabProject,
        ) = ProjectRepoResponse(projectId, project.pathWithNamespace, project.webUrl, project.httpUrlToRepo, project.defaultBranch)
    }
}

/** 배포 요청 때 고를 브랜치와 그 브랜치의 최근 커밋입니다(REPO-04). */
data class BranchResponse(
    val name: String,
    val isDefault: Boolean,
    val isProtected: Boolean,
    val lastCommit: Commit,
) {
    data class Commit(
        val sha: String,
        val shortSha: String,
        val title: String,
        val authorName: String,
        val committedAt: OffsetDateTime,
    )

    companion object {
        fun of(branch: GitLabBranch) =
            BranchResponse(
                name = branch.name,
                isDefault = branch.isDefault,
                isProtected = branch.isProtected,
                lastCommit =
                    Commit(
                        sha = branch.commit.id,
                        shortSha = branch.commit.shortId,
                        title = branch.commit.title,
                        authorName = branch.commit.authorName,
                        committedAt = branch.commit.committedDate,
                    ),
            )
    }
}
