package kr.co.gscode.deployment.thumbnail

import kr.co.gscode.deployment.accessscope.AppAccessScopeRepository
import kr.co.gscode.deployment.deploy.domain.DeploymentId
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.member.domain.MemberRole
import kr.co.gscode.deployment.member.repository.MemberRepository
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.domain.AppStatus
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.project.repository.findByIdForUpdate
import org.slf4j.LoggerFactory
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.time.Instant

/** 썸네일 이미지 응답입니다. [image]는 저장소에서 읽기 시작한 스트림이고, [version]은 브라우저 캐시 재검증(ETag)에 씁니다. */
class ThumbnailContent(
    val image: ThumbnailObject,
    val type: ThumbnailImageType,
    val version: String,
)

/** 올린 뒤 화면이 바로 쓸 썸네일 주소입니다(PROJ-01·02의 `thumbnailUrl`과 같은 값). */
data class ThumbnailResponse(
    val thumbnailUrl: String,
)

/**
 * 앱 썸네일(S15P31A406-261)을 올리고 지우고 보여 줍니다. 이미지는 가이드 버킷에, 키는 `app.thumbnail_key`에 둡니다.
 *
 * - 보기: 운영 중(OPERATING)인 앱은 로그인한 사용자 모두, 그 밖의 앱은 담당 현업자·REVIEWER·ADMIN만 봅니다. 확인용 주소를 열 수 있는
 *   사람과 같아 개발 중인 화면이 사내 전체에 보이지 않습니다. 앱 화면을 찍은 이미지라, 공개 범위 밖 사용자(S15P31A406-424)에게는 앱이 없는 것처럼
 *   ERR-PROJ-01(404)입니다.
 * - 올리기·지우기: 담당 현업자와 관리자가 합니다. 앱 행을 잠가 같은 앱에 동시에 올려도 하나씩 반영합니다.
 * - 새 이미지는 DB에 키를 쓰기 전에 올리고, 이전 이미지는 커밋한 뒤에 지웁니다. 되돌리면 새로 올린 이미지를 지웁니다. 커밋 뒤 지우기는
 *   실패해도 응답을 바꾸지 않고 로그만 남깁니다(가리키는 키가 없어 보이지 않는 파일).
 */
@Service
@Transactional(readOnly = true)
class ThumbnailService(
    private val appRepository: AppRepository,
    private val memberRepository: MemberRepository,
    private val store: ThumbnailStore,
    private val captureProperties: ThumbnailCaptureProperties,
    private val accessScopes: AppAccessScopeRepository,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** 볼 수 있는지 확인한 뒤 지금 썸네일의 버전만 돌려줍니다. 이미지는 읽지 않습니다(브라우저 캐시 재검증용). */
    fun version(
        memberId: Long,
        projectId: Long,
    ): String = visibleKey(memberId, projectId).version

    fun get(
        memberId: Long,
        projectId: Long,
    ): ThumbnailContent {
        val key = visibleKey(memberId, projectId)
        val image = store.open(key.value) ?: throw BusinessException(ErrorCode.THUMBNAIL_NOT_FOUND)
        return ThumbnailContent(image, key.type, key.version)
    }

    private fun visibleKey(
        memberId: Long,
        projectId: Long,
    ): ThumbnailKey {
        val app =
            appRepository.findByIdOrNull(projectId)?.takeUnless { it.isDisposed } ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        val member = activeMember(memberId)
        if (!accessScopes.allowed(projectId, member.id)) throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        if (app.status != AppStatus.OPERATING && app.owner.id != member.id && member.role == MemberRole.DEVELOPER) {
            throw BusinessException(ErrorCode.FORBIDDEN)
        }
        return ThumbnailKey.parse(app.thumbnailKey)?.takeIf { it.appId == projectId }
            ?: throw BusinessException(ErrorCode.THUMBNAIL_NOT_FOUND)
    }

    /** 담당 현업자·관리자가 직접 올립니다. 이전 썸네일(직접 올린 것이든 자동 촬영이든)을 바꿉니다. */
    @Transactional
    fun upload(
        memberId: Long,
        projectId: Long,
        bytes: ByteArray,
    ): ThumbnailResponse {
        val type = validate(bytes)
        val app = lockForOwnerOrAdmin(memberId, projectId)
        return ThumbnailResponse(replace(app, ThumbnailKey.create(projectId, ThumbnailSource.MANUAL, type), bytes))
    }

    /**
     * HOOK-03 자동 촬영 결과를 받습니다. 그 사이 담당 현업자·관리자가 직접 올렸으면 바꾸지 않습니다. 앱이 없거나 다른 앱의 배포 ID면 무시합니다.
     * 단, 「자동으로 찍기」(PROJ-15)로 요청한 결과([ManualCaptureRequestId])는 요청한 뒤 썸네일이 그대로라면 직접 올린 썸네일도 바꿉니다.
     * 반영했으면 true입니다. Jenkins가 같은 결과를 다시 보내도 이미지만 바뀌므로 안전합니다.
     */
    @Transactional
    fun saveCaptured(
        projectId: Long,
        requestId: String,
        bytes: ByteArray,
        now: Instant = Instant.now(),
    ): Boolean {
        val type = validate(bytes)
        val deploymentId = DeploymentId.parse(requestId)
        if (deploymentId?.projectId != projectId) {
            log.warn("배포 플랫폼이 요청하지 않은 촬영 결과입니다. projectId={} requestId={}", projectId, requestId)
            return false
        }
        val app = appRepository.findByIdForUpdate(projectId) ?: return false
        if (ThumbnailKey.parse(app.thumbnailKey)?.source == ThumbnailSource.MANUAL &&
            !ManualCaptureRequestId.matches(captureProperties.key, deploymentId, app.thumbnailKey, now)
        ) {
            log.info("직접 올린 썸네일이 있어 자동 촬영 결과를 쓰지 않습니다. projectId={} requestId={}", projectId, requestId)
            return false
        }
        replace(app, ThumbnailKey.create(projectId, ThumbnailSource.AUTO, type), bytes)
        log.info("자동 촬영한 썸네일을 등록했습니다. projectId={} requestId={}", projectId, requestId)
        return true
    }

    @Transactional
    fun delete(
        memberId: Long,
        projectId: Long,
    ) {
        discard(lockForOwnerOrAdmin(memberId, projectId))
    }

    /**
     * 앱의 썸네일 기록을 지우고 커밋한 뒤 이미지를 지웁니다. 프로젝트 삭제·이관으로 앱을 폐기할 때도 씁니다.
     * 호출하는 쪽이 앱 행을 잠근 트랜잭션 안에서 부릅니다.
     */
    @Transactional
    fun discard(app: App) {
        val previous = app.thumbnailKey ?: return
        app.thumbnailKey = null
        afterCompletion(deleteOnCommit = previous, deleteOnRollback = null)
    }

    private fun replace(
        app: App,
        key: ThumbnailKey,
        bytes: ByteArray,
    ): String {
        store.put(key.value, bytes, key.type.contentType)
        val previous = app.thumbnailKey
        app.thumbnailKey = key.value
        afterCompletion(deleteOnCommit = previous, deleteOnRollback = key.value)
        return checkNotNull(ThumbnailKey.url(checkNotNull(app.id), key.value))
    }

    private fun validate(bytes: ByteArray): ThumbnailImageType {
        if (bytes.size > MAX_BYTES) throw BusinessException(ErrorCode.THUMBNAIL_TOO_LARGE)
        return ThumbnailImageType.detect(bytes) ?: throw BusinessException(ErrorCode.THUMBNAIL_INVALID_TYPE)
    }

    private fun afterCompletion(
        deleteOnCommit: String?,
        deleteOnRollback: String?,
    ) {
        TransactionSynchronizationManager.registerSynchronization(
            object : TransactionSynchronization {
                override fun afterCompletion(status: Int) {
                    val key = if (status == TransactionSynchronization.STATUS_COMMITTED) deleteOnCommit else deleteOnRollback
                    key?.let(::deleteQuietly)
                }
            },
        )
    }

    private fun deleteQuietly(key: String) {
        try {
            store.delete(key)
        } catch (e: RuntimeException) {
            log.warn("쓰지 않는 썸네일을 지우지 못했습니다. key={}", key, e)
        }
    }

    private fun activeMember(memberId: Long) =
        memberRepository.findByIdOrNull(memberId)?.takeIf { it.isActive } ?: throw BusinessException(ErrorCode.UNAUTHORIZED)

    private fun lockForOwnerOrAdmin(
        memberId: Long,
        projectId: Long,
    ): App {
        val app = appRepository.findByIdForUpdate(projectId) ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        val member = activeMember(memberId)
        if (app.owner.id != member.id && member.role != MemberRole.ADMIN) throw BusinessException(ErrorCode.FORBIDDEN)
        return app
    }

    companion object {
        /** 썸네일 한 장의 최대 크기(2MB)입니다. 업로드 한도(spring.servlet.multipart)는 문의 첨부에 맞춰 더 크므로 컨트롤러가 먼저 확인합니다. */
        const val MAX_BYTES = 2 * 1024 * 1024
    }
}
