package kr.co.gscode.app.clienterror.controller

import ch.qos.logback.classic.Level
import kr.co.gscode.app.clienterror.LogCapture
import kr.co.gscode.app.clienterror.service.ClientErrorService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@WebMvcTest(ClientErrorController::class)
@Import(ClientErrorService::class)
class ClientErrorControllerTest(
    @Autowired private val mockMvc: MockMvc,
) {
    private val logs = LogCapture(ClientErrorService::class.java)

    @AfterEach
    fun tearDown() {
        logs.close()
    }

    @Test
    fun `sendBeacon이 보낸 text plain 본문을 204로 받고 source=FE로 기록한다`() {
        postClientError(MediaType.TEXT_PLAIN, """{"message":"Error: 실패","stack":"at main.ts:1","page":"/orders"}""")

        val event = logs.events(Level.ERROR).single()
        assertEquals("FE", event.mdcPropertyMap["source"])
        assertEquals("프론트 오류: Error: 실패 (화면: /orders)\nat main.ts:1", event.formattedMessage)
    }

    @Test
    fun `JSON 본문도 204로 받는다`() {
        postClientError(MediaType.APPLICATION_JSON, """{"message":"Error: 실패","page":"/"}""")

        assertEquals(1, logs.events(Level.ERROR).size)
    }

    @Test
    fun `읽을 수 없는 본문은 400 대신 204로 받고 버린다`() {
        postClientError(MediaType.TEXT_PLAIN, "not json")
        postClientError(MediaType.TEXT_PLAIN, "null")
        postClientError(MediaType.TEXT_PLAIN, "[1, 2]")
        postClientError(MediaType.TEXT_PLAIN, """{"message":"${"m".repeat(16_000)}"}""")

        assertTrue(logs.events.isEmpty())
    }

    private fun postClientError(
        contentType: MediaType,
        body: String,
    ) {
        mockMvc
            .post("/api/client-errors") {
                this.contentType = contentType
                content = body
            }.andExpect { status { isNoContent() } }
    }
}
