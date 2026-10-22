package kr.co.gscode.app

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get

@SpringBootTest
@AutoConfigureMockMvc
class HealthCheckTest(
    @Autowired private val mockMvc: MockMvc,
) {
    @Test
    fun `헬스체크 주소가 상태 값만 담아 UP을 반환한다`() {
        mockMvc
            .get("/actuator/health")
            .andExpect {
                status { isOk() }
                jsonPath("$.status") { value("UP") }
                jsonPath("$.components") { doesNotExist() }
                jsonPath("$.details") { doesNotExist() }
            }
    }

    @Test
    fun `헬스체크와 지표 외의 Actuator 주소는 열지 않는다`() {
        mockMvc
            .get("/actuator/env")
            .andExpect { status { isNotFound() } }
    }
}
