package kr.co.gscode.deployment.gitlab

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import java.time.OffsetDateTime

/**
 * 배포 플랫폼이 쓰는 GitLab API입니다.
 * 호출에 실패하면 ERR-COMMON-07(502), Fork할 이름이나 경로가 겹치면 ERR-REPO-04(409)를 던집니다.
 */
interface GitLabClient {
    /** 경로(`group/project`)로 저장소를 찾습니다. 없거나 플랫폼 계정이 접근할 수 없으면 null입니다. */
    fun findProject(path: String): GitLabProject?

    /**
     * 저장소를 Fork합니다. [namespacePath]가 null이면 토큰 계정의 개인 네임스페이스에 만듭니다.
     * GitLab은 네임스페이스 안에서 [name]과 [path]가 모두 유일해야 합니다. [description]이 null이면 원본 설명을 그대로 씁니다.
     */
    fun forkProject(
        sourceProjectId: Long,
        name: String,
        path: String,
        namespacePath: String?,
        description: String? = null,
    ): GitLabProject

    /**
     * 이메일 주소로 저장소에 회원을 초대합니다. GitLab 계정이 있으면 바로 회원이 되고, 없으면 초대 메일이 갑니다.
     * 이미 회원이거나 초대한 주소면 그대로 둡니다.
     */
    fun inviteMember(
        projectPath: String,
        email: String,
        accessLevel: GitLabAccessLevel,
    )

    /** 브랜치를 [pushLevel] 이상이 push·merge할 수 있고 force push는 막도록 보호합니다. 이미 보호 중이면 이 설정으로 바꿉니다. */
    fun protectBranch(
        projectPath: String,
        branch: String,
        pushLevel: GitLabAccessLevel,
    )

    /** 저장소 표시 이름을 바꿉니다. 경로(주소)는 바꾸지 않습니다. */
    fun renameProject(
        projectPath: String,
        name: String,
    )

    /** 저장소를 지웁니다. 이미 없으면 그대로 둡니다. */
    fun deleteProject(projectPath: String)

    /** 브랜치와 각 브랜치의 최근 커밋입니다. 저장소가 없거나 접근할 수 없으면 null입니다. */
    fun listBranches(projectPath: String): List<GitLabBranch>?

    /** 브랜치 이름이나 커밋 SHA가 가리키는 커밋입니다. 저장소나 브랜치·커밋이 없거나 접근할 수 없으면 null입니다. */
    fun findCommit(
        projectPath: String,
        ref: String,
    ): GitLabCommit?

    /** [ref](브랜치 이름이나 커밋 SHA)의 [path] 파일 내용입니다. 저장소·커밋·파일이 없거나 접근할 수 없으면 null입니다. */
    fun readFile(
        projectPath: String,
        ref: String,
        path: String,
    ): String?

    /**
     * [to]에는 있고 [from]에는 없는 커밋입니다(두 커밋의 공통 조상 이후, GitLab compare). [fromProjectId]를 주면 [from]을 그 저장소(같은 Fork
     * 관계의 템플릿 저장소 등)에서 찾습니다. 저장소나 커밋이 없거나 접근할 수 없으면 null입니다.
     */
    fun compareCommits(
        projectPath: String,
        from: String,
        to: String,
        fromProjectId: Long? = null,
    ): List<GitLabCommit>?
}

/** GitLab 저장소 권한 단계입니다. [value]는 API의 access_level 값입니다. */
enum class GitLabAccessLevel(
    val value: Int,
) {
    DEVELOPER(30),
    MAINTAINER(40),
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
    /** 부모 커밋입니다. 둘 이상이면 머지 커밋입니다. */
    @JsonProperty("parent_ids")
    val parentIds: List<String> = emptyList(),
)
