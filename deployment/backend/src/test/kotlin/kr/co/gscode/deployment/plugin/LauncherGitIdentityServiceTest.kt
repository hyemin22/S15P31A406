package kr.co.gscode.deployment.plugin

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.member.domain.Member
import kr.co.gscode.deployment.member.domain.MemberRole
import kr.co.gscode.deployment.member.domain.MemberStatus
import kr.co.gscode.deployment.member.repository.MemberRepository
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import java.util.Optional
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class LauncherGitIdentityServiceTest {
    private val tickets = LauncherDownloadTickets("fixture-shared-identity-key-32-bytes-minimum")
    private val artifact = InstallerDownload(ByteArray(128), "1.1.7", "a".repeat(64), "b".repeat(64), false, 0.0, 0.0)
    private val members = Mockito.mock(MemberRepository::class.java)
    private val bundles = Mockito.mock(PluginBundleService::class.java)
    private val service = LauncherGitIdentityService(tickets, members, bundles)

    @Test
    fun `다운로드한 사용자 정보만 조회하고 비활성 회원은 거절한다`() {
        Mockito.`when`(bundles.installer("gscode")).thenReturn(artifact)
        Mockito
            .`when`(
                members.findById(7),
            ).thenReturn(Optional.of(Member(7, "테스트 직원", MemberRole.DEVELOPER, MemberStatus.ACTIVE, "employee@example.test")))
        Mockito
            .`when`(
                members.findById(8),
            ).thenReturn(Optional.of(Member(8, "비활성 직원", MemberRole.DEVELOPER, MemberStatus.INACTIVE, "inactive@example.test")))
        val identity = service.resolve(tickets.issueIdentity(7, artifact.sha256))
        assertEquals("테스트 직원", identity.name)
        assertEquals("employee@example.test", identity.email)
        assertEquals("InstallerGitIdentity(redacted)", identity.toString())
        assertFailsWith<BusinessException> { service.resolve(tickets.issueIdentity(8, artifact.sha256)) }
        assertFailsWith<BusinessException> { service.resolve(tickets.issueIdentity(7, "c".repeat(64))) }
    }
}
