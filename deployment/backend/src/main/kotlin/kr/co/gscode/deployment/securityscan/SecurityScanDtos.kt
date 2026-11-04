package kr.co.gscode.deployment.securityscan

import jakarta.validation.Valid
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import kr.co.gscode.deployment.publish.domain.RagResult
import kr.co.gscode.deployment.publish.domain.TrivyFinding
import kr.co.gscode.deployment.publish.domain.TrivyResult
import kr.co.gscode.deployment.publish.domain.TrivyStatus
import java.time.OffsetDateTime

/**
 * HOOK-05 보안 검사 결과입니다. Jenkins 보안 검사 Job(`gscode-security-scan`)이 보냅니다(ADR 0047 결정 2).
 * 필수 값이 빠지면 `error.fields`로 알려 주려고 nullable로 받고 검증합니다.
 */
data class SecurityScanWebhookRequest(
    @field:NotNull(message = REQUIRED)
    val publishRequestId: Long?,
    /** 배포 플랫폼이 Job을 실행할 때 넘긴 `SCAN_ID`입니다. */
    @field:NotNull(message = REQUIRED)
    @field:Pattern(regexp = "[0-9a-f]{32}", message = "소문자 16진수 32자리여야 합니다.")
    val scanId: String?,
    @field:NotNull(message = REQUIRED)
    @field:Valid
    val result: Result?,
) {
    /** `status`는 `PASS`·`WARN`·`FAIL`·`ERROR`입니다. `ERROR`면 `error`에 이유가 있고 `summary`·`findings`는 비어도 됩니다. */
    data class Result(
        @field:NotNull(message = REQUIRED)
        val status: TrivyStatus?,
        val scannedAt: OffsetDateTime? = null,
        val trivyVersion: String? = null,
        val dbUpdatedAt: OffsetDateTime? = null,
        val summary: Map<String, Int> = emptyMap(),
        val findings: List<TrivyFinding> = emptyList(),
        val buildUrl: String? = null,
        val error: String? = null,
    )

    private companion object {
        const val REQUIRED = "필수 값입니다."
    }
}

/** APR-06 보안 검사 다시 하기 결과입니다. 결과는 1~2분 뒤 APR-02로 봅니다. */
data class SecurityScanStartedResponse(
    val publishRequestId: Long,
    /** 검사 중이면 null입니다. Jenkins를 부르지 못했으면 `ERROR`입니다. */
    val trivyResult: TrivyResult?,
    /** RAG 결과가 없던 요청이면 이번에 다시 판정한 결과입니다. RAG가 꺼져 있으면 null입니다. */
    val ragResult: RagResult?,
)

/**
 * 승인(APR-03)할 수 없는 까닭입니다(ADR 0047 결정 4). APR-02의 `approvalBlock`으로 내려 화면이 승인 버튼을 막고 이유를 보여 줍니다.
 * 승인자는 「보안 검사 다시 하기」(APR-06)로 결과를 받습니다.
 */
enum class ApprovalBlock {
    /** Trivy 결과가 아직 없습니다(검사 중). ADR 0047 전의 요청도 여기에 해당합니다. */
    TRIVY_RUNNING,

    /** Trivy 검사를 하지 못했습니다(Job 실행 실패, 검사 오류). */
    TRIVY_ERROR,

    /** RAG가 켜져 있는데 RAG 결과가 없는 요청입니다(ADR 0047 전이나 RAG를 켜기 전의 요청). */
    RAG_MISSING,
}
