package kr.co.gscode.auth.security

import jakarta.servlet.http.HttpServletResponse
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.util.UUID

@Component
class SecurityErrors(
    private val mapper: ObjectMapper,
) {
    fun write(
        response: HttpServletResponse,
        status: Int,
        code: String,
        message: String,
    ) {
        response.status = status
        response.contentType = "application/json"
        response.characterEncoding = "UTF-8"
        response.setHeader("Cache-Control", "no-store")
        mapper.writeValue(
            response.writer,
            mapOf("error" to mapOf("code" to code, "message" to message, "traceId" to UUID.randomUUID().toString())),
        )
    }
}
