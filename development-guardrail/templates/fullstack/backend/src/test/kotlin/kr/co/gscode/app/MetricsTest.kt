package kr.co.gscode.app

import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get

// 테스트는 기본으로 지표 내보내기를 끄므로 @AutoConfigureMetrics로 켭니다.
// 쿠버네티스가 넣는 pod 이름 대신 HOSTNAME=test-pod로 띄웁니다.
@SpringBootTest(properties = ["HOSTNAME=test-pod"])
@AutoConfigureMockMvc
@AutoConfigureMetrics
class MetricsTest(
    @Autowired private val mockMvc: MockMvc,
) {
    @Test
    fun `지표 주소가 운영 화면이 쓰는 지표를 반환한다`() {
        // 요청 지표는 요청이 한 번 이상 있어야 생깁니다.
        mockMvc.get("/api/v1/samples").andExpect { status { isOk() } }

        mockMvc
            .get("/actuator/prometheus")
            .andExpect {
                status { isOk() }
                content {
                    string(containsString("http_server_requests_seconds_count"))
                    string(containsString("process_cpu_usage"))
                    string(containsString("system_cpu_count"))
                    string(containsString("jvm_memory_used_bytes"))
                }
            }
    }

    @Test
    fun `모든 지표에 pod 이름 태그를 붙인다`() {
        mockMvc
            .get("/actuator/prometheus")
            .andExpect {
                status { isOk() }
                content { string(containsString("process_cpu_usage{pod=\"test-pod\"}")) }
            }
    }
}
