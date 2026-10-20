package kr.co.gscode.deployment.gitlab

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
 * GitLab REST API v4 구현입니다. 토큰은 `PRIVATE-TOKEN` 헤더로 보냅니다.
 * [restClientBuilder]는 테스트에서 MockRestServiceServer에 연결한 builder를 넣을 때만 지정합니다.
 */
@Component
class RestGitLabClient(
    private val properties: GitLabProperties,
    restClientBuilder: RestClient.Builder = RestClient.builder(),
) : GitLabClient {
    private val log = LoggerFactory.getLogger(javaClass)

    private val restClient: RestClient =
        restClientBuilder
            // 경로(`group/project`)를 프로젝트 ID 자리에 넣을 때 `/`까지 인코딩해야 합니다(`group%2Fproject`).
            .uriBuilderFactory(
                DefaultUriBuilderFactory("${properties.baseUrl.trimEnd('/')}/api/v4").apply {
                    encodingMode = DefaultUriBuilderFactory.EncodingMode.VALUES_ONLY
                },
            ).defaultHeader(TOKEN_HEADER, properties.token)
            .build()

    override fun findProject(path: String): GitLabProject? =
        call {
            restClient
                .get()
                .uri("/projects/{id}", path)
                .exchange { _, response ->
                    when {
                        response.statusCode.is2xxSuccessful -> response.bodyTo(GitLabProject::class.java)
                        response.statusCode.isNotAccessible() -> null
                        else -> throw failure("저장소 조회", response.statusCode)
                    }
                }
        }

    override fun forkProject(
        sourceProjectId: Long,
        name: String,
        path: String,
        namespacePath: String?,
    ): GitLabProject =
        call {
            val body =
                buildMap {
                    put("name", name)
                    put("path", path)
                    namespacePath?.let { put("namespace_path", it) }
                }
            restClient
                .post()
                .uri("/projects/{id}/fork", sourceProjectId)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .exchange { _, response ->
                    when {
                        response.statusCode.is2xxSuccessful -> checkNotNull(response.bodyTo(GitLabProject::class.java))
                        response.statusCode.value() == HttpStatus.CONFLICT.value() ->
                            throw BusinessException(ErrorCode.REPO_PATH_DUPLICATED)
                        else -> throw failure("저장소 Fork", response.statusCode)
                    }
                }
        }

    override fun listBranches(projectPath: String): List<GitLabBranch>? =
        call {
            restClient
                .get()
                .uri("/projects/{id}/repository/branches?per_page={size}", projectPath, MAX_BRANCHES)
                .exchange { _, response ->
                    when {
                        response.statusCode.is2xxSuccessful ->
                            response.bodyTo(Array<GitLabBranch>::class.java)?.toList().orEmpty()
                        response.statusCode.isNotAccessible() -> null
                        else -> throw failure("브랜치 조회", response.statusCode)
                    }
                }
        }

    override fun findCommit(
        projectPath: String,
        ref: String,
    ): GitLabCommit? =
        call {
            restClient
                .get()
                .uri("/projects/{id}/repository/commits/{ref}", projectPath, ref)
                .exchange { _, response ->
                    when {
                        response.statusCode.is2xxSuccessful -> response.bodyTo(GitLabCommit::class.java)
                        response.statusCode.isNotAccessible() -> null
                        else -> throw failure("커밋 조회", response.statusCode)
                    }
                }
        }

    /** 설정이 없거나 네트워크 오류가 나면 ERR-COMMON-07로 바꿉니다. */
    private fun <T> call(block: () -> T): T {
        if (!properties.isConfigured) {
            log.error("GitLab 연동 설정(GITLAB_BASE_URL, GITLAB_TOKEN)이 없습니다.")
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }
        return try {
            block()
        } catch (e: RestClientException) {
            log.error("GitLab 호출 실패", e)
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }
    }

    private fun failure(
        action: String,
        status: HttpStatusCode,
    ): BusinessException {
        log.error("GitLab {} 실패: HTTP {}", action, status.value())
        return BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
    }

    /** GitLab은 권한이 없는 비공개 저장소에도 404를 주므로, 403과 함께 "찾을 수 없음"으로 봅니다. */
    private fun HttpStatusCode.isNotAccessible() = value() == HttpStatus.NOT_FOUND.value() || value() == HttpStatus.FORBIDDEN.value()

    private companion object {
        const val TOKEN_HEADER = "PRIVATE-TOKEN"
        const val MAX_BRANCHES = 100
    }
}
