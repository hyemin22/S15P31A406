package kr.co.gscode.deployment.publish.service

import kr.co.gscode.deployment.datasource.repository.DataSourceRepository
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.member.repository.MemberRepository
import kr.co.gscode.deployment.project.repository.AppRepository
import kr.co.gscode.deployment.publish.domain.PublishRequest
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import kr.co.gscode.deployment.publish.dto.ReleaseDeployRequest
import kr.co.gscode.deployment.publish.dto.ReleaseRequestedResponse
import kr.co.gscode.deployment.publish.repository.PublishRequestRepository
import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 공개 배포를 요청(공개 심사 요청)합니다. 심사 대상은 지금 개발 pod에 떠 있는 이미지이고, 승인되면 그 pod를 운영 pod로 승격합니다
 * (docs/wiki/02-architecture/adr/0011-promote-dev-pod-on-approval.md).
 */
@Service
@Transactional(readOnly = true)
class PublishRequestService(
    private val publishRequestRepository: PublishRequestRepository,
    private val appRepository: AppRepository,
    private val memberRepository: MemberRepository,
    private val dataSourceRepository: DataSourceRepository,
) {
    /**
     * DEP-02. 소유자만 할 수 있고, 앱마다 승인 대기 요청은 하나뿐입니다(ERR-DEP-03).
     * 요청한 이미지가 지금 개발 환경에 배포된 이미지와 다르면 받지 않습니다(ERR-DEP-09). 화면을 연 뒤 다시 배포했거나, 아직 배포가 끝나지 않은 경우입니다.
     * 앱 행을 잠그고 확인하므로 같은 앱의 개발 배포 요청(DEP-01)이나 다른 공개 요청과 동시에 들어와도 규칙이 지켜집니다.
     */
    @Transactional
    fun request(
        memberId: Long,
        projectId: Long,
        request: ReleaseDeployRequest,
    ): ReleaseRequestedResponse {
        val app = appRepository.findByIdForUpdate(projectId) ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        val requester =
            memberRepository.findByIdOrNull(memberId)?.takeIf { it.isActive }
                ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
        if (app.owner.id != requester.id) throw BusinessException(ErrorCode.FORBIDDEN)
        if (publishRequestRepository.existsByAppIdAndStatus(projectId, PublishRequestStatus.PENDING)) {
            throw BusinessException(ErrorCode.DEPLOYMENT_ALREADY_IN_PROGRESS)
        }
        val imageName = checkNotNull(request.imageName).trim()
        if (app.developImageName != imageName) throw BusinessException(ErrorCode.RELEASE_VERSION_NOT_DEPLOYED)

        val dataSourceIds = request.dataSourceIds.distinct()
        val dataSources = dataSourceRepository.findAllById(dataSourceIds)
        if (dataSources.size != dataSourceIds.size) throw BusinessException(ErrorCode.DATA_SOURCE_NOT_FOUND)

        val publishRequest =
            PublishRequest(
                app = app,
                requester = requester,
                imageName = imageName,
                changeLog = checkNotNull(request.changeLog).trim(),
                dataSources = dataSources.toSet(),
            )
        val saved =
            try {
                publishRequestRepository.saveAndFlush(publishRequest)
            } catch (e: DataIntegrityViolationException) {
                throw pendingDuplicateError(e)
            }
        return ReleaseRequestedResponse.of(saved)
    }

    /** 앱 행을 잠가 먼저 막지만, 그래도 승인 대기 요청이 겹치면 DB의 부분 UNIQUE 제약 위반을 409로 바꿉니다. */
    private fun pendingDuplicateError(e: DataIntegrityViolationException): Exception {
        val constraint =
            generateSequence<Throwable>(e) { it.cause }
                .filterIsInstance<ConstraintViolationException>()
                .firstOrNull()
                ?.constraintName
        return if (constraint == "uk_publish_request_app_pending") BusinessException(ErrorCode.DEPLOYMENT_ALREADY_IN_PROGRESS) else e
    }
}
