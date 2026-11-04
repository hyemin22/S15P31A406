package kr.co.gscode.deployment.appenv

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.global.error.ErrorResponse
import kr.co.gscode.deployment.manifest.DeployManifestService
import kr.co.gscode.deployment.manifest.isStatic
import kr.co.gscode.deployment.member.domain.MemberRole
import kr.co.gscode.deployment.member.repository.MemberRepository
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.project.repository.findByIdForUpdate
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import kr.co.gscode.deployment.publish.repository.PublishRequestRepository
import kr.co.gscode.deployment.rollback.RollbackGuard
import org.slf4j.LoggerFactory
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 앱 환경 변수·비밀정보(ENV-01~04, 기능 #115)입니다([ADR 0034](docs/wiki/02-architecture/adr/0034-app-env-parameter-store-external-secrets.md)).
 *
 * - 값은 [AppEnvStore](운영 Parameter Store)에만 두고, 배포 정의 저장소에는 이름과 버전만 적습니다. 앱 차트가 실행할 때 Secret으로 넣습니다.
 * - 조회는 담당 현업자와 관리자(가린 값), 쓰기는 담당 현업자만 합니다. 비밀정보 값은 한 번 저장하면 누구에게도 다시 보여 주지 않습니다.
 * - 값은 어떤 로그에도 남기지 않습니다. 누가 어떤 이름을 바꿨는지와 새 버전만 남깁니다.
 * - 정적 앱(`STATIC_WEBSITE`)은 실행할 pod가 없어 ERR-ENV-01입니다.
 * - 쓰기는 앱 행을 잠가 차례로 합니다. 저장소에 쓰고 → 배포 정의에 새 버전을 커밋하고 → 지운 이름을 저장소에서 지웁니다.
 *   중간에 실패하면 ERR-COMMON-07(502)이고, 같은 요청을 다시 보내면 같은 결과가 됩니다.
 */
@Service
class AppEnvService(
    private val appRepository: AppRepository,
    private val memberRepository: MemberRepository,
    private val store: AppEnvStore,
    private val deployManifestService: DeployManifestService,
    private val publishRequestRepository: PublishRequestRepository,
    private val rollbackGuard: RollbackGuard,
    private val cleanupGuard: kr.co.gscode.deployment.project.service.AppCleanupGuard,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** ENV-01 목록. 담당 현업자와 관리자가 봅니다. */
    @Transactional(readOnly = true)
    fun list(
        memberId: Long,
        projectId: Long,
    ): AppEnvResponse {
        val app =
            appRepository.findByIdOrNull(projectId)?.takeUnless { it.isDisposed } ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        val member = activeMember(memberId)
        if (app.owner.id != member.id && member.role != MemberRole.ADMIN) throw BusinessException(ErrorCode.FORBIDDEN)
        checkSupported(app)
        return response(app, store.list(projectId), deployManifestService.runningEnvs(app))
    }

    /** ENV-02 여러 변수를 한 번에 등록·수정·삭제합니다(포털). */
    @Transactional
    fun update(
        memberId: Long,
        projectId: Long,
        request: UpdateAppEnvRequest,
    ): AppEnvResponse {
        val app = lockForOwner(memberId, projectId)
        val changes = validate(checkNotNull(request.variables))
        val current = store.list(projectId)
        val deleted = changes.filter { it.delete == true }.mapNotNull { it.key }.filter { key -> current.any { it.key == key } }
        val upserts = changes.filterNot { it.delete == true }
        checkLimit(current.map { it.key }.toSet() - deleted.toSet() + upserts.mapNotNull { it.key })
        upserts.forEach { store.put(projectId, checkNotNull(it.key), checkNotNull(it.value), it.secret == true) }
        return apply(app, memberId, upserts.mapNotNull { it.key }, deleted)
    }

    /** ENV-03 일반 값 하나를 등록·수정합니다(MCP). 비밀정보로 보이는 이름이나 이미 비밀정보인 변수는 ERR-ENV-03입니다. */
    @Transactional
    fun setPlain(
        memberId: Long,
        projectId: Long,
        key: String,
        value: String?,
    ): AppEnvResponse {
        val app = lockForOwner(memberId, projectId)
        val problems =
            listOfNotNull(
                AppEnvRules.keyViolation(key)?.let { ErrorResponse.FieldError("key", it) },
                AppEnvRules.valueViolation(value)?.let { ErrorResponse.FieldError("value", it) },
            )
        if (problems.isNotEmpty()) throw BusinessException(ErrorCode.INVALID_REQUEST, problems)
        val current = store.list(projectId)
        if (AppEnvRules.looksSecret(key) || current.any { it.key == key && it.secret }) {
            throw BusinessException(ErrorCode.APP_ENV_SECRET_NOT_ALLOWED)
        }
        checkLimit(current.map { it.key }.toSet() + key)
        store.put(projectId, key, checkNotNull(value), secret = false)
        return apply(app, memberId, listOf(key), emptyList())
    }

    /** ENV-04 변수 하나를 지웁니다. 없는 이름이어도 성공합니다(멱등). */
    @Transactional
    fun delete(
        memberId: Long,
        projectId: Long,
        key: String,
    ): AppEnvResponse {
        val app = lockForOwner(memberId, projectId)
        val current = store.list(projectId)
        if (current.none { it.key == key }) return response(app, current, deployManifestService.runningEnvs(app))
        return apply(app, memberId, emptyList(), listOf(key))
    }

    /**
     * 저장소에 쓴 뒤의 변수로 배포 정의에 새 버전을 커밋하고, 지울 이름을 저장소에서 지웁니다.
     * 지우기를 커밋 뒤에 하므로, 커밋에 실패해도 지금 떠 있는 release의 ExternalSecret이 읽을 값이 남아 있습니다.
     */
    private fun apply(
        app: App,
        memberId: Long,
        upserted: List<String>,
        deleted: List<String>,
    ): AppEnvResponse {
        val projectId = checkNotNull(app.id)
        val variables = store.list(projectId).filter { it.key !in deleted }
        val release = AppEnvRelease.of(variables)
        val running = deployManifestService.applyEnv(app, release)
        store.delete(projectId, deleted)
        log.info(
            "앱 환경 변수를 바꿨습니다. projectId={} memberId={} upserted={} deleted={} version={} restarted={}",
            projectId,
            memberId,
            upserted.sorted(),
            deleted.sorted(),
            release?.version,
            running.sorted(),
        )
        return response(app, variables, running)
    }

    private fun validate(changes: List<AppEnvChange>): List<AppEnvChange> {
        val problems = mutableListOf<ErrorResponse.FieldError>()
        changes.forEachIndexed { index, change ->
            val field = "variables[$index]"
            AppEnvRules.keyViolation(change.key)?.let { problems += ErrorResponse.FieldError("$field.key", it) }
            if (change.delete !=
                true
            ) {
                AppEnvRules.valueViolation(change.value)?.let { problems += ErrorResponse.FieldError("$field.value", it) }
            }
        }
        changes
            .mapNotNull { it.key }
            .groupingBy { it }
            .eachCount()
            .filterValues { it > 1 }
            .keys
            .forEach { key -> problems += ErrorResponse.FieldError("variables", "같은 이름($key)을 한 번만 보내 주세요.") }
        if (problems.isNotEmpty()) throw BusinessException(ErrorCode.INVALID_REQUEST, problems)
        return changes
    }

    private fun checkLimit(keys: Set<String>) {
        if (keys.size > AppEnvRules.MAX_VARIABLES) throw BusinessException(ErrorCode.APP_ENV_LIMIT_EXCEEDED)
    }

    /**
     * 폐기되지 않은 앱 행을 잠그고 담당 현업자인지 확인합니다. 관리자도 값을 바꾸지 않습니다(ADR 0034).
     * 앱 DB 공개 승인 전환 중이면 release 커밋이 겹치므로 ERR-ADB-12, 롤백 중이면 띄우는 release에 적은 값과 어긋나므로 ERR-DEP-17입니다(ADR 0035).
     */
    private fun lockForOwner(
        memberId: Long,
        projectId: Long,
    ): App {
        val app = appRepository.findByIdForUpdate(projectId) ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        if (app.owner.id != activeMember(memberId).id) throw BusinessException(ErrorCode.FORBIDDEN)
        checkSupported(app)
        cleanupGuard.requireNoRunningOperation(app)
        if (publishRequestRepository.existsByAppIdAndStatus(projectId, PublishRequestStatus.PROMOTING)) {
            throw BusinessException(ErrorCode.APP_DB_PROMOTION_IN_PROGRESS)
        }
        rollbackGuard.requireNotRollingBack(projectId)
        return app
    }

    private fun activeMember(memberId: Long) =
        memberRepository.findByIdOrNull(memberId)?.takeIf { it.isActive } ?: throw BusinessException(ErrorCode.UNAUTHORIZED)

    private fun checkSupported(app: App) {
        if (app.type.isStatic) throw BusinessException(ErrorCode.APP_ENV_STATIC_APP)
        if (!store.isEnabled) throw BusinessException(ErrorCode.APP_ENV_STORE_DISABLED)
    }

    private fun response(
        app: App,
        variables: List<StoredAppEnv>,
        running: Set<kr.co.gscode.deployment.manifest.RouteEnv>,
    ) = AppEnvResponse(
        checkNotNull(app.id),
        variables.sortedBy { it.key }.map(AppEnvVariableResponse::of),
        running.sorted(),
    )
}
