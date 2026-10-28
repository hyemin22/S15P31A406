package kr.co.gscode.deployment.applog

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.manifest.RouteEnv
import kr.co.gscode.deployment.member.domain.MemberRole
import kr.co.gscode.deployment.member.repository.MemberRepository
import kr.co.gscode.deployment.project.domain.AppType
import kr.co.gscode.deployment.project.repository.AppRepository
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate

/**
 * LOG-01 앱 로그([ADR 0036](docs/wiki/02-architecture/adr/0036-app-logs-via-ops-internal-api.md)). 담당 현업자와 그의 AI 도구가
 * 확인용·공개 앱의 오류를 보고 고치게 합니다.
 *
 * - 담당 현업자와 관리자만 봅니다. 다른 사람 앱의 로그는 403입니다.
 * - 정적 앱(`STATIC_WEBSITE`)은 실행할 서버가 없어 ERR-LOG-01, 그 환경에 배포한 이미지가 없으면 ERR-LOG-02입니다.
 * - Loki는 운영 관리에만 연결하고, 운영 관리 내부 API(INT-06)에 묻습니다. 지금 그 환경에 배포된 이미지의 로그만 나옵니다.
 * - 받은 로그는 비밀값을 가리고 같은 오류를 묶어 돌려줍니다([AppLogDigest]).
 * - 권한·앱 확인만 트랜잭션 안에서 하고, 운영 관리를 기다리는 동안은 DB 연결을 잡지 않습니다.
 */
@Service
class AppLogService(
    private val appRepository: AppRepository,
    private val memberRepository: MemberRepository,
    private val appLogClient: AppLogClient,
    private val transactionTemplate: TransactionTemplate,
) {
    fun logs(
        memberId: Long,
        projectId: Long,
        env: RouteEnv,
        range: AppLogRange,
        level: AppLogLevelFilter,
        limit: Int,
    ): AppLogsResponse {
        val app = checkNotNull(transactionTemplate.execute { checkAccess(memberId, projectId, env) })
        val logs = appLogClient.fetch(projectId, env, range, level, limit)
        return AppLogsResponse(
            projectId = projectId,
            projectName = app.name,
            appType = app.type,
            env = env,
            imageName = logs.imageName,
            range = range.param,
            level = level,
            from = logs.from,
            to = logs.to,
            counts = AppLogLevel.entries.associateWith { logs.counts[it] ?: 0 },
            entries = AppLogDigest.entries(logs.lines),
            scannedLines = logs.lines.size,
            truncated = logs.truncated,
        )
    }

    private fun checkAccess(
        memberId: Long,
        projectId: Long,
        env: RouteEnv,
    ): AppSummary {
        val app =
            appRepository.findByIdOrNull(projectId)?.takeUnless { it.isDisposed }
                ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        val member =
            memberRepository.findByIdOrNull(memberId)?.takeIf { it.isActive }
                ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
        if (app.owner.id != member.id && member.role != MemberRole.ADMIN) throw BusinessException(ErrorCode.FORBIDDEN)
        if (app.type == AppType.STATIC_WEBSITE) throw BusinessException(ErrorCode.LOG_STATIC_APP)
        val imageName = if (env == RouteEnv.DEV) app.developImageName else app.deployImageName
        if (imageName == null) throw BusinessException(ErrorCode.LOG_ENV_NOT_DEPLOYED)
        return AppSummary(app.name, app.type)
    }

    private data class AppSummary(
        val name: String,
        val type: AppType,
    )

    companion object {
        const val MAX_LIMIT = 200
    }
}
