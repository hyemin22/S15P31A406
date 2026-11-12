package kr.co.gscode.deployment.plugin

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.member.domain.Member
import kr.co.gscode.deployment.member.domain.MemberRole
import kr.co.gscode.deployment.member.domain.MemberStatus
import kr.co.gscode.deployment.member.repository.MemberRepository
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import java.security.MessageDigest
import java.util.Base64
import java.util.Optional
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class LauncherGitIdentityServiceTest {
    private val tickets = LauncherDownloadTickets("fixture-shared-identity-key-32-bytes-minimum")
    private val members = Mockito.mock(MemberRepository::class.java)
    private val service = LauncherGitIdentityService(tickets, members)
    private val requestId = UUID.randomUUID().toString()
    private val verifier = "v".repeat(43)
    private val challenge =
        Base64.getUrlEncoder().withoutPadding().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()),
        )

    @Test
    fun `연결 티켓의 사용자 정보만 조회하고 비활성 회원은 거절한다`() {
        Mockito
            .`when`(
                members.findById(7),
            ).thenReturn(Optional.of(Member(7, "테스트 직원", MemberRole.DEVELOPER, MemberStatus.ACTIVE, "employee@example.test")))
        Mockito
            .`when`(
                members.findById(8),
            ).thenReturn(Optional.of(Member(8, "비활성 직원", MemberRole.DEVELOPER, MemberStatus.INACTIVE, "inactive@example.test")))
        val identity = service.resolve(tickets.issueIdentity(7, requestId, challenge).ticket, requestId, verifier)
        assertEquals("테스트 직원", identity.name)
        assertEquals("employee@example.test", identity.email)
        assertEquals("InstallerGitIdentity(redacted)", identity.toString())
        assertFailsWith<BusinessException> { service.resolve(tickets.issueIdentity(8, requestId, challenge).ticket, requestId, verifier) }
        assertFailsWith<BusinessException> {
            service.resolve(
                tickets.issueIdentity(7, requestId, challenge).ticket,
                requestId,
                "x".repeat(43),
            )
        }
    }
}
