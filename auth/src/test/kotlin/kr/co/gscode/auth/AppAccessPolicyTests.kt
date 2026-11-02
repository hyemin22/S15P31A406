package kr.co.gscode.auth

import kr.co.gscode.auth.appaccess.config.AppAccessProperties
import kr.co.gscode.auth.appaccess.repository.AppAccess
import kr.co.gscode.auth.appaccess.service.AppAccessFailure
import kr.co.gscode.auth.appaccess.service.AppAccessPolicy
import kr.co.gscode.common.auth.PlatformRole
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AppAccessPolicyTests {
    private val policy = AppAccessPolicy(AppAccessProperties())
    private val app = AppAccess(101, 7, "OPERATING", "dev-image", "public-image")

    @Test
    fun developmentNamespaceIsDistinctFromAppNamesEndingInDev() {
        assertEquals("sales", policy.address("sales.dev.gscode.co.kr").domain)
        assertEquals(true, policy.address("sales.dev.gscode.co.kr").development)
        assertEquals("sales-dev", policy.address("sales-dev.gscode.co.kr").domain)
        assertEquals(false, policy.address("sales-dev.gscode.co.kr").development)
        assertEquals("sales-dev", policy.address("sales-dev.dev.gscode.co.kr").domain)
        assertEquals(true, policy.address("sales-dev.dev.gscode.co.kr").development)
        // 접미사가 비슷해도 공개 주소는 개발 권한으로 판단하지 않습니다.
        policy.authorize(policy.address("sales-dev.gscode.co.kr"), app, 99, PlatformRole.DEVELOPER)
        assertEquals(
            403,
            assertFailsWith<AppAccessFailure> {
                policy.authorize(policy.address("sales-dev.dev.gscode.co.kr"), app, 99, PlatformRole.DEVELOPER)
            }.status,
        )
    }

    @Test
    fun appsBeingStoppedAreNotDeployedOnEitherAddress() {
        val stopping = app.copy(stopping = true)
        for (host in listOf("sales.dev.gscode.co.kr", "sales.gscode.co.kr")) {
            assertEquals(404, assertFailsWith<AppAccessFailure> { policy.deployed(policy.address(host), stopping) }.status)
            assertEquals(
                404,
                assertFailsWith<AppAccessFailure> { policy.authorize(policy.address(host), stopping, 7, PlatformRole.ADMIN) }.status,
            )
        }
    }

    @Test
    fun instrumentationReachesAppsBeingRestartedButUsersStayClosed() {
        val starting = app.copy(status = "STOPPED", starting = true)
        for (host in listOf("sales.dev.gscode.co.kr", "sales.gscode.co.kr")) {
            val address = policy.address(host)
            policy.instrumentable(address, starting)
            assertEquals(404, assertFailsWith<AppAccessFailure> { policy.deployed(address, starting) }.status)
            assertEquals(404, assertFailsWith<AppAccessFailure> { policy.authorize(address, starting, 7, PlatformRole.ADMIN) }.status)
        }
        // 작업 중이 아니면 중지된 앱의 공개 주소는 서비스 토큰에도 닫혀 있습니다. 확인용 주소는 열려 있습니다(S15P31A406-399).
        assertEquals(
            404,
            assertFailsWith<AppAccessFailure> {
                policy.instrumentable(policy.address("sales.gscode.co.kr"), starting.copy(starting = false))
            }.status,
        )
        policy.instrumentable(policy.address("sales.dev.gscode.co.kr"), starting.copy(starting = false))
        // 운영 배포가 없는 앱은 재시작 중에도 공개 주소를 열지 않습니다.
        val developmentOnly = starting.copy(publicImage = null)
        policy.instrumentable(policy.address("sales.dev.gscode.co.kr"), developmentOnly)
        assertEquals(
            404,
            assertFailsWith<AppAccessFailure> { policy.instrumentable(policy.address("sales.gscode.co.kr"), developmentOnly) }.status,
        )
    }

    @Test
    fun configuredBaseDomainUsesTheSameNamespaceRules() {
        val custom = AppAccessPolicy(AppAccessProperties(baseDomain = "example.invalid", authOrigin = "https://auth.example.invalid"))
        assertEquals("sales", custom.address("sales.dev.example.invalid").domain)
        assertEquals(true, custom.address("sales.dev.example.invalid").development)
        assertEquals(false, custom.address("sales.example.invalid").development)
        assertFailsWith<AppAccessFailure> { custom.address("nested.sales.dev.example.invalid") }
        assertFailsWith<AppAccessFailure> { custom.address("sales.dev.gscode.co.kr") }
    }

    @Test
    fun developmentRequiresOwnerOrReviewerOrAdminAndPublicAllowsEveryRole() {
        for (role in PlatformRole.entries) {
            policy.authorize(policy.address("sales.dev.gscode.co.kr"), app, 7, role)
            policy.authorize(policy.address("sales.gscode.co.kr"), app, 99, role)
            if (role == PlatformRole.DEVELOPER) {
                assertEquals(
                    403,
                    assertFailsWith<AppAccessFailure> { policy.authorize(policy.address("sales.dev.gscode.co.kr"), app, 99, role) }.status,
                )
            } else {
                policy.authorize(policy.address("sales.dev.gscode.co.kr"), app, 99, role)
            }
        }
    }

    @Test
    fun stoppedArchivedDisposedAndMissingArtifactsAreUnavailableEvenToAdmin() {
        assertEquals(
            404,
            assertFailsWith<AppAccessFailure> {
                policy.authorize(policy.address("sales.gscode.co.kr"), app.copy(status = "STOPPED"), 7, PlatformRole.ADMIN)
            }.status,
        )
        for (host in listOf("sales.gscode.co.kr", "sales.dev.gscode.co.kr")) {
            for (status in listOf("ARCHIVED", "DISPOSED", "UNKNOWN")) {
                assertEquals(
                    404,
                    assertFailsWith<AppAccessFailure> {
                        policy.authorize(policy.address(host), app.copy(status = status), 7, PlatformRole.ADMIN)
                    }.status,
                )
            }
            assertEquals(
                404,
                assertFailsWith<AppAccessFailure> {
                    policy.deployed(policy.address(host), app.copy(developmentImage = null, publicImage = null))
                }.status,
            )
        }
        policy.deployed(policy.address("sales.dev.gscode.co.kr"), app.copy(status = "DEVELOPING"))
        assertFailsWith<AppAccessFailure> { policy.deployed(policy.address("sales.gscode.co.kr"), app.copy(status = "DEVELOPING")) }
    }

    @Test
    fun stoppedAppsOpenOnlyTheDevelopmentAddressToOwnerAndReviewersWhileNoOperationRuns() {
        val stopped = app.copy(status = "STOPPED")
        val dev = policy.address("sales.dev.gscode.co.kr")
        // 중지를 마친 앱은 담당자가 고쳐 확인용 배포를 하므로 확인용 주소만 엽니다(S15P31A406-399).
        policy.authorize(dev, stopped, 7, PlatformRole.DEVELOPER)
        policy.authorize(dev, stopped, 99, PlatformRole.REVIEWER)
        assertEquals(403, assertFailsWith<AppAccessFailure> { policy.authorize(dev, stopped, 99, PlatformRole.DEVELOPER) }.status)
        assertEquals(
            404,
            assertFailsWith<AppAccessFailure> {
                policy.authorize(policy.address("sales.gscode.co.kr"), stopped, 7, PlatformRole.ADMIN)
            }.status,
        )
        // 삭제·복구처럼 운영 관리 작업이 진행 중이면 확인용 주소도 닫습니다.
        assertEquals(
            404,
            assertFailsWith<AppAccessFailure> { policy.authorize(dev, stopped.copy(inOperation = true), 7, PlatformRole.ADMIN) }.status,
        )
        // 확인용 배포가 없으면 열 것이 없습니다.
        assertEquals(
            404,
            assertFailsWith<AppAccessFailure> {
                policy.authorize(
                    dev,
                    stopped.copy(developmentImage = null),
                    7,
                    PlatformRole.ADMIN,
                )
            }.status,
        )
    }

    @Test
    fun rejectExternalReservedNestedAndAmbiguousHosts() {
        for (host in listOf(
            null,
            "sales.gscode.co.kr.evil.invalid",
            "nested.sales.dev.gscode.co.kr",
            "sales.gscode.co.kr:443",
            "Sales.gscode.co.kr",
            "sales.gscode.co.kr.",
            "auth.gscode.co.kr",
            "dev.gscode.co.kr",
            "auth.dev.gscode.co.kr",
            "dev.dev.gscode.co.kr",
            "a.gscode.co.kr",
        )) {
            assertFailsWith<AppAccessFailure>(host) { policy.address(host) }
        }
    }

    @Test
    fun preservePathAndQueryButRejectExternalRedirectsAndAuthenticationLoops() {
        assertEquals("/dashboard?a=1&b=2", policy.returnPath("/dashboard?a=1&b=2"))
        for (path in listOf(
            "https://evil.invalid",
            "//evil.invalid",
            "/\\evil.invalid",
            "/%0d%0aLocation:x",
            "/_gscode/auth/callback",
            "/path#fragment",
            "/bad path",
            "/bad%",
        )) {
            assertFailsWith<AppAccessFailure>(path) { policy.returnPath(path) }
        }
    }
}
