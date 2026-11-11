package kr.co.gscode.management.global.config

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.management.OpsIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post

/**
 * 토큰 없는 요청은 요청 파라미터를 바인딩·검증하기 전에 보안 필터에서 401로 거절합니다(S15P31A406-576, 모의해킹 L-04·L-09·L-10).
 * 잘못된 파라미터를 넣어도 400(검증 오류)이 아니라 401이어서, 로그인하지 않은 사람에게 파라미터 형식이 드러나지 않습니다.
 */
class UnauthenticatedApiTests : OpsIntegrationTest() {
    @Autowired
    lateinit var mockMvc: MockMvc

    @Test
    fun `토큰 없는 성능 지표 조회는 파라미터가 틀려도 401이다`() {
        mockMvc.get("/api/v1/services/1/metrics").expectUnauthorized()
        mockMvc.get("/api/v1/services/not-a-number/metrics") { param("env", "NOPE") }.expectUnauthorized()
        mockMvc
            .get("/api/v1/services/1/metrics") {
                param("env", "DEV")
                param("range", "99y")
            }.expectUnauthorized()
    }

    @Test
    fun `토큰 없는 헬스 조회는 파라미터가 틀려도 401이다`() {
        mockMvc.get("/api/v1/services/1/health").expectUnauthorized()
        mockMvc.get("/api/v1/services/not-a-number/health").expectUnauthorized()
    }

    @Test
    fun `토큰 없는 서비스 API는 파라미터가 틀려도 401이다`() {
        mockMvc.get("/api/v1/services/not-a-number/usage") { param("range", "99y") }.expectUnauthorized()
        mockMvc.get("/api/v1/services/not-a-number/extension").expectUnauthorized()
        mockMvc.post("/api/v1/services/not-a-number/restart").expectUnauthorized()
    }

    @Test
    fun `토큰 없는 알림 API는 파라미터가 틀려도 401이다`() {
        mockMvc
            .get("/api/v1/notifications") {
                param("page", "0")
                param("size", "abc")
            }.expectUnauthorized()
        mockMvc.patch("/api/v1/notifications/not-a-number/read").expectUnauthorized()
    }

    @Test
    fun `서명이 틀린 토큰도 파라미터를 보기 전에 401이다`() {
        mockMvc
            .get("/api/v1/services/not-a-number/metrics") {
                header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt")
            }.expectUnauthorized()
    }

    @Test
    fun `로그인한 요청은 지금처럼 파라미터 검증 오류를 받는다`() {
        mockMvc
            .get("/api/v1/notifications") {
                param("page", "0")
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(1, setOf(PlatformRole.DEVELOPER)))
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("ERR-COMMON-01") }
            }
    }

    private fun ResultActionsDsl.expectUnauthorized() =
        andExpect {
            status { isUnauthorized() }
            header { string(HttpHeaders.WWW_AUTHENTICATE, "Bearer") }
            jsonPath("$.error.code") { value("ERR-COMMON-02") }
            jsonPath("$.error.fields") { doesNotExist() }
        }
}
