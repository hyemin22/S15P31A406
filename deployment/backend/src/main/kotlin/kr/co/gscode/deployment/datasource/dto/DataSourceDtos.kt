package kr.co.gscode.deployment.datasource.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import kr.co.gscode.deployment.datasource.domain.DataSource
import kr.co.gscode.deployment.datasource.domain.DataSourcePermission
import kr.co.gscode.deployment.datasource.domain.DataSourceTarget

/**
 * 데이터 소스 등록(DS-02)·수정(DS-03)의 본문입니다. 수정도 모든 값을 다시 보냅니다.
 * 필수 값이 빠지면 `error.fields`로 알려 주려고 nullable로 받고 검증합니다.
 */
data class DataSourceRequest(
    @field:NotNull(message = REQUIRED)
    val target: DataSourceTarget?,
    @field:NotBlank(message = REQUIRED)
    @field:Size(max = 255, message = "255자 이하로 입력해야 합니다.")
    val key: String?,
    @field:NotEmpty(message = "세부 권한을 하나 이상 골라야 합니다.")
    val permissions: List<DataSourcePermission?>?,
    @field:NotBlank(message = REQUIRED)
    @field:Size(max = 100, message = "100자 이하로 입력해야 합니다.")
    val displayName: String?,
    @field:Size(max = 2000, message = "2000자 이하로 입력해야 합니다.")
    val description: String? = null,
) {
    private companion object {
        const val REQUIRED = "필수 값입니다."
    }
}

/** 데이터 소스 목록(DS-01) 항목이자 등록·수정 결과입니다. */
data class DataSourceResponse(
    val dataSourceId: Long,
    val target: DataSourceTarget,
    /** 테이블명 또는 버킷. API로 등록한 데이터 소스는 항상 있습니다. */
    val key: String?,
    val permissions: List<DataSourcePermission>,
    val displayName: String,
    val description: String?,
) {
    companion object {
        fun of(dataSource: DataSource) =
            DataSourceResponse(
                dataSourceId = checkNotNull(dataSource.id),
                target = dataSource.target,
                key = dataSource.key,
                permissions = dataSource.permissions,
                displayName = dataSource.displayName,
                description = dataSource.description,
            )
    }
}
