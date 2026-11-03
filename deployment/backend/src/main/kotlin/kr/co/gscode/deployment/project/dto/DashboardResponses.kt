package kr.co.gscode.deployment.project.dto

import kr.co.gscode.deployment.global.config.ServiceAddressProperties
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.domain.AppCategory
import kr.co.gscode.deployment.project.domain.AppStatus
import kr.co.gscode.deployment.project.domain.AppType
import kr.co.gscode.deployment.publish.domain.PublishRequest
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import java.time.OffsetDateTime

/** 내 대시보드(PROJ-08)입니다. 폐기되지 않은 내 앱과 진행 단계별 개수를 담습니다. */
data class DashboardResponse(
    val summary: Summary,
    val projects: List<DashboardProject>,
) {
    /**
     * 진행 단계([AppStage])별 앱 수입니다. 앱마다 단계가 하나뿐이라 네 값의 합이 [total]과 같습니다.
     * [projectLimit]은 내가 담당할 수 있는 폐기되지 않은 앱의 최대 개수로, [total]이 이만큼이면 새 앱을 만들 수 없습니다.
     */
    data class Summary(
        val total: Int,
        val projectLimit: Int,
        val developing: Int,
        val pendingReview: Int,
        val operating: Int,
        val stopped: Int,
    )

    companion object {
        fun of(
            projects: List<DashboardProject>,
            projectLimit: Int,
        ): DashboardResponse {
            val counts = projects.groupingBy { it.stage }.eachCount()
            return DashboardResponse(
                summary =
                    Summary(
                        total = projects.size,
                        projectLimit = projectLimit,
                        developing = counts[AppStage.DEVELOPING] ?: 0,
                        pendingReview = counts[AppStage.PENDING_REVIEW] ?: 0,
                        operating = counts[AppStage.OPERATING] ?: 0,
                        stopped = counts[AppStage.STOPPED] ?: 0,
                    ),
                projects = projects,
            )
        }
    }
}

/**
 * 대시보드의 앱 한 개입니다. 화면은 [stage]로 상태 배지를, [repoUrl]·[devDeployed]·[latestPublishRequest]로 다음 할 일을,
 * [latestDevDeployment]로 확인용 배포 진행 표시를 정합니다.
 */
data class DashboardProject(
    val projectId: Long,
    val name: String,
    val domain: String,
    /** 배포 방식. 화면은 이것으로 앱을 대시보드(화면만 있는 앱)나 웹앱(서버가 있는 앱)으로 부릅니다. */
    val type: AppType,
    val category: AppCategory,
    val status: AppStatus,
    val stage: AppStage,
    /** 연결한 GitLab 저장소. 연결하기 전에는 null입니다. */
    val repoUrl: String?,
    /** 개발 환경에 배포된 이미지가 있는지입니다. 있어야 공개 배포를 요청할 수 있습니다. */
    val devDeployed: Boolean,
    val serviceUrl: String,
    val devServiceUrl: String,
    /** 가장 최근 공개 배포 요청. 요청한 적이 없으면 null입니다. */
    val latestPublishRequest: LatestPublishRequest?,
    /** 최근 확인용 배포입니다. 요청한 적이 없으면 null입니다. 화면은 빌드 중·반영 중인 앱이 있는 동안 다시 읽습니다. */
    val latestDevDeployment: LatestDevDeployment?,
    val createdAt: OffsetDateTime,
    val updatedAt: OffsetDateTime,
) {
    data class LatestPublishRequest(
        val publishRequestId: Long,
        val status: PublishRequestStatus,
        val createdAt: OffsetDateTime,
        val closedAt: OffsetDateTime?,
    )

    companion object {
        fun of(
            app: App,
            latest: PublishRequest?,
            addresses: ServiceAddressProperties,
        ) = DashboardProject(
            projectId = checkNotNull(app.id),
            name = app.name,
            domain = app.domain,
            type = app.type,
            category = app.category,
            status = app.status,
            stage = AppStage.of(app.status, latest?.status),
            repoUrl = app.repoUrl,
            devDeployed = app.developImageName != null,
            serviceUrl = addresses.serviceUrl(app.domain),
            devServiceUrl = addresses.devServiceUrl(app.domain),
            latestPublishRequest =
                latest?.let { LatestPublishRequest(checkNotNull(it.id), it.status, checkNotNull(it.createdAt), it.closedAt) },
            latestDevDeployment = LatestDevDeployment.of(app),
            createdAt = checkNotNull(app.createdAt),
            updatedAt = checkNotNull(app.updatedAt),
        )
    }
}

/**
 * 화면에 보이는 앱의 진행 단계입니다(화면 기획의 앱 상태 배지).
 * 앱 상태([AppStatus])에 승인 대기 중인 공개 배포 요청을 더해 정합니다. 운영 중인 앱도 업데이트를 요청하면 승인 대기입니다.
 */
enum class AppStage {
    DEVELOPING,
    PENDING_REVIEW,
    OPERATING,
    STOPPED,
    ;

    companion object {
        fun of(
            status: AppStatus,
            latestRequestStatus: PublishRequestStatus?,
        ): AppStage =
            when {
                status == AppStatus.STOPPED || status == AppStatus.ARCHIVED -> STOPPED
                latestRequestStatus in PublishRequestStatus.IN_REVIEW -> PENDING_REVIEW
                status == AppStatus.OPERATING -> OPERATING
                else -> DEVELOPING
            }
    }
}
