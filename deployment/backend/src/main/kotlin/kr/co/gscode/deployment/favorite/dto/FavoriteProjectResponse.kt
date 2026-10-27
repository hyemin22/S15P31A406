package kr.co.gscode.deployment.favorite.dto

import io.swagger.v3.oas.annotations.media.Schema
import kr.co.gscode.deployment.favorite.repository.FavoriteRow
import kr.co.gscode.deployment.global.config.ServiceAddressProperties
import kr.co.gscode.deployment.project.domain.AppCategory
import java.time.OffsetDateTime

/** 즐겨찾기 목록(FAV-01)의 한 줄입니다. 배포 포털 사이드바와 「즐겨찾기 전체 보기」 창이 이 값으로 앱 보기 링크를 만듭니다. */
data class FavoriteProjectResponse(
    val projectId: Long,
    val name: String,
    val domain: String,
    val category: AppCategory,
    val serviceUrl: String,
    @field:Schema(description = "운영 환경의 최근 30일(오늘 포함, KST) 일별 접속 수입니다. 같은 사람이 하루에 여러 번 열어도 1번으로 셉니다.")
    val viewCount: Long,
    @field:Schema(description = "즐겨찾기한 일시입니다.")
    val favoritedAt: OffsetDateTime,
) {
    companion object {
        fun of(
            row: FavoriteRow,
            addresses: ServiceAddressProperties,
        ) = FavoriteProjectResponse(
            projectId = row.appId,
            name = row.name,
            domain = row.domain,
            category = AppCategory.valueOf(row.category),
            serviceUrl = addresses.serviceUrl(row.domain),
            viewCount = row.viewCount,
            favoritedAt = row.favoritedAt,
        )
    }
}
