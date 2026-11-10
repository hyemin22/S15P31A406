package kr.co.gscode.management.global.config

import kr.co.gscode.management.OpsIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get

/**
 * 운영 관리 백엔드는 관리자 API 밖의 요청을 토큰 없이 받으므로, 상태 확인만 열고 지표(prometheus)는 열지 않습니다(S15P31A406-557).
 * 플랫폼 백엔드 지표는 수집하지 않습니다(ADR 0032).
 */
class ActuatorExposureTests : OpsIntegrationTest() {
    @Autowired
    lateinit var mockMvc: MockMvc

    @Test
    fun `상태 확인은 열고 지표 주소는 열지 않는다`() {
        mockMvc.get("/actuator/health").andExpect { status { isOk() } }
        mockMvc.get("/actuator/prometheus").andExpect { status { isNotFound() } }
    }
}
