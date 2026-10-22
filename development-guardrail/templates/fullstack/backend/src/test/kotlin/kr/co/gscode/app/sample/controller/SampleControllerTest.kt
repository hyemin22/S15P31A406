package kr.co.gscode.app.sample.controller

import kr.co.gscode.app.sample.service.SampleService
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get

@WebMvcTest(SampleController::class)
@Import(SampleService::class)
class SampleControllerTest(
    @Autowired private val mockMvc: MockMvc,
) {
    @Test
    fun `샘플 목록을 data로 감싸 반환한다`() {
        mockMvc
            .get("/api/v1/samples")
            .andExpect {
                status { isOk() }
                jsonPath("$.data[0].sampleId") { value(1) }
                jsonPath("$.data[0].name") { value("첫 번째 샘플") }
            }
    }
}
