package kr.co.gscode.deployment.gitlab

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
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
import tools.jackson.databind.json.JsonMapper
import java.time.Duration

/**
 * GitLab REST API v4 구현입니다. 토큰은 `PRIVATE-TOKEN` 헤더로 보냅니다.
 * [restClientBuilder]는 테스트에서 MockRestServiceServer에 연결한 builder를 넣을 때만 지정합니다.
 * [pause]는 다시 시도하기 전에 기다리는 함수이며, 테스트에서 실제로 기다리지 않게 바꿀 때만 지정합니다.
 */
@Component
class RestGitLabClient(
    private val properties: GitLabProperties,
    restClientBuilder: RestClient.Builder = RestClient.builder(),
    private val pause: (Duration) -> Unit = { Thread.sleep(it.toMillis()) },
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
        description: String?,
    ): GitLabProject =
        call {
            val body =
                buildMap {
                    put("name", name)
                    put("path", path)
                    namespacePath?.let { put("namespace_path", it) }
                    description?.let { put("description", it) }
                }
            restClient
                .post()
                .uri("/projects/{id}/fork", sourceProjectId)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .exchange { _, response ->
                    when {
                        response.statusCode.is2xxSuccessful -> checkNotNull(response.bodyTo(GitLabProject::class.java))
                        response.statusCode.value() == HttpStatus.CONFLICT.value() -> {
                            val body = response.body.readAllBytes().toString(Charsets.UTF_8)
                            val taken = forkConflictFields(body)
                            log.warn(
                                "GitLab Fork 실패(HTTP 409): 이름 겹침={}, 경로 겹침={}, namespace={}, name={}, path={}, 응답={}",
                                "name" in taken,
                                "path" in taken,
                                namespacePath,
                                name,
                                path,
                                body.take(MAX_LOGGED_BODY),
                            )
                            throw BusinessException(ErrorCode.REPO_PATH_DUPLICATED)
                        }
                        else -> throw failure("저장소 Fork", response.statusCode)
                    }
                }
        }

    override fun inviteMember(
        projectPath: String,
        email: String,
        accessLevel: GitLabAccessLevel,
    ) = call {
        restClient
            .post()
            .uri("/projects/{id}/invitations", projectPath)
            .contentType(MediaType.APPLICATION_JSON)
            .body(mapOf("email" to email, "access_level" to accessLevel.value))
            .exchange { _, response ->
                if (!response.statusCode.is2xxSuccessful) throw failure("회원 초대", response.statusCode)
                // GitLab은 초대 결과를 201 본문의 status로 알려 줍니다. 이미 회원·초대했거나 더 높은 권한을 물려받았으면 오류로 오지만 그대로 둡니다.
                val result = response.bodyTo(InvitationResult::class.java)
                if (result?.status == "error" &&
                    !result.isAlreadyMember &&
                    !(result.isMemberUpdateDenied && isPersonalOwner(projectPath, email))
                ) {
                    log.error("GitLab 회원 초대 실패: {}", result.message)
                    throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
                }
            }
    }

    /** 개인 네임스페이스 Owner 본인을 더 낮은 권한으로 초대하면 GitLab이 회원 변경을 거부합니다. */
    private fun isPersonalOwner(
        projectPath: String,
        email: String,
    ): Boolean {
        val user =
            restClient.get().uri("/user").exchange { _, response ->
                if (response.statusCode.is2xxSuccessful) response.bodyTo(UserIdentity::class.java) else null
            } ?: return false
        if (user.id == null || !email.equals(user.email, ignoreCase = true)) return false
        val project =
            restClient.get().uri("/projects/{id}", projectPath).exchange { _, response ->
                if (response.statusCode.is2xxSuccessful) response.bodyTo(ProjectOwnership::class.java) else null
            } ?: return false
        return project.namespace?.kind == "user" && project.owner?.id == user.id
    }

    override fun protectBranch(
        projectPath: String,
        branch: String,
        pushLevel: GitLabAccessLevel,
    ) = call {
        // 보호 설정은 수정 API가 없어서, 지운 뒤(없으면 404) 원하는 설정으로 다시 만듭니다.
        // Fork 직후에는 GitLab이 가져오기를 마치면서 그룹 기본 보호를 따로 만듭니다. 지운 뒤 만들기 전에 그 보호가 생기면 409가 나므로,
        // 잠시 기다렸다가 다시 지우고 만듭니다. 우리 보호가 먼저 생기면 GitLab은 기본 보호를 만들지 않아 우리 설정이 남습니다.
        for (attempt in 1..PROTECT_ATTEMPTS) {
            if (attempt > 1) {
                log.warn("GitLab 브랜치 보호가 이미 있어(HTTP 409) 지우고 다시 만듭니다. path={}, branch={}, attempt={}", projectPath, branch, attempt)
                pause(PROTECT_RETRY_INTERVAL)
            }
            unprotectBranch(projectPath, branch)
            if (createProtectedBranch(projectPath, branch, pushLevel)) return@call
        }
        throw failure("브랜치 보호", HttpStatus.CONFLICT)
    }

    private fun unprotectBranch(
        projectPath: String,
        branch: String,
    ) = restClient
        .delete()
        .uri("/projects/{id}/protected_branches/{name}", projectPath, branch)
        .exchange { _, response ->
            if (!response.statusCode.is2xxSuccessful && response.statusCode.value() != HttpStatus.NOT_FOUND.value()) {
                throw failure("브랜치 보호 해제", response.statusCode)
            }
        }

    /** 보호를 만들었으면 true, 같은 이름의 보호가 이미 있어 409이면 false입니다. */
    private fun createProtectedBranch(
        projectPath: String,
        branch: String,
        pushLevel: GitLabAccessLevel,
    ): Boolean =
        restClient
            .post()
            .uri("/projects/{id}/protected_branches", projectPath)
            .contentType(MediaType.APPLICATION_JSON)
            .body(
                mapOf(
                    "name" to branch,
                    "push_access_level" to pushLevel.value,
                    "merge_access_level" to pushLevel.value,
                    "allow_force_push" to false,
                ),
            ).exchange { _, response ->
                when {
                    response.statusCode.is2xxSuccessful -> true
                    response.statusCode.value() == HttpStatus.CONFLICT.value() -> false
                    else -> throw failure("브랜치 보호", response.statusCode)
                }
            }

    override fun renameProject(
        projectPath: String,
        name: String,
    ) = call {
        restClient
            .put()
            .uri("/projects/{id}", projectPath)
            .contentType(MediaType.APPLICATION_JSON)
            .body(mapOf("name" to name))
            .exchange { _, response ->
                if (!response.statusCode.is2xxSuccessful) throw failure("저장소 이름 변경", response.statusCode)
            }
    }

    override fun deleteProject(projectPath: String) =
        call {
            restClient
                .delete()
                .uri("/projects/{id}", projectPath)
                .exchange { _, response ->
                    if (!response.statusCode.is2xxSuccessful && response.statusCode.value() != HttpStatus.NOT_FOUND.value()) {
                        throw failure("저장소 삭제", response.statusCode)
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

    override fun readFile(
        projectPath: String,
        ref: String,
        path: String,
    ): String? =
        call {
            restClient
                .get()
                .uri("/projects/{id}/repository/files/{path}/raw?ref={ref}", projectPath, path, ref)
                .exchange { _, response ->
                    when {
                        response.statusCode.is2xxSuccessful -> response.bodyTo(String::class.java).orEmpty()
                        response.statusCode.isNotAccessible() -> null
                        else -> throw failure("파일 조회", response.statusCode)
                    }
                }
        }

    override fun compareCommits(
        projectPath: String,
        from: String,
        to: String,
        fromProjectId: Long?,
    ): List<GitLabCommit>? =
        call {
            // straight=false: from과 to의 공통 조상 이후 to에만 있는 커밋입니다(git log from..to와 같음).
            val query = "from={from}&to={to}&straight=false" + if (fromProjectId != null) "&from_project_id={fromProjectId}" else ""
            val variables = listOfNotNull<Any>(projectPath, from, to, fromProjectId).toTypedArray()
            restClient
                .get()
                .uri("/projects/{id}/repository/compare?$query", *variables)
                .exchange { _, response ->
                    when {
                        response.statusCode.is2xxSuccessful -> response.bodyTo(CompareResult::class.java)?.commits.orEmpty()
                        response.statusCode.isNotAccessible() -> null
                        else -> throw failure("커밋 비교", response.statusCode)
                    }
                }
        }

    /**
     * Fork 409 응답에서 겹친 항목(`name`, `path`)을 찾습니다. GitLab은 `{"message": {"name": ["has already been taken"], ...}}`처럼
     * 항목별 사유를 주고, `{"message": ["Name has already been taken"]}`처럼 문장으로 줄 때도 있습니다. 읽지 못하면 빈 집합입니다.
     */
    internal fun forkConflictFields(body: String): Set<String> {
        val message = runCatching { JSON.readTree(body).path("message") }.getOrNull() ?: return emptySet()
        if (message.isObject) {
            return message
                .properties()
                .filter { (_, reasons) -> if (reasons.isContainer) !reasons.isEmpty else !reasons.isNull }
                .map { (field, _) -> field.substringAfterLast('.').lowercase() }
                .filter { it in CONFLICT_FIELDS }
                .toSet()
        }
        val text = if (message.isString) message.asString() else message.toString()
        return CONFLICT_FIELDS.filter { Regex("\\b$it\\b", RegexOption.IGNORE_CASE).containsMatchIn(text) }.toSet()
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

    /** 비교 API의 결과입니다. 변경 파일(diffs)은 읽지 않습니다. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    private data class CompareResult(
        val commits: List<GitLabCommit> = emptyList(),
    )

    /** 초대 API의 결과입니다. 실패하면 [message]에 이메일별 사유가 담깁니다. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    private data class InvitationResult(
        val status: String? = null,
        val message: Any? = null,
    ) {
        /**
         * 초대하지 않아도 요청한 권한 이상을 가진 경우입니다.
         * - "Already a member", "Member already invited", "User already exists in source"
         * - "Access level should be greater than or equal to Owner inherited membership from group gscode":
         *   GitLab `Member#higher_access_level_than_group`이 물려받은 권한이 요청한 권한보다 **높을 때만** 내는 사유입니다.
         */
        val isAlreadyMember: Boolean
            get() =
                message.toString().let {
                    it.contains("already", ignoreCase = true) || it.contains(INHERITED_HIGHER_ACCESS, ignoreCase = true)
                }

        val isMemberUpdateDenied: Boolean
            get() = message.toString().contains("not authorized to update member", ignoreCase = true)
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private data class UserIdentity(
        val id: Long? = null,
        val email: String? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    private data class ProjectOwnership(
        val owner: UserIdentity? = null,
        val namespace: ProjectNamespace? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    private data class ProjectNamespace(
        val kind: String? = null,
    )

    private companion object {
        const val TOKEN_HEADER = "PRIVATE-TOKEN"
        const val MAX_BRANCHES = 100
        const val MAX_LOGGED_BODY = 500

        /** Fork 409에서 구분해 로그에 남기는 항목입니다. */
        val CONFLICT_FIELDS = listOf("name", "path")
        val JSON: JsonMapper = JsonMapper.builder().build()

        /** 브랜치 보호를 만드는 최대 횟수입니다. 409가 계속되면 최대 (횟수 - 1) x 간격(4초)을 기다린 뒤 실패합니다. */
        const val PROTECT_ATTEMPTS = 5
        val PROTECT_RETRY_INTERVAL: Duration = Duration.ofSeconds(1)

        /** GitLab `Member#higher_access_level_than_group`의 사유 문구 일부입니다. */
        const val INHERITED_HIGHER_ACCESS = "inherited membership from group"
    }
}
