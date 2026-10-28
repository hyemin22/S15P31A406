package kr.co.gscode.deployment.project.service

import kr.co.gscode.deployment.gitlab.GitLabAccessLevel
import kr.co.gscode.deployment.gitlab.GitLabClient
import kr.co.gscode.deployment.gitlab.GitLabProject
import kr.co.gscode.deployment.gitlab.GitLabProperties
import kr.co.gscode.deployment.gitlab.GitLabRepoPath
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.project.domain.App
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * 프로젝트의 GitLab 저장소를 플랫폼 토큰으로 만듭니다([ADR 0018](docs/wiki/02-architecture/adr/0018-platform-owned-gitlab-repository.md)).
 *
 * 1. 프로젝트 템플릿 저장소를 Fork합니다. 이름과 경로는 `<도메인>-<생성일시>`라 이관·삭제 뒤에 같은 도메인으로 만들거나
 *    같은 GitLab 그룹을 쓰는 다른 환경(로컬 E2E 등)에 같은 도메인의 저장소가 있어도 겹치지 않습니다. 설명에는 앱 이름을 적습니다.
 * 2. 담당 현업자를 회사 메일 주소로 Developer 권한에 초대합니다. 저장소 삭제·설정 변경은 플랫폼(Owner)만 할 수 있습니다.
 * 3. 기본 브랜치를 Developer도 push·merge할 수 있게 하고 force push는 막습니다.
 *
 * Fork 뒤 단계가 실패하면 만든 저장소를 지우고 ERR-COMMON-07(502)을 던지므로, 호출하는 쪽의 트랜잭션이 되돌려지면 남는 것이 없습니다.
 * 지우지 못하면(토큰에 Owner 권한이 없어 403 등) 원래 실패를 그대로 던지고, 남은 저장소 경로를 `[남은 GitLab 저장소]` 로그로 남깁니다.
 */
@Component
class RepositoryProvisioner(
    private val gitLabClient: GitLabClient,
    private val gitLab: GitLabProperties,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun provision(app: App): GitLabProject {
        val templatePath =
            GitLabRepoPath.parse(app.template.repoUrl, gitLab.host) ?: run {
                log.error("템플릿 저장소 주소가 올바르지 않습니다. templateId={}", app.template.id)
                throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
            }
        val template = gitLabClient.findProject(templatePath) ?: throw BusinessException(ErrorCode.REPO_NOT_FOUND)
        // 생성일시는 한국 시간으로 적습니다(예: oil-stock-20261021143005).
        val path = "${app.domain}-${ZonedDateTime.now(clock).withZoneSameInstant(SEOUL).format(PATH_TIMESTAMP)}"
        val fork = fork(template.id, path, app)
        try {
            gitLabClient.inviteMember(fork.pathWithNamespace, app.owner.email, GitLabAccessLevel.DEVELOPER)
            gitLabClient.protectBranch(fork.pathWithNamespace, template.defaultBranch ?: DEFAULT_BRANCH, GitLabAccessLevel.DEVELOPER)
        } catch (e: RuntimeException) {
            log.error("저장소 준비에 실패해 만든 저장소를 지웁니다. path={}", fork.pathWithNamespace)
            runCatching { gitLabClient.deleteProject(fork.pathWithNamespace) }
                .onFailure { log.error("[남은 GitLab 저장소] 만든 저장소를 지우지 못했습니다. 직접 지워 주세요. path={}", fork.pathWithNamespace, it) }
            throw e
        }
        return fork
    }

    /**
     * GitLab은 네임스페이스 안에서 이름도 유일해야 하므로 이름을 경로와 같게 만듭니다. 사람이 보는 앱 이름은 저장소 설명에 둡니다.
     * 같은 초에 같은 도메인으로 만든 저장소가 있어 겹치면(ERR-REPO-04) `-2`, `-3`을 붙여 다시 시도합니다.
     */
    private fun fork(
        templateId: Long,
        basePath: String,
        app: App,
    ): GitLabProject {
        val namespace = gitLab.forkNamespace.ifBlank { null }

        fun forkAs(path: String) = gitLabClient.forkProject(templateId, path, path, namespace, app.name)
        for (attempt in 1 until FORK_ATTEMPTS) {
            val path = if (attempt == 1) basePath else "$basePath-$attempt"
            try {
                return forkAs(path)
            } catch (e: BusinessException) {
                if (e.errorCode != ErrorCode.REPO_PATH_DUPLICATED) throw e
                log.warn("GitLab에 같은 이름이나 경로의 저장소가 있어 접미사를 붙여 다시 Fork합니다. path={}", path)
            }
        }
        return forkAs("$basePath-$FORK_ATTEMPTS")
    }

    private companion object {
        val SEOUL: ZoneId = ZoneId.of("Asia/Seoul")
        val PATH_TIMESTAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
        const val DEFAULT_BRANCH = "main"

        /** Fork 최대 횟수입니다. 이름·경로가 계속 겹치면 마지막 ERR-REPO-04를 그대로 던집니다. */
        const val FORK_ATTEMPTS = 3
    }
}
