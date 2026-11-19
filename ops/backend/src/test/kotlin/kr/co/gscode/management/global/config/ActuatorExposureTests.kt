package kr.co.gscode.management.global.config

import kr.co.gscode.management.OpsIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroups
import org.springframework.boot.health.registry.HealthContributorRegistry
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 운영 관리 백엔드는 관리자 API 밖의 요청을 토큰 없이 받으므로, 상태 확인만 열고 지표(prometheus)는 열지 않습니다(S15P31A406-557).
 * 플랫폼 백엔드 지표는 수집하지 않습니다(ADR 0032). 상태 확인도 상태 값만 답하고 목록·앱 정보는 닫습니다(S15P31A406-574).
 */
class ActuatorExposureTests : OpsIntegrationTest() {
    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var healthGroups: HealthEndpointGroups

    @Autowired
    lateinit var healthContributors: HealthContributorRegistry

    @Test
    fun `상태 확인은 열고 지표 주소는 열지 않는다`() {
        mockMvc.get("/actuator/health").andExpect { status { isOk() } }
        mockMvc.get("/actuator/prometheus").andExpect { status { isNotFound() } }
    }

    @Test
    fun `상태 확인은 상태 값만 답하고 목록과 앱 정보는 열지 않는다`() {
        // 모의해킹 L-05(S15P31A406-574): 토큰 없이 받는 경로라 목록(/actuator)·앱 정보(info)·구성요소 상세를 숨깁니다.
        mockMvc.get("/actuator/health").andExpect {
            status { isOk() }
            jsonPath("$.status") { value("UP") }
            jsonPath("$.components") { doesNotExist() }
            jsonPath("$.details") { doesNotExist() }
        }
        mockMvc.get("/actuator").andExpect { status { isNotFound() } }
        mockMvc.get("/actuator/info").andExpect { status { isNotFound() } }
    }

    @Test
    fun `k8s 프로브 그룹(liveness·readiness)은 열려 있다`() {
        mockMvc.get("/actuator/health/liveness").andExpect {
            status { isOk() }
            jsonPath("$.status") { value("UP") }
        }
        mockMvc.get("/actuator/health/readiness").andExpect {
            status { isOk() }
            jsonPath("$.status") { value("UP") }
        }
    }

    @Test
    fun `생존·준비 확인 그룹은 DB를 보지 않고 전체 상태만 본다`() {
        // S15P31A406-596: 바쁘거나 DB가 느리다는 이유로 재시작하거나 빠지지 않게 k8s 프로브 그룹은 앱 상태만 봅니다.
        assertNotNull(healthContributors.getContributor("db"))
        assertTrue(healthGroups.primary.isMember("db"))
        val liveness = assertNotNull(healthGroups.get("liveness"))
        val readiness = assertNotNull(healthGroups.get("readiness"))
        assertTrue(liveness.isMember("livenessState"))
        assertTrue(readiness.isMember("readinessState"))
        assertFalse(liveness.isMember("db"))
        assertFalse(readiness.isMember("db"))
    }
}
