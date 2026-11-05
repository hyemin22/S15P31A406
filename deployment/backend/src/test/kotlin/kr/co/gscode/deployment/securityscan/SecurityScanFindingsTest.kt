package kr.co.gscode.deployment.securityscan

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.publish.domain.TrivyFinding
import kr.co.gscode.deployment.publish.domain.TrivyResult
import kr.co.gscode.deployment.publish.domain.TrivyStatus
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** MCP용 취약점 목록·세부(DEP-19~22, S15P31A406-521)의 순서·쪽 나눔·식별자 묶음입니다. */
class SecurityScanFindingsTest {
    private val result =
        TrivyResult(
            status = TrivyStatus.FAIL,
            summary = mapOf("CRITICAL" to 1, "HIGH" to 1, "MEDIUM" to 3, "LOW" to 1, "UNKNOWN" to 0),
            findings =
                listOf(
                    // 결과 줄은 심각도 순이라 고칠 버전이 없는 CRITICAL이 배포를 막는 HIGH보다 앞에 있습니다.
                    finding("CVE-2026-0001", "CRITICAL", "nofix-lib", fixed = null),
                    finding("CVE-2026-0002", "HIGH", "example-lib", fixed = "1.2.5", blocking = true),
                    finding("CVE-2026-0003", "MEDIUM", "libc6", target = "image (ubuntu 24.04)", description = "glibc 설명"),
                    finding("CVE-2026-0003", "MEDIUM", "libc-bin", target = "image (ubuntu 24.04)", description = "glibc 설명"),
                    finding("CVE-2026-0004", "MEDIUM", "mid-lib"),
                    finding("CVE-2026-0005", "LOW", "low-lib"),
                ),
        )

    @Test
    fun `목록은 배포를 막는 항목을 먼저 두고 한 줄 요약을 쪽으로 나눠 준다`() {
        val first = SecurityScanFindings.page(result, page = 1, size = 4)

        assertEquals(TrivyStatus.FAIL, first.status)
        assertEquals(result.summary, first.summary)
        assertEquals(6, first.findingCount)
        assertEquals(1, first.blockingCount)
        assertTrue(first.hasNext)
        assertEquals(listOf("CVE-2026-0002", "CVE-2026-0001", "CVE-2026-0003", "CVE-2026-0003"), first.items.map { it.id })
        assertEquals(listOf("libc-bin", "libc6"), first.items.drop(2).map { it.packageName })
        assertEquals(SecurityFindingSummary("CVE-2026-0002", "example-lib", "HIGH", true, "1.2.5"), first.items.first())

        val second = SecurityScanFindings.page(result, page = 2, size = 4)
        assertFalse(second.hasNext)
        assertEquals(listOf("CVE-2026-0004", "CVE-2026-0005"), second.items.map { it.id })

        val beyond = SecurityScanFindings.page(result, page = 9, size = 4)
        assertFalse(beyond.hasNext)
        assertTrue(beyond.items.isEmpty())
    }

    @Test
    fun `세부는 같은 식별자의 위치를 모으고 제목과 설명은 한 번만 준다`() {
        val detail = SecurityScanFindings.detail(result, " cve-2026-0003 ")

        assertEquals("CVE-2026-0003", detail.vulnerabilityId)
        assertEquals("title of CVE-2026-0003", detail.title)
        assertEquals("glibc 설명", detail.description)
        assertEquals(listOf("libc-bin", "libc6"), detail.items.map { it.packageName })
        assertEquals("image (ubuntu 24.04)", detail.items.first().target)
        assertEquals("1.0.0", detail.items.first().installedVersion)
    }

    @Test
    fun `설명을 남기기 전의 결과는 설명 없이 주고 없는 식별자는 ERR-DEP-20이다`() {
        assertNull(SecurityScanFindings.detail(result, "CVE-2026-0002").description)

        val error = assertThrows<BusinessException> { SecurityScanFindings.detail(result, "CVE-2026-9999") }
        assertEquals(ErrorCode.SECURITY_FINDING_NOT_FOUND, error.errorCode)
    }

    @Test
    fun `ERROR 결과는 이유만 있고 빈 목록이다`() {
        val error = SecurityScanFindings.page(TrivyResult(TrivyStatus.ERROR, error = "취약점 DB를 받지 못했습니다."), page = 1, size = 20)

        assertEquals("취약점 DB를 받지 못했습니다.", error.error)
        assertEquals(0, error.findingCount)
        assertTrue(error.items.isEmpty())
        assertFalse(error.hasNext)
    }

    private fun finding(
        id: String,
        severity: String,
        packageName: String,
        fixed: String? = "9.9.9",
        blocking: Boolean = false,
        target: String = "frontend/package-lock.json",
        description: String? = null,
    ) = TrivyFinding(
        id = id,
        severity = severity,
        target = target,
        packageName = packageName,
        installedVersion = "1.0.0",
        fixedVersion = fixed,
        title = "title of $id",
        description = description,
        blocking = blocking,
    )
}
