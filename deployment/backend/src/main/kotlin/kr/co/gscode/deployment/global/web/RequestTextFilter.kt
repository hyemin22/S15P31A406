package kr.co.gscode.deployment.global.web

import jakarta.servlet.FilterChain
import jakarta.servlet.ReadListener
import jakarta.servlet.ServletInputStream
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import jakarta.servlet.http.HttpServletResponse
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.global.error.ErrorResponse
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import tools.jackson.databind.json.JsonMapper
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.InputStreamReader
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * 요청의 글자 값에 NUL(U+0000)이나 잘못된 UTF-8이 있으면 API에 닿기 전에 400(ERR-COMMON-01)으로 거절합니다(S15P31A406-577, P-02).
 *
 * - PostgreSQL text는 NUL을 저장·비교하지 못해 DB에서 예외가 나고, Tomcat은 잘못된 퍼센트 인코딩을 파라미터를 읽을 때 예외로 알립니다.
 *   둘 다 API마다 처리하지 않으면 500이 되므로 여기 한곳에서 막습니다.
 * - 쿼리 문자열과 경로는 퍼센트 인코딩을 엄격하게 UTF-8로 풀어 보고, JSON 본문은 원문 바이트의 NUL과 `\u0000` 이스케이프를 찾습니다.
 *   JSON 본문의 잘못된 UTF-8은 Jackson이 읽기 오류(400)로 이미 거절합니다. 파일 업로드(multipart) 본문은 보지 않습니다.
 * - `/mcp`는 JSON-RPC 형식으로 답해야 하므로 거르지 않습니다. MCP 도구가 부르는 API가 같은 400을 받아 도구 오류로 알립니다.
 * - 인증 뒤에 실행되므로(필터 순서 기본값) 로그인하지 않은 요청은 먼저 401을 받습니다.
 */
@Component
class RequestTextFilter(
    private val jsonMapper: JsonMapper,
) : OncePerRequestFilter() {
    override fun shouldNotFilter(request: HttpServletRequest): Boolean = request.requestURI == MCP_ENDPOINT

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val invalidField =
            RequestText.invalidPercentEncoded(request.requestURI, plusIsSpace = false)?.let { PATH_FIELD }
                ?: RequestText.invalidQueryParameter(request.queryString)
        if (invalidField != null) return reject(response, invalidField)

        if (!isJson(request)) return filterChain.doFilter(request, response)
        val body = request.inputStream.readAllBytes()
        if (RequestText.containsJsonNul(body)) return reject(response, BODY_FIELD)
        filterChain.doFilter(CachedBodyRequest(request, body), response)
    }

    private fun isJson(request: HttpServletRequest): Boolean {
        val contentType = request.contentType ?: return false
        val mediaType = runCatching { MediaType.parseMediaType(contentType) }.getOrNull() ?: return false
        return mediaType.isCompatibleWith(MediaType.APPLICATION_JSON) || mediaType.subtype.endsWith("+json")
    }

    private fun reject(
        response: HttpServletResponse,
        field: String,
    ) {
        val errorCode = ErrorCode.INVALID_REQUEST
        response.status = errorCode.status.value()
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.characterEncoding = Charsets.UTF_8.name()
        response.outputStream.write(
            jsonMapper.writeValueAsBytes(ErrorResponse.of(errorCode, listOf(ErrorResponse.FieldError(field, INVALID_TEXT)))),
        )
    }

    /** 미리 읽은 JSON 본문을 컨트롤러가 다시 읽을 수 있게 돌려줍니다. */
    private class CachedBodyRequest(
        request: HttpServletRequest,
        private val body: ByteArray,
    ) : HttpServletRequestWrapper(request) {
        override fun getInputStream(): ServletInputStream {
            val input = ByteArrayInputStream(body)
            return object : ServletInputStream() {
                override fun read(): Int = input.read()

                override fun read(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ): Int = input.read(b, off, len)

                override fun isFinished(): Boolean = input.available() == 0

                override fun isReady(): Boolean = true

                override fun setReadListener(listener: ReadListener) = throw UnsupportedOperationException()
            }
        }

        override fun getReader(): BufferedReader =
            BufferedReader(InputStreamReader(inputStream, characterEncoding ?: Charsets.UTF_8.name()))

        override fun getContentLength(): Int = body.size

        override fun getContentLengthLong(): Long = body.size.toLong()
    }

    private companion object {
        const val MCP_ENDPOINT = "/mcp"
        const val PATH_FIELD = "path"
        const val BODY_FIELD = "body"
        const val INVALID_TEXT = "NUL 문자나 잘못된 UTF-8 글자는 쓸 수 없습니다."
    }
}

/** 요청 글자 검사입니다. 서블릿에 의존하지 않아 단위 테스트로 경계값을 확인합니다. */
internal object RequestText {
    /** 쿼리 문자열에서 처음으로 잘못된 파라미터 이름을 돌려줍니다. 이름 자체가 잘못됐으면 `query`입니다. */
    fun invalidQueryParameter(queryString: String?): String? {
        if (queryString.isNullOrEmpty()) return null
        for (pair in queryString.split('&')) {
            val rawName = pair.substringBefore('=')
            val name = decode(rawName, plusIsSpace = true)
            if (name == null || name.contains(NUL)) return QUERY_FIELD
            if (pair.contains('=') && decode(pair.substringAfter('='), plusIsSpace = true)?.contains(NUL) != false) return name
        }
        return null
    }

    /** 퍼센트 인코딩을 풀 수 없거나 푼 값에 NUL이 있으면 그 원문을, 괜찮으면 null을 돌려줍니다. */
    fun invalidPercentEncoded(
        raw: String,
        plusIsSpace: Boolean,
    ): String? = raw.takeIf { decode(it, plusIsSpace)?.contains(NUL) != false }

    /**
     * JSON 원문에 NUL 바이트나 문자열 이스케이프 `\u0000`이 있는지 봅니다. `\\u0000`처럼 역슬래시 자체를 이스케이프한 글자는 NUL이 아닙니다.
     */
    fun containsJsonNul(body: ByteArray): Boolean {
        var i = 0
        while (i < body.size) {
            val b = body[i]
            if (b == 0.toByte()) return true
            if (b == '\\'.code.toByte()) {
                val next = body.getOrNull(i + 1)
                if (next == 'u'.code.toByte() && (2..5).all { body.getOrNull(i + it) == '0'.code.toByte() }) return true
                i += 2
                continue
            }
            i++
        }
        return false
    }

    /** `%XX`를 바이트로 모아 UTF-8로 엄격하게 풉니다. 형식이 틀리거나 UTF-8이 아니면 null입니다. */
    private fun decode(
        raw: String,
        plusIsSpace: Boolean,
    ): String? {
        if (raw.indexOf('%') < 0 && !(plusIsSpace && raw.contains('+'))) return raw
        val bytes = java.io.ByteArrayOutputStream(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            when {
                c == '%' -> {
                    val hi = raw.getOrNull(i + 1)?.digitToIntOrNull(HEX) ?: return null
                    val lo = raw.getOrNull(i + 2)?.digitToIntOrNull(HEX) ?: return null
                    bytes.write(hi * HEX + lo)
                    i += 3
                    continue
                }
                c == '+' && plusIsSpace -> bytes.write(' '.code)
                else -> bytes.write(c.toString().toByteArray(Charsets.UTF_8))
            }
            i++
        }
        return try {
            Charsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes.toByteArray()))
                .toString()
        } catch (_: CharacterCodingException) {
            null
        }
    }

    private const val NUL = '\u0000'
    private const val HEX = 16
    private const val QUERY_FIELD = "query"
}
