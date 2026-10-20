package kr.co.gscode.deployment.publish.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import kr.co.gscode.deployment.datasource.domain.DataSourceTarget
import kr.co.gscode.deployment.global.config.ServiceAddressProperties
import kr.co.gscode.deployment.publish.domain.PublishRequest
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import java.time.OffsetDateTime

/**
 * 공개 배포 요청(DEP-02)입니다. 공개 범위와 인증 설정은 받지 않습니다(로그인한 사내 사용자 모두, 플랫폼 JWT로 고정).
 * 필수 값이 빠지면 `error.fields`로 알려 주려고 nullable로 받고 검증합니다.
 */
data class ReleaseDeployRequest(
    /** 개발 환경에서 확인한 버전(개발 배포 이미지)입니다. 프로젝트 상세(PROJ-02)의 `developImageName`을 그대로 보냅니다. */
    @field:NotBlank(message = REQUIRED)
    @field:Size(max = 255, message = "255자 이하여야 합니다.")
    val imageName: String?,
    /** 이번 버전에서 바뀐 점입니다. 승인자가 심사할 때 읽습니다. */
    @field:NotBlank(message = REQUIRED)
    @field:Size(max = 2000, message = "2000자 이하여야 합니다.")
    val changeLog: String?,
    /** 공개 후 쓸 데이터 소스입니다. 쓰지 않으면 비워 둡니다. */
    val dataSourceIds: List<Long> = emptyList(),
) {
    private companion object {
        const val REQUIRED = "필수 값입니다."
    }
}

/** 공개 배포 요청 결과입니다. DEP-02는 202 Accepted로 이 값을 돌려주고, 요청은 승인 대기(PENDING)로 시작합니다. */
data class ReleaseRequestedResponse(
    /** 공개 배포 요청 ID입니다. 승인 API(APR-02~05)의 경로에 그대로 씁니다. */
    val publishRequestId: Long,
    val projectId: Long,
    val status: PublishRequestStatus,
    val imageName: String,
    val dataSourceIds: List<Long>,
    val requestedAt: OffsetDateTime,
) {
    companion object {
        fun of(request: PublishRequest) =
            ReleaseRequestedResponse(
                publishRequestId = checkNotNull(request.id),
                projectId = checkNotNull(request.app.id),
                status = request.status,
                imageName = request.imageName,
                dataSourceIds = request.dataSources.map { checkNotNull(it.id) }.sorted(),
                requestedAt = checkNotNull(request.createdAt),
            )
    }
}

/**
 * 공개 배포 요청 상세(DEP-14)이자 취소 결과(DEP-05)입니다.
 * `reviewer`·`reviewerComment`는 승인자가 판정하기 전이나 취소된 요청이면 null이고, `closedAt`은 판정하거나 취소하기 전이면 null입니다.
 */
data class PublishRequestResponse(
    val publishRequestId: Long,
    val projectId: Long,
    val projectName: String,
    val status: PublishRequestStatus,
    val imageName: String,
    val changeLog: String,
    val dataSources: List<DataSourceSummary>,
    val requester: MemberSummary,
    val reviewer: MemberSummary?,
    val reviewerComment: String?,
    val requestedAt: OffsetDateTime,
    val closedAt: OffsetDateTime?,
    /** 승인되면 공개될 주소입니다. */
    val serviceUrl: String,
    /** 심사 중인 개발 pod의 확인용 주소입니다. */
    val devServiceUrl: String,
) {
    data class DataSourceSummary(
        val dataSourceId: Long,
        val displayName: String,
        val target: DataSourceTarget,
    )

    data class MemberSummary(
        val memberId: Long,
        val name: String,
    )

    companion object {
        fun of(
            request: PublishRequest,
            addresses: ServiceAddressProperties,
        ) = PublishRequestResponse(
            publishRequestId = checkNotNull(request.id),
            projectId = checkNotNull(request.app.id),
            projectName = request.app.name,
            status = request.status,
            imageName = request.imageName,
            changeLog = request.changeLog,
            dataSources =
                request.dataSources
                    .map { DataSourceSummary(checkNotNull(it.id), it.displayName, it.target) }
                    .sortedBy { it.dataSourceId },
            requester = MemberSummary(request.requester.id, request.requester.name),
            reviewer = request.reviewer?.let { MemberSummary(it.id, it.name) },
            reviewerComment = request.reviewerComment,
            requestedAt = checkNotNull(request.createdAt),
            closedAt = request.closedAt,
            serviceUrl = addresses.serviceUrl(request.app.domain),
            devServiceUrl = addresses.devServiceUrl(request.app.domain),
        )
    }
}
