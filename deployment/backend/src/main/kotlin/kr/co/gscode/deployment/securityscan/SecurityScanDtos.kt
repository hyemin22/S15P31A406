package kr.co.gscode.deployment.securityscan

import jakarta.validation.Valid
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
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

/**
 * 현업자가 보는 Trivy 검사 결과의 상태입니다(DEP-17·DEP-18). 검사 결과 자체의 판정은 [TrivyResult.status]입니다.
 */
enum class SecurityScanState {
    /** 아직 검사 중입니다. 확인용 배포는 빌드가 끝나지 않았고, 공개 요청은 심사 중인데 결과가 오지 않았습니다. */
    RUNNING,

    /** 결과가 있습니다([TrivyResult.status]가 `ERROR`면 검사하지 못한 것입니다). */
    DONE,

    /** 검사하지 않았습니다. 확인용 배포는 보안 검사 단계 전에 실패·취소됐고, 공개 요청은 결과 없이 끝났습니다(이 기능 전의 요청 등). */
    NOT_RUN,

    /** 보안 검사 단계는 실행됐지만 빌드 로그에서 결과를 찾지 못했습니다(이 기능 전의 빌드, 중단, 보관 기간이 지난 로그). 확인용 배포에만 있습니다. */
    UNAVAILABLE,
}

/**
 * DEP-17 확인용 배포의 Trivy 검사 결과입니다. Jenkins 빌드 로그에 남은 결과 줄([TrivyResultLog])을 읽습니다.
 * Jenkins 빌드 주소는 현업자에게 보여 주지 않으므로 `result.buildUrl`은 늘 null입니다.
 */
data class DevSecurityScanResponse(
    val deploymentId: String,
    /** Jenkins 앱 Job의 빌드 번호입니다. 앱 빌드를 시작하기 전이면 null입니다. */
    val buildNumber: Int?,
    val state: SecurityScanState,
    /** [state]가 [SecurityScanState.DONE]일 때만 있습니다. */
    val result: TrivyResult?,
)

/**
 * DEP-18 공개 요청의 Trivy 검사 결과입니다. 공개 요청 때 다시 돌려 DB(`publish_request.trivy_result`)에 남긴 결과를 그대로 줍니다(ADR 0047 결정 2).
 * 승인자가 보는 결과(APR-02)와 같고, Jenkins 빌드 주소만 뺍니다.
 */
data class PublishSecurityScanResponse(
    val publishRequestId: Long,
    val projectId: Long,
    /** 공개 요청의 상태입니다. 심사 중(`PENDING`)일 때만 결과를 기다립니다. */
    val requestStatus: PublishRequestStatus,
    val state: SecurityScanState,
    /** [state]가 [SecurityScanState.DONE]일 때만 있습니다. */
    val result: TrivyResult?,
)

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
 * 결과가 없거나 검사하지 못했으면 승인자는 「보안 검사 다시 하기」(APR-06)로 결과를 받고, Trivy가 실패 기준에 해당하면 보완 요청합니다.
 */
enum class ApprovalBlock {
    /** Trivy 결과가 아직 없습니다(검사 중). ADR 0047 전의 요청도 여기에 해당합니다. */
    TRIVY_RUNNING,

    /** Trivy 검사를 하지 못했습니다(Job 실행 실패, 검사 오류). */
    TRIVY_ERROR,

    /** RAG가 켜져 있는데 RAG 결과가 없는 요청입니다(ADR 0047 전이나 RAG를 켜기 전의 요청). */
    RAG_MISSING,

    /**
     * Trivy 결과가 `FAIL`입니다(실패 기준: 고칠 버전이 있는 CRITICAL·HIGH). 다시 검사해도 풀리지 않으므로 승인자는 보완 요청하고,
     * 요청자가 의존성을 올려 확인용 배포부터 다시 합니다.
     */
    TRIVY_FAIL,
}
