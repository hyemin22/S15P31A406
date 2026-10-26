package kr.co.gscode.deployment.datasource.dto

import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.Payload
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import kr.co.gscode.deployment.datasource.domain.DataSource
import kr.co.gscode.deployment.datasource.domain.DataSourcePermission
import kr.co.gscode.deployment.datasource.domain.DataSourceTarget
import kotlin.reflect.KClass

/**
 * 데이터 소스 등록(DS-02)·수정(DS-03)의 본문입니다. 수정도 모든 값을 다시 보냅니다.
 * 필수 값이 빠지면 `error.fields`로 알려 주려고 nullable로 받고 검증합니다.
 * `key`는 종류·세부 권한에 따라 필수라서([DataSource.isKeyRequired]) [KeyRequired]가 본문 전체를 보고 확인합니다.
 */
@KeyRequired
data class DataSourceRequest(
    @field:NotNull(message = REQUIRED)
    val target: DataSourceTarget?,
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
    internal companion object {
        const val REQUIRED = "필수 값입니다."
    }
}

/** 테이블명·버킷이 있어야 하는 본문에 `key`가 비었으면 `key` 필드의 오류로 알려 줍니다. 종류가 틀린 본문은 `target`의 검증에 맡깁니다. */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@Constraint(validatedBy = [KeyRequiredValidator::class])
annotation class KeyRequired(
    val message: String = DataSourceRequest.REQUIRED,
    val groups: Array<KClass<*>> = [],
    val payload: Array<KClass<out Payload>> = [],
)

class KeyRequiredValidator : ConstraintValidator<KeyRequired, DataSourceRequest> {
    override fun isValid(
        value: DataSourceRequest?,
        context: ConstraintValidatorContext,
    ): Boolean {
        val target = value?.target ?: return true
        if (!value.key.isNullOrBlank()) return true
        val permissions = value.permissions.orEmpty()
        // 공용 PostgreSQL은 세부 권한을 알아야 필수인지 정할 수 있으므로, 권한이 틀렸으면 권한 오류만 알립니다.
        if (target == DataSourceTarget.SHARED_RDBMS && (permissions.isEmpty() || null in permissions)) return true
        if (!DataSource.isKeyRequired(target, permissions.filterNotNull())) return true
        context.disableDefaultConstraintViolation()
        context
            .buildConstraintViolationWithTemplate(DataSourceRequest.REQUIRED)
            .addPropertyNode("key")
            .addConstraintViolation()
        return false
    }
}

/** 데이터 소스 목록(DS-01) 항목이자 등록·수정 결과입니다. */
data class DataSourceResponse(
    val dataSourceId: Long,
    val target: DataSourceTarget,
    /** 테이블명 또는 버킷. 앱 전용 테이블만 주는 공용 PostgreSQL은 `null`일 수 있습니다. */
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
