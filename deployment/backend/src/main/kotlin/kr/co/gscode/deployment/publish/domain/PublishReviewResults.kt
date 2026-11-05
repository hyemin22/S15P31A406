package kr.co.gscode.deployment.publish.domain

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.persistence.AttributeConverter
import jakarta.persistence.Converter
import tools.jackson.databind.json.JsonMapper
import java.time.OffsetDateTime

/**
 * 공개 요청 때 다시 돌린 Trivy 취약점 검사 결과입니다(`publish_request.trivy_result`, [ADR 0047](docs/wiki/02-architecture/adr/0047-app-build-lint-trivy-and-publish-review-results.md) 결정 2·5).
 * Jenkins 보안 검사 Job(`gscode-security-scan`)이 HOOK-05로 보낸 `result`와 `scanId`를 그대로 저장합니다.
 * 컬럼이 비어 있으면(NULL) 검사 중이고, 먼저 온 결과가 남습니다. 검사 결과는 공개 요청을 막지 않고 승인자가 보며, `FAIL`이면 승인할 수 없습니다.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
data class TrivyResult(
    val status: TrivyStatus,
    /** 결과를 보낸 검사 실행의 ID입니다. 로그·추적에만 씁니다. */
    val scanId: String? = null,
    val scannedAt: OffsetDateTime? = null,
    val trivyVersion: String? = null,
    /** 검사에 쓴 취약점 DB를 갱신한 일시입니다. */
    val dbUpdatedAt: OffsetDateTime? = null,
    /** 심각도별 건수(`CRITICAL`, `HIGH`, `MEDIUM`, `LOW`, `UNKNOWN`)입니다. [findings]를 자르기 전 전체 건수입니다. */
    val summary: Map<String, Int> = emptyMap(),
    /** 심각도 순으로 최대 [MAX_FINDINGS]건입니다. */
    val findings: List<TrivyFinding> = emptyList(),
    val buildUrl: String? = null,
    /** [TrivyStatus.ERROR]의 이유입니다. 사람이 읽는 문장입니다. */
    val error: String? = null,
) {
    /** 결과가 나온(승인할 수 있는) 상태입니다. */
    val hasResult: Boolean
        get() = status != TrivyStatus.ERROR

    companion object {
        const val MAX_FINDINGS = 200
    }
}

/**
 * Trivy 검사 결과의 상태입니다. [FAIL]은 실패 기준(고칠 버전이 있는 CRITICAL·HIGH, [TrivyFinding.blocking])이 하나라도 있는 것이고,
 * [WARN]은 경고만 있는 것입니다. [FAIL]과 [ERROR](검사하지 못함)는 승인할 수 없습니다. 검사 중은 결과가 없는(NULL) 상태입니다.
 */
enum class TrivyStatus {
    PASS,
    WARN,
    FAIL,
    ERROR,
}

@JsonIgnoreProperties(ignoreUnknown = true)
data class TrivyFinding(
    /** CVE 등 취약점 ID입니다. */
    val id: String,
    val severity: String,
    /** 찾은 위치(의존성 잠금 파일, 이미지 등)입니다. */
    val target: String? = null,
    @get:JsonProperty("package")
    @param:JsonProperty("package")
    val packageName: String? = null,
    val installedVersion: String? = null,
    val fixedVersion: String? = null,
    val title: String? = null,
    /** 취약점 설명(최대 500자)입니다. 이 값을 남기기 전(S15P31A406-521)의 결과에는 없습니다. */
    val description: String? = null,
    /** 실패 기준(고칠 버전이 있는 CRITICAL·HIGH)에 해당하면 true입니다. */
    val blocking: Boolean = false,
)

/**
 * 공개 요청 때 거버넌스 RAG가 공개할 버전의 PLAN.md를 검사한 결과입니다(`publish_request.rag_result`, ADR 0047 결정 3·5).
 * 판정하지 못하면 공개 요청을 저장하지 않으므로 [status]는 늘 [RagStatus.PASS]나 [RagStatus.FAIL]입니다.
 * `FAIL`이어도 공개 요청을 받고, 승인자가 기능별 근거를 보고 승인하거나 보완 요청합니다.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
data class RagResult(
    val status: RagStatus,
    val checkedAt: OffsetDateTime,
    /** PLAN.md를 읽은 커밋입니다. 공개할 이미지를 빌드한 커밋입니다. */
    val commitSha: String,
    val features: List<RagFeature> = emptyList(),
)

enum class RagStatus { PASS, FAIL }

@JsonIgnoreProperties(ignoreUnknown = true)
data class RagFeature(
    val name: String,
    val verdict: RagStatus,
    val description: String,
    val suggestion: String? = null,
    /** 근거 문서입니다. `문서 제목 - 섹션 (출처)` 형식입니다. */
    val citations: List<String> = emptyList(),
)

/** JSONB 컬럼을 문자열로 읽고 씁니다. 쓸 때는 컬럼의 `?::jsonb`로 바꿉니다. */
abstract class JsonbConverter<T : Any>(
    private val type: Class<T>,
) : AttributeConverter<T, String> {
    override fun convertToDatabaseColumn(attribute: T?): String? = attribute?.let(JSON::writeValueAsString)

    override fun convertToEntityAttribute(dbData: String?): T? = dbData?.let { JSON.readValue(it, type) }

    private companion object {
        val JSON: JsonMapper = JsonMapper.builder().findAndAddModules().build()
    }
}

@Converter
class TrivyResultConverter : JsonbConverter<TrivyResult>(TrivyResult::class.java)

@Converter
class RagResultConverter : JsonbConverter<RagResult>(RagResult::class.java)
