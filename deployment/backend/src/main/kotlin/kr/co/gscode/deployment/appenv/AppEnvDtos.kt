package kr.co.gscode.deployment.appenv

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import kr.co.gscode.deployment.manifest.RouteEnv
import java.time.OffsetDateTime

/** ENV-01~04 응답입니다. 비밀정보는 [AppEnvVariableResponse.value]가 항상 null입니다. */
data class AppEnvResponse(
    val projectId: Long,
    val variables: List<AppEnvVariableResponse>,
    /** 값을 바꾸면 pod가 새 값으로 다시 뜨는 환경(확인용 DEV, 공개 PROD)입니다. 비어 있으면 다음 확인용 배포부터 적용됩니다. */
    val runningEnvs: List<RouteEnv>,
    val maxVariables: Int = AppEnvRules.MAX_VARIABLES,
    val maxValueBytes: Int = AppEnvRules.MAX_VALUE_BYTES,
)

data class AppEnvVariableResponse(
    val key: String,
    val value: String?,
    val secret: Boolean,
    val updatedAt: OffsetDateTime?,
) {
    override fun toString(): String = "AppEnvVariableResponse(key=$key, secret=$secret)"

    companion object {
        fun of(stored: StoredAppEnv) =
            AppEnvVariableResponse(stored.key, if (stored.secret) null else stored.value, stored.secret, stored.updatedAt)
    }
}

/** ENV-02 본문입니다. 한 번에 여러 변수를 등록·수정·삭제합니다. */
data class UpdateAppEnvRequest(
    @field:NotEmpty(message = "하나 이상 보내 주세요.")
    @field:Size(max = AppEnvRules.MAX_VARIABLES, message = "한 번에 ${AppEnvRules.MAX_VARIABLES}개까지 보낼 수 있습니다.")
    val variables: List<AppEnvChange>? = null,
)

/** 변수 하나의 변경입니다. [delete]가 true면 지우고, 아니면 [value]로 만들거나 덮어씁니다. 값은 로그에 남기지 않습니다. */
data class AppEnvChange(
    val key: String? = null,
    val value: String? = null,
    val secret: Boolean? = null,
    val delete: Boolean? = null,
) {
    override fun toString(): String = "AppEnvChange(key=$key, secret=$secret, delete=$delete)"
}

/** ENV-03 본문입니다. 일반 값만 받습니다. */
data class SetAppEnvValueRequest(
    @field:NotNull(message = "필수 값입니다.")
    @field:Schema(
        description =
            "일반 값(URL, 기능 켜기, 표시 문구 등). 1~4096바이트. 비밀번호·API 키·토큰 같은 비밀정보는 넣지 말고, " +
                "사용자에게 포털의 앱 관리 「환경 변수」에서 비밀정보로 직접 등록하라고 안내하세요.",
    )
    val value: String? = null,
) {
    override fun toString(): String = "SetAppEnvValueRequest(value=***)"
}
