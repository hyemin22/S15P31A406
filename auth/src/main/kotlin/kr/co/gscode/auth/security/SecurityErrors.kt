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
        fields: List<Map<String, String>> = emptyList(),
    ) {
        response.status = status
        response.contentType = "application/json"
        response.characterEncoding = "UTF-8"
        response.setHeader("Cache-Control", "no-store")
        val error = mutableMapOf<String, Any>("code" to code, "message" to message, "traceId" to UUID.randomUUID().toString())
        if (fields.isNotEmpty()) error["fields"] = fields
        mapper.writeValue(response.writer, mapOf("error" to error))
    }
}
