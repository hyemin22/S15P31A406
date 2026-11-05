package kr.co.gscode.deployment.securityscan

import org.springframework.jdbc.core.JdbcTemplate

/** 공개 요청 보안 검사 결과(`publish_request.trivy_result`)를 테스트에서 채웁니다. 승인(APR-03)은 결과가 있어야 받습니다(ADR 0047). */
object SecurityScanTestData {
    /** 취약점이 없는 Trivy 결과입니다. SQL 문자열에 그대로 넣습니다. */
    const val PASS_JSON = """{"status": "PASS", "summary": {"CRITICAL": 0, "HIGH": 0, "MEDIUM": 0, "LOW": 0, "UNKNOWN": 0}}"""

    /** 실패 기준(고칠 버전이 있는 HIGH)에 해당하는 Trivy 결과입니다. 승인할 수 없습니다. */
    const val FAIL_JSON =
        """{"status": "FAIL", "summary": {"CRITICAL": 0, "HIGH": 1, "MEDIUM": 0, "LOW": 0, "UNKNOWN": 0}, """ +
            """"findings": [{"id": "CVE-2026-0001", "severity": "HIGH", "package": "example-lib", "fixedVersion": "1.2.4", "blocking": true}]}"""

    /** 공개 요청에 Trivy 결과 `PASS`를 넣어 승인할 수 있게 합니다. */
    fun JdbcTemplate.passSecurityScan(publishRequestId: Long) {
        update("UPDATE publish_request SET trivy_result = ?::jsonb WHERE publish_request_id = ?", PASS_JSON, publishRequestId)
    }
}
