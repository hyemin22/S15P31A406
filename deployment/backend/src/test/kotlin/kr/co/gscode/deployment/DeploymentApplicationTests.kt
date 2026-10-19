package kr.co.gscode.deployment

import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.auth.HeaderCurrentMemberProvider
import kr.co.gscode.deployment.global.response.ApiResponse
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import tools.jackson.databind.json.JsonMapper
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertIs

@Import(TestcontainersConfiguration::class)
@SpringBootTest
@AutoConfigureMockMvc
class DeploymentApplicationTests(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val currentMemberProvider: CurrentMemberProvider,
) {
    @Test
    fun `test 프로필에서는 헤더로 현재 회원을 찾는다`() {
        assertIs<HeaderCurrentMemberProvider>(currentMemberProvider)
    }

    @Test
    fun `없는 URL은 ERR-COMMON-04 JSON으로 응답한다`() {
        mockMvc.get("/api/v1/unknown").andExpect {
            status { isNotFound() }
            jsonPath("$.error.code") { value("ERR-COMMON-04") }
            jsonPath("$.error.message") { value("Endpoint가 존재하지 않습니다.") }
        }
    }

    @Test
    fun `일시는 한국 시간대 오프셋으로 직렬화한다`() {
        val utc = OffsetDateTime.of(2026, 10, 19, 1, 0, 0, 0, ZoneOffset.UTC)

        assertEquals("""{"data":"2026-10-19T10:00:00+09:00"}""", jsonMapper.writeValueAsString(ApiResponse(utc)))
    }
}
