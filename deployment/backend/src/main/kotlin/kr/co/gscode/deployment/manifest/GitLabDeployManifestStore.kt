package kr.co.gscode.deployment.manifest

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import kr.co.gscode.deployment.gitlab.GitLabCommit
import kr.co.gscode.deployment.gitlab.GitLabProperties
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.util.DefaultUriBuilderFactory

/**
 * 배포 정의 저장소를 GitLab REST API v4로 다룹니다. 토큰은 GitLab 연동 토큰(`GITLAB_TOKEN`)을 `PRIVATE-TOKEN` 헤더로 보냅니다.
 * 여러 파일의 변경은 Commits API의 actions로 커밋 하나에 담습니다.
 * [restClientBuilder]는 테스트에서 MockRestServiceServer에 연결한 builder를 넣을 때만 지정합니다.
 */
@Component
class GitLabDeployManifestStore(
    private val gitLab: GitLabProperties,
    private val properties: DeployManifestProperties,
    restClientBuilder: RestClient.Builder = RestClient.builder(),
) : DeployManifestStore {
    private val log = LoggerFactory.getLogger(javaClass)

    private val restClient: RestClient =
        restClientBuilder
            // 저장소 경로와 파일 경로를 ID 자리에 넣을 때 `/`까지 인코딩해야 합니다(`group%2Fproject`).
            .uriBuilderFactory(
                DefaultUriBuilderFactory("${gitLab.baseUrl.trimEnd('/')}/api/v4").apply {
                    encodingMode = DefaultUriBuilderFactory.EncodingMode.VALUES_ONLY
                },
            ).defaultHeader(TOKEN_HEADER, gitLab.token)
            .build()

    override val isEnabled: Boolean
        get() = properties.isEnabled && gitLab.isConfigured

    override fun read(path: String): String? =
        call {
            restClient
                .get()
                .uri("/projects/{id}/repository/files/{path}/raw?ref={ref}", properties.projectPath, path, properties.branch)
                .exchange { _, response ->
                    when {
                        response.statusCode.is2xxSuccessful -> response.bodyTo(String::class.java).orEmpty()
                        response.statusCode.value() == HttpStatus.NOT_FOUND.value() -> null
                        else -> throw failure("파일 조회", response.statusCode)
                    }
                }
        }

    override fun readBefore(
        path: String,
        commit: String,
    ): String? {
        val parent =
            call {
                restClient
                    .get()
                    .uri("/projects/{id}/repository/commits/{sha}", properties.projectPath, commit)
                    .exchange { _, response ->
                        if (!response.statusCode.is2xxSuccessful) throw failure("커밋 조회", response.statusCode)
                        response.bodyTo(GitLabCommit::class.java)?.parentIds?.firstOrNull()
                    }
            } ?: return null
        return call {
            restClient
                .get()
                .uri("/projects/{id}/repository/files/{path}/raw?ref={ref}", properties.projectPath, path, parent)
                .exchange { _, response ->
                    when {
                        response.statusCode.is2xxSuccessful -> response.bodyTo(String::class.java).orEmpty()
                        response.statusCode.value() == HttpStatus.NOT_FOUND.value() -> null
                        else -> throw failure("이전 파일 조회", response.statusCode)
                    }
                }
        }
    }

    override fun readAt(
        path: String,
        commit: String,
    ): String? =
        call {
            restClient
                .get()
                .uri("/projects/{id}/repository/files/{path}/raw?ref={ref}", properties.projectPath, path, commit)
                .exchange { _, response ->
                    when {
                        response.statusCode.is2xxSuccessful -> response.bodyTo(String::class.java).orEmpty()
                        response.statusCode.value() == HttpStatus.NOT_FOUND.value() -> null
                        else -> throw failure("커밋의 파일 조회", response.statusCode)
                    }
                }
        }

    override fun listFiles(directory: String): List<String> =
        call {
            restClient
                .get()
                .uri(
                    "/projects/{id}/repository/tree?path={path}&ref={ref}&recursive=true&per_page={size}",
                    properties.projectPath,
                    directory,
                    properties.branch,
                    MAX_FILES,
                ).exchange { _, response ->
                    when {
                        response.statusCode.is2xxSuccessful ->
                            response
                                .bodyTo(Array<TreeEntry>::class.java)
                                .orEmpty()
                                .filter { it.type == "blob" }
                                .map { it.path }
                        response.statusCode.value() == HttpStatus.NOT_FOUND.value() -> emptyList()
                        else -> throw failure("파일 목록 조회", response.statusCode)
                    }
                }
        }

    override fun commit(
        message: String,
        changes: List<FileChange>,
    ): ManifestCommit =
        call {
            val actions =
                changes.filterNot { it.isNoop }.map { change ->
                    buildMap {
                        put("file_path", change.path)
                        when {
                            change.content == null -> put("action", "delete")
                            change.previous == null -> put("action", "create")
                            else -> put("action", "update")
                        }
                        change.content?.let { put("content", it) }
                    }
                }
            require(actions.isNotEmpty()) { "커밋할 변경이 없습니다." }
            restClient
                .post()
                .uri("/projects/{id}/repository/commits", properties.projectPath)
                .contentType(MediaType.APPLICATION_JSON)
                .body(mapOf("branch" to properties.branch, "commit_message" to message, "actions" to actions))
                .exchange { _, response ->
                    if (!response.statusCode.is2xxSuccessful) throw failure("커밋", response.statusCode)
                    checkNotNull(response.bodyTo(GitLabCommit::class.java)).toManifestCommit()
                }
        }

    /**
     * GitLab은 경로 하나로 이력을 찾으면 이름 바뀜·복사를 따라갑니다(`git log --follow`). 새 release 파일은 이전 release 파일과 내용이 거의 같아,
     * 이력에 이전 release를 만든 커밋과 그 파일을 고친 커밋까지 붙습니다(운영에서는 하루 전 커밋이 붙어 바로 시간 초과로 판정됨).
     * 그래서 이력의 마지막 커밋이 아니라, 최근 커밋부터 이 경로를 새로 만든(새 파일이거나 다른 경로에서 이름이 바뀐) 커밋을 찾습니다(S15P31A406-372).
     */
    override fun findCreatingCommit(path: String): ManifestCommit? {
        val history =
            call {
                restClient
                    .get()
                    .uri(
                        "/projects/{id}/repository/commits?ref_name={ref}&path={path}&per_page={size}",
                        properties.projectPath,
                        properties.branch,
                        path,
                        MAX_COMMITS,
                    ).exchange { _, response ->
                        when {
                            // 최근 커밋부터 옵니다.
                            response.statusCode.is2xxSuccessful -> response.bodyTo(Array<GitLabCommit>::class.java).orEmpty().toList()
                            response.statusCode.value() == HttpStatus.NOT_FOUND.value() -> emptyList()
                            else -> throw failure("커밋 이력 조회", response.statusCode)
                        }
                    }
            }
        if (history.isEmpty()) return null
        val creating = history.firstOrNull { commit -> diff(commit.id).any { it.creates(path) } }
        if (creating == null) {
            log.warn("파일을 만든 커밋을 이력에서 찾지 못해 이력의 마지막 커밋으로 봅니다. path={} commits={}", path, history.size)
        }
        return (creating ?: history.last()).toManifestCommit()
    }

    /** 커밋이 바꾼 파일 목록입니다. */
    private fun diff(sha: String): List<DiffEntry> =
        call {
            restClient
                .get()
                .uri("/projects/{id}/repository/commits/{sha}/diff?per_page={size}", properties.projectPath, sha, MAX_FILES)
                .exchange { _, response ->
                    if (!response.statusCode.is2xxSuccessful) throw failure("커밋 변경 조회", response.statusCode)
                    response.bodyTo(Array<DiffEntry>::class.java).orEmpty().toList()
                }
        }

    override fun isAncestor(
        ancestor: String,
        descendant: String,
    ): Boolean {
        if (ancestor == descendant) return true
        return call {
            restClient
                .get()
                // refs[]를 미리 인코딩해 둡니다. 템플릿의 리터럴 부분은 인코딩하지 않습니다.
                .uri("/projects/{id}/repository/merge_base?refs%5B%5D={a}&refs%5B%5D={b}", properties.projectPath, ancestor, descendant)
                .exchange { _, response ->
                    when {
                        response.statusCode.is2xxSuccessful -> response.bodyTo(GitLabCommit::class.java)?.id == ancestor
                        // 둘 중 하나가 아직 이 저장소에 없는 커밋이면 조상이 아닙니다.
                        response.statusCode.value() == HttpStatus.NOT_FOUND.value() -> false
                        else -> throw failure("커밋 관계 조회", response.statusCode)
                    }
                }
        }
    }

    override fun findLatestCommit(path: String): ManifestCommit? =
        call {
            restClient
                .get()
                .uri(
                    "/projects/{id}/repository/commits?ref_name={ref}&path={path}&per_page=1",
                    properties.projectPath,
                    properties.branch,
                    path,
                ).retrieve()
                .body(Array<GitLabCommit>::class.java)
                ?.firstOrNull()
                ?.toManifestCommit()
        }

    /** 설정이 없거나 네트워크 오류가 나면 ERR-COMMON-07로 바꿉니다. */
    private fun <T> call(block: () -> T): T {
        if (!isEnabled) {
            log.error("배포 정의 저장소 설정(DEPLOY_REPO_URL, GITLAB_BASE_URL, GITLAB_TOKEN)이 없습니다.")
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }
        return try {
            block()
        } catch (e: RestClientException) {
            log.error("배포 정의 저장소 호출 실패", e)
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }
    }

    private fun failure(
        action: String,
        status: HttpStatusCode,
    ): BusinessException {
        log.error("배포 정의 저장소 {} 실패: HTTP {}", action, status.value())
        return BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
    }

    private fun GitLabCommit.toManifestCommit() = ManifestCommit(id, committedDate)

    @JsonIgnoreProperties(ignoreUnknown = true)
    private data class TreeEntry(
        val path: String,
        val type: String,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    private data class DiffEntry(
        @JsonProperty("old_path") val oldPath: String,
        @JsonProperty("new_path") val newPath: String,
        @JsonProperty("new_file") val newFile: Boolean = false,
        @JsonProperty("renamed_file") val renamedFile: Boolean = false,
    ) {
        /** 이 변경이 [path]에 파일을 새로 만들었는지(새 파일이거나 다른 경로에서 이름이 바뀜)입니다. */
        fun creates(path: String): Boolean = newPath == path && (newFile || (renamedFile && oldPath != path))
    }

    private companion object {
        const val TOKEN_HEADER = "PRIVATE-TOKEN"

        /** 앱 디렉터리 하나의 파일 수입니다. release는 최대 2개라 넉넉합니다. */
        const val MAX_FILES = 100

        /** release 파일은 한 번 만들고 고치지 않으므로 이력이 짧습니다. */
        const val MAX_COMMITS = 100
    }
}
