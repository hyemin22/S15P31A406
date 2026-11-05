package kr.co.gscode.deployment.securityscan

import com.fasterxml.jackson.annotation.JsonProperty
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.publish.domain.PublishRequestStatus
import kr.co.gscode.deployment.publish.domain.TrivyFinding
import kr.co.gscode.deployment.publish.domain.TrivyResult
import kr.co.gscode.deployment.publish.domain.TrivyStatus
import java.time.OffsetDateTime

/**
 * 현업자 AI 도구(MCP)가 Trivy 결과를 두 단계로 보도록 나눕니다(S15P31A406-521).
 * 전체 결과(DEP-17·18, 최대 200건)는 MCP 응답 상한(9,000바이트)을 넘으므로, 목록(DEP-19·21)은 한 줄 요약을 쪽으로 나눠 주고
 * 세부(DEP-20·22)는 취약점 하나(식별자 기준)의 제목·설명·위치를 줍니다. 검사 결과와 판정은 바꾸지 않고 보여 주는 모양만 바꿉니다.
 */
object SecurityScanFindings {
    /** 한 쪽의 최대 항목 수입니다. 긴 패키지 이름·고칠 버전이어도 MCP 응답 상한 안에 들도록 정했습니다. */
    const val MAX_PAGE_SIZE = 20

    /** 배포를 막는 항목을 먼저, 그다음 심각도(CRITICAL→HIGH→MEDIUM→LOW→UNKNOWN), 식별자, 패키지 순입니다. */
    private val ORDER =
        compareBy<TrivyFinding>(
            { if (it.blocking) 0 else 1 },
            { SEVERITY_RANK[it.severity] ?: SEVERITY_RANK.size },
            { it.id },
            { it.packageName.orEmpty() },
        )

    private val SEVERITY_RANK = listOf("CRITICAL", "HIGH", "MEDIUM", "LOW").withIndex().associate { (index, name) -> name to index }

    /** [page]는 1부터입니다. 마지막 쪽을 넘으면 빈 목록입니다. */
    fun page(
        result: TrivyResult,
        page: Int,
        size: Int,
    ): SecurityScanSummary {
        require(page >= 1 && size in 1..MAX_PAGE_SIZE) { "page=$page size=$size" }
        val sorted = result.findings.sortedWith(ORDER)
        val from = ((page - 1).toLong() * size).coerceAtMost(sorted.size.toLong()).toInt()
        val to = (from + size).coerceAtMost(sorted.size)
        return SecurityScanSummary(
            status = result.status,
            scannedAt = result.scannedAt,
            trivyVersion = result.trivyVersion,
            dbUpdatedAt = result.dbUpdatedAt,
            summary = result.summary,
            error = result.error,
            findingCount = sorted.size,
            blockingCount = sorted.count { it.blocking },
            page = page,
            size = size,
            hasNext = to < sorted.size,
            items = sorted.subList(from, to).map(SecurityFindingSummary::of),
        )
    }

    /** 식별자(대소문자 무시)가 같은 취약점을 모읍니다. 같은 취약점이 여러 패키지·위치에 있으면 위치마다 하나씩입니다. 없으면 ERR-DEP-20입니다. */
    fun detail(
        result: TrivyResult,
        vulnerabilityId: String,
    ): SecurityFindingDetail {
        val matched = result.findings.filter { it.id.equals(vulnerabilityId.trim(), ignoreCase = true) }.sortedWith(ORDER)
        if (matched.isEmpty()) throw BusinessException(ErrorCode.SECURITY_FINDING_NOT_FOUND)
        return SecurityFindingDetail(
            vulnerabilityId = matched.first().id,
            title = matched.firstNotNullOfOrNull { it.title },
            description = matched.firstNotNullOfOrNull { it.description },
            items = matched.map(SecurityFindingLocation::of),
        )
    }
}

/** MCP용 취약점 목록의 결과입니다. 전체 결과(DEP-17·18의 `result`)에서 `findings` 대신 한 쪽의 한 줄 요약([items])을 담습니다. */
data class SecurityScanSummary(
    val status: TrivyStatus,
    val scannedAt: OffsetDateTime?,
    val trivyVersion: String?,
    val dbUpdatedAt: OffsetDateTime?,
    /** 심각도별 전체 건수입니다(결과에 담기 전, 자르기 전). */
    val summary: Map<String, Int>,
    /** [TrivyStatus.ERROR]의 이유입니다. */
    val error: String?,
    /** 결과에 담긴 취약점 수입니다(심각도 순 최대 200건). */
    val findingCount: Int,
    /** 그중 배포를 막는(고칠 버전이 있는 CRITICAL·HIGH) 수입니다. */
    val blockingCount: Int,
    val page: Int,
    val size: Int,
    val hasNext: Boolean,
    val items: List<SecurityFindingSummary>,
)

/** 취약점 한 줄 요약입니다. 제목·설명·위치는 세부 조회로 봅니다. */
data class SecurityFindingSummary(
    val id: String,
    @get:JsonProperty("package")
    val packageName: String?,
    val severity: String,
    val blocking: Boolean,
    val fixedVersion: String?,
) {
    companion object {
        fun of(finding: TrivyFinding) =
            SecurityFindingSummary(finding.id, finding.packageName, finding.severity, finding.blocking, finding.fixedVersion)
    }
}

/** 취약점 하나의 세부 내용입니다. 제목·설명은 취약점마다 같으므로 한 번만 담고, 패키지·위치별 내용은 [items]에 담습니다. */
data class SecurityFindingDetail(
    val vulnerabilityId: String,
    val title: String?,
    /** 최대 500자입니다. 설명을 남기기 전의 결과에는 없습니다(null). */
    val description: String?,
    val items: List<SecurityFindingLocation>,
)

data class SecurityFindingLocation(
    val severity: String,
    val blocking: Boolean,
    /** 찾은 위치(의존성 잠금 파일, 이미지 등)입니다. */
    val target: String?,
    @get:JsonProperty("package")
    val packageName: String?,
    val installedVersion: String?,
    val fixedVersion: String?,
) {
    companion object {
        fun of(finding: TrivyFinding) =
            SecurityFindingLocation(
                finding.severity,
                finding.blocking,
                finding.target,
                finding.packageName,
                finding.installedVersion,
                finding.fixedVersion,
            )
    }
}

/** DEP-19 확인용 배포의 취약점 목록입니다. [state]는 DEP-17과 같습니다. */
data class DevSecurityFindingsResponse(
    val deploymentId: String,
    val buildNumber: Int?,
    val state: SecurityScanState,
    /** [state]가 [SecurityScanState.DONE]일 때만 있습니다. */
    val result: SecurityScanSummary?,
) {
    companion object {
        fun of(
            scan: DevSecurityScanResponse,
            page: Int,
            size: Int,
        ) = DevSecurityFindingsResponse(
            scan.deploymentId,
            scan.buildNumber,
            scan.state,
            scan.result?.let {
                SecurityScanFindings.page(it, page, size)
            },
        )
    }
}

/** DEP-20 확인용 배포의 취약점 세부입니다. */
data class DevSecurityFindingResponse(
    val deploymentId: String,
    val buildNumber: Int?,
    val state: SecurityScanState,
    /** [state]가 [SecurityScanState.DONE]일 때만 있습니다. */
    val finding: SecurityFindingDetail?,
) {
    companion object {
        fun of(
            scan: DevSecurityScanResponse,
            vulnerabilityId: String,
        ) = DevSecurityFindingResponse(
            scan.deploymentId,
            scan.buildNumber,
            scan.state,
            scan.result?.let { SecurityScanFindings.detail(it, vulnerabilityId) },
        )
    }
}

/** DEP-21 공개 요청의 취약점 목록입니다. [state]는 DEP-18과 같습니다. */
data class PublishSecurityFindingsResponse(
    val publishRequestId: Long,
    val projectId: Long,
    val requestStatus: PublishRequestStatus,
    val state: SecurityScanState,
    val result: SecurityScanSummary?,
) {
    companion object {
        fun of(
            scan: PublishSecurityScanResponse,
            page: Int,
            size: Int,
        ) = PublishSecurityFindingsResponse(
            scan.publishRequestId,
            scan.projectId,
            scan.requestStatus,
            scan.state,
            scan.result?.let { SecurityScanFindings.page(it, page, size) },
        )
    }
}

/** DEP-22 공개 요청의 취약점 세부입니다. */
data class PublishSecurityFindingResponse(
    val publishRequestId: Long,
    val projectId: Long,
    val requestStatus: PublishRequestStatus,
    val state: SecurityScanState,
    val finding: SecurityFindingDetail?,
) {
    companion object {
        fun of(
            scan: PublishSecurityScanResponse,
            vulnerabilityId: String,
        ) = PublishSecurityFindingResponse(
            scan.publishRequestId,
            scan.projectId,
            scan.requestStatus,
            scan.state,
            scan.result?.let { SecurityScanFindings.detail(it, vulnerabilityId) },
        )
    }
}
