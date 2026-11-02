package kr.co.gscode.auth

import kr.co.gscode.auth.appaccess.config.AppAccessProperties
import kr.co.gscode.auth.appaccess.repository.AppAccess
import kr.co.gscode.auth.appaccess.repository.AppAccessScope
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
        policy.authorize(policy.address("sales-dev.gscode.co.kr"), app, 99, PlatformRole.DEVELOPER, null)
        assertEquals(
            403,
            assertFailsWith<AppAccessFailure> {
                policy.authorize(policy.address("sales-dev.dev.gscode.co.kr"), app, 99, PlatformRole.DEVELOPER, null)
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
                assertFailsWith<AppAccessFailure> { policy.authorize(policy.address(host), stopping, 7, PlatformRole.ADMIN, null) }.status,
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
            assertEquals(404, assertFailsWith<AppAccessFailure> { policy.authorize(address, starting, 7, PlatformRole.ADMIN, null) }.status)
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
            policy.authorize(policy.address("sales.dev.gscode.co.kr"), app, 7, role, null)
            policy.authorize(policy.address("sales.gscode.co.kr"), app, 99, role, null)
            if (role == PlatformRole.DEVELOPER) {
                assertEquals(
                    403,
                    assertFailsWith<AppAccessFailure> {
                        policy.authorize(
                            policy.address("sales.dev.gscode.co.kr"),
                            app,
                            99,
                            role,
                            null,
                        )
                    }.status,
                )
            } else {
                policy.authorize(policy.address("sales.dev.gscode.co.kr"), app, 99, role, null)
            }
        }
    }

    @Test
    fun publicAddressOpensOnlyTheApprovedAccessScopeExceptForOwnerReviewerAndAdmin() {
        val public = policy.address("sales.gscode.co.kr")
        val scoped = app.copy(accessScope = AppAccessScope(companyWide = false, departments = listOf("재무팀"), memberIds = listOf(42)))

        fun status(
            target: AppAccess,
            memberId: Long,
            role: PlatformRole,
            department: String?,
        ) = runCatching {
            policy.authorize(
                public,
                target,
                memberId,
                role,
                department,
            )
        }.exceptionOrNull()?.let { (it as AppAccessFailure).status }

        // 범위 행이 없는 기존 앱(기본값)과 사내 전체는 누구나 엽니다.
        assertEquals(null, status(app, 99, PlatformRole.DEVELOPER, null))
        assertEquals(null, status(scoped.copy(accessScope = scoped.accessScope.copy(companyWide = true)), 99, PlatformRole.DEVELOPER, null))
        // 부서 또는 사용자로 고른 대상만 엽니다. 부서는 정확히 같아야 합니다.
        assertEquals(null, status(scoped, 99, PlatformRole.DEVELOPER, "재무팀"))
        assertEquals(null, status(scoped, 42, PlatformRole.DEVELOPER, null))
        assertEquals(403, status(scoped, 99, PlatformRole.DEVELOPER, "영업팀"))
        assertEquals(403, status(scoped, 99, PlatformRole.DEVELOPER, "재무"))
        assertEquals(403, status(scoped, 99, PlatformRole.DEVELOPER, null))
        // 승인자·관리자·앱 담당자는 범위와 상관없이 엽니다.
        assertEquals(null, status(scoped, 99, PlatformRole.REVIEWER, null))
        assertEquals(null, status(scoped, 99, PlatformRole.ADMIN, null))
        assertEquals(null, status(scoped, 7, PlatformRole.DEVELOPER, null))
        // 아무도 고르지 않은 범위(저장될 수 없지만)는 담당자·승인자·관리자만 엽니다.
        assertEquals(403, status(scoped.copy(accessScope = AppAccessScope(companyWide = false)), 42, PlatformRole.DEVELOPER, "재무팀"))
        // 배포 상태 확인이 먼저입니다. 범위 밖 사용자도 중지된 앱은 404입니다.
        assertEquals(404, status(scoped.copy(status = "STOPPED"), 99, PlatformRole.DEVELOPER, null))
    }

    @Test
    fun developmentAddressIgnoresTheAccessScope() {
        val development = policy.address("sales.dev.gscode.co.kr")
        val everyone = app.copy(accessScope = AppAccessScope(companyWide = true, departments = listOf("재무팀"), memberIds = listOf(42)))
        for ((memberId, department) in listOf(99L to null, 99L to "재무팀", 42L to null)) {
            assertEquals(
                403,
                assertFailsWith<AppAccessFailure> {
                    policy.authorize(development, everyone, memberId, PlatformRole.DEVELOPER, department)
                }.status,
            )
        }
        policy.authorize(development, everyone, 7, PlatformRole.DEVELOPER, null)
        policy.authorize(development, everyone, 99, PlatformRole.REVIEWER, null)
        policy.authorize(development, everyone, 99, PlatformRole.ADMIN, null)
    }

    @Test
    fun stoppedArchivedDisposedAndMissingArtifactsAreUnavailableEvenToAdmin() {
        assertEquals(
            404,
            assertFailsWith<AppAccessFailure> {
                policy.authorize(policy.address("sales.gscode.co.kr"), app.copy(status = "STOPPED"), 7, PlatformRole.ADMIN, null)
            }.status,
        )
        for (host in listOf("sales.gscode.co.kr", "sales.dev.gscode.co.kr")) {
            for (status in listOf("ARCHIVED", "DISPOSED", "UNKNOWN")) {
                assertEquals(
                    404,
                    assertFailsWith<AppAccessFailure> {
                        policy.authorize(policy.address(host), app.copy(status = status), 7, PlatformRole.ADMIN, null)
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
        policy.authorize(dev, stopped, 7, PlatformRole.DEVELOPER, null)
        policy.authorize(dev, stopped, 99, PlatformRole.REVIEWER, null)
        assertEquals(403, assertFailsWith<AppAccessFailure> { policy.authorize(dev, stopped, 99, PlatformRole.DEVELOPER, null) }.status)
        assertEquals(
            404,
            assertFailsWith<AppAccessFailure> {
                policy.authorize(policy.address("sales.gscode.co.kr"), stopped, 7, PlatformRole.ADMIN, null)
            }.status,
        )
        // 삭제·복구처럼 운영 관리 작업이 진행 중이면 확인용 주소도 닫습니다.
        assertEquals(
            404,
            assertFailsWith<AppAccessFailure> {
                policy.authorize(
                    dev,
                    stopped.copy(inOperation = true),
                    7,
                    PlatformRole.ADMIN,
                    null,
                )
            }.status,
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
                    null,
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
