package kr.co.gscode.deployment.datasource.dto

import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.Payload
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import kr.co.gscode.deployment.datasource.domain.DataSchemaFormat
import kr.co.gscode.deployment.datasource.domain.DataSchemas
import kr.co.gscode.deployment.datasource.domain.DataSource
import kr.co.gscode.deployment.datasource.domain.DataSourcePermission
import kr.co.gscode.deployment.datasource.domain.DataSourceTarget
import kr.co.gscode.deployment.datasource.domain.ObjectStorageLocation
import kotlin.reflect.KClass

/**
 * 데이터 소스 등록(DS-02)·수정(DS-03)의 본문입니다. 수정도 모든 값을 다시 보냅니다.
 * 필수 값이 빠지면 `error.fields`로 알려 주려고 nullable로 받고 검증합니다.
 * `key`는 종류·세부 권한에 따라 필수라서([DataSource.isKeyRequired]) [KeyRequired]가, 종류별 형식은 [KeyFormat]이 본문 전체를 보고 확인합니다.
 * 데이터 모양 원문과 형식은 [DataSchemaValid]가 확인합니다.
 */
@KeyRequired
@KeyFormat
@DataSchemaValid
data class DataSourceRequest(
    @field:NotNull(message = REQUIRED)
    val target: DataSourceTarget?,
    /** 테이블명(255자 이하) 또는 오브젝트 스토리지의 버킷·경로(버킷 63자 + 경로 1024바이트). 이 상한은 컬럼 크기입니다. */
    @field:Size(max = KEY_MAX_LENGTH, message = "1100자 이하로 입력해야 합니다.")
    val key: String?,
    @field:NotEmpty(message = "세부 권한을 하나 이상 골라야 합니다.")
    val permissions: List<DataSourcePermission?>?,
    @field:NotBlank(message = REQUIRED)
    @field:Size(max = 100, message = "100자 이하로 입력해야 합니다.")
    val displayName: String?,
    @field:Size(max = 2000, message = "2000자 이하로 입력해야 합니다.")
    val description: String? = null,
    /** 데이터 모양 원문(JSON Schema·XSD·Avro 등, UTF-8 1MB 이하). 비우면 없음입니다. 수정에서 빼면 지워집니다. */
    val dataSchema: String? = null,
    /** 원문의 형식. 비우면 원문을 보고 정합니다([DataSchemas.detect]). 원문이 없으면 비워야 합니다. */
    val dataSchemaFormat: DataSchemaFormat? = null,
) {
    internal companion object {
        const val REQUIRED = "필수 값입니다."
        const val KEY_MAX_LENGTH = 1100

        /** 오브젝트 스토리지가 아닌 종류(테이블명)의 길이 상한입니다. */
        const val TABLE_KEY_MAX_LENGTH = 255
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
        return context.fieldError("key", DataSourceRequest.REQUIRED)
    }
}

/**
 * 종류별 `key` 형식을 확인합니다. 오브젝트 스토리지는 버킷·경로 규칙([ObjectStorageLocation.problem]), 나머지는 255자 이하입니다.
 * 빈 값은 [KeyRequired]에, 컬럼 크기를 넘는 값은 `@Size`에 맡깁니다.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@Constraint(validatedBy = [KeyFormatValidator::class])
annotation class KeyFormat(
    val message: String = "형식이 올바르지 않습니다.",
    val groups: Array<KClass<*>> = [],
    val payload: Array<KClass<out Payload>> = [],
)

class KeyFormatValidator : ConstraintValidator<KeyFormat, DataSourceRequest> {
    override fun isValid(
        value: DataSourceRequest?,
        context: ConstraintValidatorContext,
    ): Boolean {
        val target = value?.target ?: return true
        val key = value.key?.trim()?.ifEmpty { null } ?: return true
        if (key.length > DataSourceRequest.KEY_MAX_LENGTH) return true
        val reason =
            if (target == DataSourceTarget.OBJECT_STORAGE) {
                ObjectStorageLocation.problem(key)
            } else {
                "${DataSourceRequest.TABLE_KEY_MAX_LENGTH}자 이하로 입력해야 합니다."
                    .takeIf { key.length > DataSourceRequest.TABLE_KEY_MAX_LENGTH }
            }
        return context.fieldError("key", reason)
    }
}

/**
 * 데이터 모양 원문을 확인합니다. 형식을 비우면 원문으로 판별한 형식으로 봅니다.
 * 원문 없이 형식만 보내면 `dataSchemaFormat`, 상한을 넘거나 그 형식의 문서로 읽히지 않으면 `dataSchema`의 오류입니다.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@Constraint(validatedBy = [DataSchemaValidator::class])
annotation class DataSchemaValid(
    val message: String = "형식이 올바르지 않습니다.",
    val groups: Array<KClass<*>> = [],
    val payload: Array<KClass<out Payload>> = [],
)

class DataSchemaValidator : ConstraintValidator<DataSchemaValid, DataSourceRequest> {
    override fun isValid(
        value: DataSourceRequest?,
        context: ConstraintValidatorContext,
    ): Boolean {
        if (value == null) return true
        val schema = value.dataSchema?.trim()?.ifEmpty { null }
        if (schema == null) {
            val reason = "데이터 모양 원문이 없으면 형식을 비워야 합니다.".takeIf { value.dataSchemaFormat != null }
            return context.fieldError("dataSchemaFormat", reason)
        }
        val format = value.dataSchemaFormat ?: DataSchemas.detect(schema)
        return context.fieldError("dataSchema", DataSchemas.problem(schema, format))
    }
}

/** [reason]이 있으면 [field]의 오류로 알리고 false, 없으면 true입니다. 메시지는 표현식으로 해석하지 않게 그대로 넣습니다. */
private fun ConstraintValidatorContext.fieldError(
    field: String,
    reason: String?,
): Boolean {
    if (reason == null) return true
    disableDefaultConstraintViolation()
    buildConstraintViolationWithTemplate(escapeTemplate(reason))
        .addPropertyNode(field)
        .addConstraintViolation()
    return false
}

private fun escapeTemplate(text: String): String =
    text
        .replace("\\", "\\\\")
        .replace("{", "\\{")
        .replace("}", "\\}")
        .replace("$", "\\$")

/**
 * 데이터 소스 목록(DS-01) 항목입니다. 데이터 모양 원문은 클 수 있어 빼고 형식만 담습니다. 원문은 상세(DS-05)로 봅니다.
 * 오브젝트 스토리지면 `key`를 나눈 [bucket]·[path]를 함께 담습니다.
 */
data class DataSourceResponse(
    val dataSourceId: Long,
    val target: DataSourceTarget,
    /** 테이블명 또는 버킷·경로. 앱 전용 DB만 주는 공용 PostgreSQL은 `null`일 수 있습니다. */
    val key: String?,
    /** 오브젝트 스토리지의 버킷. 다른 종류는 `null`입니다. */
    val bucket: String?,
    /** 오브젝트 스토리지의 버킷 안 경로. 버킷 전체면 `null`, `/`로 끝나면 폴더(그 아래 전체), 아니면 파일입니다. */
    val path: String?,
    val permissions: List<DataSourcePermission>,
    val displayName: String,
    val description: String?,
    /** 데이터 모양 원문의 형식. 원문이 없으면 `null`입니다. */
    val dataSchemaFormat: DataSchemaFormat?,
) {
    companion object {
        fun of(dataSource: DataSource): DataSourceResponse {
            val location = dataSource.objectStorageLocation
            return DataSourceResponse(
                dataSourceId = checkNotNull(dataSource.id),
                target = dataSource.target,
                key = dataSource.key,
                bucket = location?.bucket,
                path = location?.path,
                permissions = dataSource.permissions,
                displayName = dataSource.displayName,
                description = dataSource.description,
                dataSchemaFormat = dataSource.dataSchemaFormat,
            )
        }
    }
}

/** 데이터 소스 상세(DS-05)이자 등록·수정 결과입니다. 목록 항목에 데이터 모양 원문을 더합니다. */
data class DataSourceDetailResponse(
    val dataSourceId: Long,
    val target: DataSourceTarget,
    val key: String?,
    val bucket: String?,
    val path: String?,
    val permissions: List<DataSourcePermission>,
    val displayName: String,
    val description: String?,
    val dataSchemaFormat: DataSchemaFormat?,
    /** 데이터 모양 원문(JSON Schema·XSD·Avro 등). 없으면 `null`입니다. */
    val dataSchema: String?,
) {
    companion object {
        fun of(dataSource: DataSource): DataSourceDetailResponse {
            val summary = DataSourceResponse.of(dataSource)
            return DataSourceDetailResponse(
                dataSourceId = summary.dataSourceId,
                target = summary.target,
                key = summary.key,
                bucket = summary.bucket,
                path = summary.path,
                permissions = summary.permissions,
                displayName = summary.displayName,
                description = summary.description,
                dataSchemaFormat = summary.dataSchemaFormat,
                dataSchema = dataSource.dataSchema,
            )
        }
    }
}
