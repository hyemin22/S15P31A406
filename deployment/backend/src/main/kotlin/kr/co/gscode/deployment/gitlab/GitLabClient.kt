package kr.co.gscode.deployment.gitlab

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import java.time.OffsetDateTime

/**
 * 배포 플랫폼이 쓰는 GitLab API입니다.
 * 호출에 실패하면 ERR-COMMON-07(502), Fork 경로가 겹치면 ERR-REPO-04(409)를 던집니다.
 */
interface GitLabClient {
    /** 경로(`group/project`)로 저장소를 찾습니다. 없거나 플랫폼 계정이 접근할 수 없으면 null입니다. */
    fun findProject(path: String): GitLabProject?

    /** 저장소를 Fork합니다. [namespacePath]가 null이면 토큰 계정의 개인 네임스페이스에 만듭니다. */
    fun forkProject(
        sourceProjectId: Long,
        name: String,
        path: String,
        namespacePath: String?,
    ): GitLabProject

    /** 브랜치와 각 브랜치의 최근 커밋입니다. 저장소가 없거나 접근할 수 없으면 null입니다. */
    fun listBranches(projectPath: String): List<GitLabBranch>?

    /** 브랜치 이름이나 커밋 SHA가 가리키는 커밋입니다. 저장소나 브랜치·커밋이 없거나 접근할 수 없으면 null입니다. */
    fun findCommit(
        projectPath: String,
        ref: String,
    ): GitLabCommit?
}

@JsonIgnoreProperties(ignoreUnknown = true)
data class GitLabProject(
    val id: Long,
    @JsonProperty("path_with_namespace")
    val pathWithNamespace: String,
    @JsonProperty("default_branch")
    val defaultBranch: String?,
    @JsonProperty("web_url")
    val webUrl: String,
    @JsonProperty("http_url_to_repo")
    val httpUrlToRepo: String,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class GitLabBranch(
    val name: String,
    @JsonProperty("default")
    val isDefault: Boolean,
    @JsonProperty("protected")
    val isProtected: Boolean,
    val commit: GitLabCommit,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class GitLabCommit(
    val id: String,
    @JsonProperty("short_id")
    val shortId: String,
    val title: String,
    @JsonProperty("author_name")
    val authorName: String,
    @JsonProperty("committed_date")
    val committedDate: OffsetDateTime,
)
