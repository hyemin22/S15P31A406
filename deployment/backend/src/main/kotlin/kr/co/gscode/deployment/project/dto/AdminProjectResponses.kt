package kr.co.gscode.deployment.project.dto

import kr.co.gscode.deployment.gitlab.GitLabProperties
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.domain.AppCategory
import kr.co.gscode.deployment.project.domain.AppStatus
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import java.time.OffsetDateTime

/** 관리자 전체 앱 목록(PROJ-11)의 한 줄입니다. 화면은 [stage]·[devDeployed]로 대시보드와 같은 단계 배지를 그립니다. */
data class AdminProjectResponse(
    val projectId: Long,
    val name: String,
    val domain: String,
    val category: AppCategory,
    val status: AppStatus,
    val stage: AppStage,
    /** 개발 환경에 배포된 이미지가 있는지입니다. 만드는 중인 앱을 「확인용 배포 완료」로 보여 줄 때 씁니다. */
    val devDeployed: Boolean,
    val owner: ProjectDetailResponse.Owner,
    /** Base URL을 뺀 GitLab 저장소 경로와 웹 주소입니다. 저장소가 없으면 null입니다. */
    val repoUrl: String?,
    val repoWebUrl: String?,
    val createdAt: OffsetDateTime,
    val updatedAt: OffsetDateTime,
) {
    companion object {
        fun of(
            app: App,
            pendingReview: Boolean,
            gitLab: GitLabProperties,
        ) = AdminProjectResponse(
            projectId = checkNotNull(app.id),
            name = app.name,
            domain = app.domain,
            category = app.category,
            status = app.status,
            // 앱마다 승인 대기 요청은 하나뿐이고(uk_publish_request_app_pending) 새 요청은 승인 대기로 들어오므로, 승인 대기 요청이 있으면 그것이 가장 최근 요청입니다.
            stage = AppStage.of(app.status, PublishRequestStatus.PENDING.takeIf { pendingReview }),
            devDeployed = app.developImageName != null,
            owner = ProjectDetailResponse.Owner(app.owner.id, app.owner.name),
            repoUrl = app.repoUrl,
            repoWebUrl = app.repoUrl?.let(gitLab::webUrl),
            createdAt = checkNotNull(app.createdAt),
            updatedAt = checkNotNull(app.updatedAt),
        )
    }
}

/** 관리자 전체 앱 목록(PROJ-11)의 정렬입니다. */
enum class AdminProjectSort {
    /** 최근 변경순. 최근에 고친 앱이 앞입니다. */
    UPDATED,

    /** 이름순. 이름이 같으면 먼저 만든 앱이 앞입니다. */
    NAME,
}
